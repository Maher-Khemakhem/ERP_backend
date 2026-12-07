package com.example.erp.auth;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
public class AuthService {

    /**
     * A token that was rotated this recently may be presented again without being treated as stolen. Two browser
     * tabs sharing one session can refresh at the same moment, and a response can be lost on a flaky network.
     */
    private static final Duration ROTATION_GRACE_PERIOD = Duration.ofSeconds(30);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtEncoder jwtEncoder;
    private final long jwtExpirationSeconds;
    private final long refreshExpirationSeconds;
    private final String jwtIssuer;
    private final String jwtAudience;

    AuthService(UserRepository userRepository,
                RefreshTokenRepository refreshTokenRepository,
                PasswordEncoder passwordEncoder,
                JwtEncoder jwtEncoder,
                @Value("${app.security.jwt-expiration-seconds:900}") long jwtExpirationSeconds,
                @Value("${app.security.jwt-refresh-expiration-seconds:604800}") long refreshExpirationSeconds,
                @Value("${app.security.jwt-issuer}") String jwtIssuer,
                @Value("${app.security.jwt-audience}") String jwtAudience) {
        this.userRepository = userRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtEncoder = jwtEncoder;
        this.jwtExpirationSeconds = jwtExpirationSeconds;
        this.refreshExpirationSeconds = refreshExpirationSeconds > 0 ? refreshExpirationSeconds : 7 * 24 * 3600;
        this.jwtIssuer = jwtIssuer;
        this.jwtAudience = jwtAudience;
    }

    @Transactional(readOnly = true)
    public boolean setupRequired() {
        return userRepository.count() == 0;
    }

    @Transactional
    public AuthController.AuthResponse registerFirstAdmin(String username, String displayName, String password) {
        if (!setupRequired()) {
            throw new IllegalStateException("The initial administrator has already been created");
        }
        User user = createUser(username, displayName, password, Set.of(Role.ADMIN));
        return issueToken(user, Set.of(Role.ADMIN));
    }

    @Transactional
    public AuthController.AuthResponse login(String username, String password) {
        User user = userRepository.findByUsernameIgnoreCase(username == null ? "" : username.trim())
                .orElseThrow(InvalidCredentialsException::new);
        if (!user.isEnabled() || !passwordEncoder.matches(password == null ? "" : password, user.getPasswordHash())) {
            throw new InvalidCredentialsException();
        }
        return issueToken(user, user.getRoles());
    }

    @Transactional
    public AuthController.AuthResponse registerCustomer(String username, String displayName, String password) {
        User user = createUser(username, displayName, password, Set.of(Role.CUSTOMER));
        return issueToken(user, Set.of(Role.CUSTOMER));
    }

    @Transactional
    public AuthController.AuthResponse loginCustomer(String username, String password) {
        User user = userRepository.findByUsernameIgnoreCase(username == null ? "" : username.trim())
                .orElseThrow(InvalidCredentialsException::new);
        if (!user.isEnabled()
                || !user.getRoles().contains(Role.CUSTOMER)
                || !passwordEncoder.matches(password == null ? "" : password, user.getPasswordHash())) {
            throw new InvalidCredentialsException();
        }
        return issueToken(user, user.getRoles());
    }

    @Transactional(readOnly = true)
    public UUID customerIdForUsername(String username) {
        User user = findByUsername(username);
        if (!user.isEnabled() || !user.getRoles().contains(Role.CUSTOMER)) {
            throw new org.springframework.security.access.AccessDeniedException("Customer account required");
        }
        return user.getId();
    }

    @Transactional
    public User createManagedUser(String username, String displayName, String password, Set<Role> roles) {
        return createUser(username, displayName, password, roles);
    }

    @Transactional(readOnly = true)
    public List<User> listUsers() {
        return userRepository.findAllByOrderByUsernameAsc();
    }

    @Transactional
    public User updateRoles(UUID userId, Set<Role> roles) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("User not found: " + userId));
        user.replaceRoles(roles);
        return userRepository.save(user);
    }

    @Transactional
    public User updateEnabled(UUID userId, boolean enabled) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("User not found: " + userId));
        user.setEnabled(enabled);
        User saved = userRepository.saveAndFlush(user);
        if (!enabled) {
            // A disabled user must not be able to renew a session; the current access token still expires on its own.
            refreshTokenRepository.revokeAllForUser(userId, Instant.now());
        }
        return saved;
    }

    /**
     * Exchanges a refresh token for a new access token and a new (rotated) refresh token. Roles and the enabled flag
     * are read again, so changes made by an administrator apply at the next refresh.
     */
    @Transactional(noRollbackFor = InvalidRefreshTokenException.class)
    public AuthController.AuthResponse refresh(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new InvalidRefreshTokenException();
        }
        Instant now = Instant.now();
        RefreshToken stored = refreshTokenRepository.findByTokenHash(hash(refreshToken))
                .filter(token -> token.getExpiresAt().isAfter(now))
                .orElseThrow(InvalidRefreshTokenException::new);

        if (stored.getRevokedAt() == null) {
            // Claim the token atomically: a concurrent refresh of the same token blocks on the row, then finds it rotated.
            UUID replacementId = UUID.randomUUID();
            if (refreshTokenRepository.claim(stored.getId(), replacementId, now) == 1) {
                return issueForUser(stored, replacementId, now);
            }
            stored = refreshTokenRepository.findById(stored.getId()).orElseThrow(InvalidRefreshTokenException::new);
        }

        // Already rotated. Within the grace period, and while the login is still active, issue a sibling token;
        // otherwise the token is being replayed (possibly stolen), so the whole login is revoked.
        boolean recentlyRotated = stored.getReplacedById() != null
                && stored.getRevokedAt().isAfter(now.minus(ROTATION_GRACE_PERIOD));
        if (recentlyRotated && refreshTokenRepository.hasActiveToken(stored.getFamilyId(), now)) {
            return issueForUser(stored, UUID.randomUUID(), now);
        }

        refreshTokenRepository.revokeFamily(stored.getFamilyId(), now);
        throw new InvalidRefreshTokenException();
    }

    /** Revokes the refresh token and every token issued from the same login. Unknown tokens are ignored. */
    @Transactional
    public void logout(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            return;
        }
        refreshTokenRepository.findByTokenHash(hash(refreshToken))
                .ifPresent(token -> refreshTokenRepository.revokeFamily(token.getFamilyId(), Instant.now()));
    }

    private AuthController.AuthResponse issueForUser(RefreshToken previous, UUID newTokenId, Instant now) {
        User user = userRepository.findById(previous.getUserId()).orElse(null);
        if (user == null || !user.isEnabled()) {
            refreshTokenRepository.revokeFamily(previous.getFamilyId(), now);
            throw new InvalidRefreshTokenException();
        }
        return issueToken(user, user.getRoles(), previous.getFamilyId(), newTokenId);
    }

    @Transactional(readOnly = true)
    public User findByUsername(String username) {
        return userRepository.findByUsernameIgnoreCase(username)
                .orElseThrow(() -> new IllegalArgumentException("User not found"));
    }

    @Transactional(readOnly = true)
    public UserSummary userSummary(UUID userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("User not found"));
        return new UserSummary(user.getUsername(), user.getDisplayName());
    }

    public record UserSummary(String username, String displayName) {
    }

    private User createUser(String username, String displayName, String password, Set<Role> roles) {
        String normalizedUsername = username == null ? "" : username.trim().toLowerCase();
        if (userRepository.existsByUsernameIgnoreCase(normalizedUsername)) {
            throw new IllegalArgumentException("Username is already in use");
        }
        if (password == null || password.length() < 8) {
            throw new IllegalArgumentException("Password must contain at least 8 characters");
        }
        User user = User.create(normalizedUsername, displayName, passwordEncoder.encode(password), roles);
        return userRepository.saveAndFlush(user);
    }

    /** Issues an access token and starts a new login (refresh-token family). */
    private AuthController.AuthResponse issueToken(User user, Set<Role> roles) {
        return issueToken(user, roles, UUID.randomUUID(), UUID.randomUUID());
    }

    /** Signs an access token and stores a new refresh token in {@code familyId}. */
    private AuthController.AuthResponse issueToken(User user, Set<Role> roles, UUID familyId, UUID refreshTokenId) {
        Instant now = Instant.now();
        AuthController.UserView view = AuthController.UserView.from(user);
        String refreshToken = newRefreshToken();
        refreshTokenRepository.saveAndFlush(new RefreshToken(refreshTokenId, user.getId(), familyId,
                hash(refreshToken), now, now.plusSeconds(refreshExpirationSeconds)));
        // Housekeeping: drop this user's tokens that can no longer be used.
        refreshTokenRepository.deleteExpiredForUser(user.getId(), now);

        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(jwtIssuer)
                .subject(user.getUsername())
                .issuedAt(now)
                .expiresAt(now.plusSeconds(jwtExpirationSeconds))
                .claim("aud", List.of(jwtAudience))
                .claim("jti", UUID.randomUUID().toString())
                .claim("userId", user.getId().toString())
                .claim("roles", roles.stream().map(Role::name).sorted().toList())
                .build();

        String token = jwtEncoder.encode(JwtEncoderParameters.from(
                JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
        return new AuthController.AuthResponse(token, view, jwtExpirationSeconds, refreshToken, refreshExpirationSeconds);
    }

    private static String newRefreshToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String hash(String token) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is not available", ex);
        }
    }

    public static Set<Role> parseRoles(Set<String> roleNames) {
        if (roleNames == null || roleNames.isEmpty()) {
            throw new IllegalArgumentException("At least one role is required");
        }
        Set<Role> roles = new LinkedHashSet<>();
        for (String roleName : roleNames) {
            try {
                roles.add(Role.valueOf(roleName.trim().toUpperCase()));
            } catch (Exception ex) {
                throw new IllegalArgumentException("Unknown role: " + roleName);
            }
        }
        return roles;
    }
}

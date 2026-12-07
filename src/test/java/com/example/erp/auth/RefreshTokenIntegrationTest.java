package com.example.erp.auth;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Refresh tokens: rotation, concurrent refresh, replay detection, logout, role changes and disabled users. */
@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=validate",
        "logging.level.root=WARN"
})
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class RefreshTokenIntegrationTest {

    private static final String PASSWORD = "Str0ng-Test-Passw0rd!";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("erp_refresh_test")
            .withUsername("erp_test")
            .withPassword("erp_test");

    @DynamicPropertySource
    static void configurePostgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    private AuthService authService;

    @Autowired
    private JdbcTemplate jdbc;

    private User createCashier() {
        return authService.createManagedUser("cashier" + UUID.randomUUID().toString().substring(0, 8),
                "Cashier", PASSWORD, Set.of(Role.CASHIER));
    }

    @Test
    void loginReturnsARefreshTokenThatRotates() {
        User user = createCashier();
        AuthController.AuthResponse session = authService.login(user.getUsername(), PASSWORD);
        assertThat(session.expiresIn()).isPositive();
        assertThat(session.refreshExpiresIn()).isGreaterThan(session.expiresIn());

        AuthController.AuthResponse renewed = authService.refresh(session.refreshToken());
        assertThat(renewed.refreshToken()).isNotEqualTo(session.refreshToken());
        assertThat(renewed.token()).isNotBlank();
        assertThat(renewed.user().username()).isEqualTo(user.getUsername());
        assertThat(authService.refresh(renewed.refreshToken()).token()).isNotBlank();
    }

    @Test
    void aTokenRotatedMomentsAgoStillWorksForConcurrentTabs() {
        User user = createCashier();
        String token = authService.login(user.getUsername(), PASSWORD).refreshToken();

        var first = CompletableFuture.supplyAsync(() -> authService.refresh(token));
        var second = CompletableFuture.supplyAsync(() -> authService.refresh(token));

        assertThat(authService.refresh(first.join().refreshToken()).token()).isNotBlank();
        assertThat(authService.refresh(second.join().refreshToken()).token()).isNotBlank();
    }

    @Test
    void reusingARotatedTokenAfterTheGracePeriodRevokesTheWholeLogin() {
        User user = createCashier();
        String first = authService.login(user.getUsername(), PASSWORD).refreshToken();
        String second = authService.refresh(first).refreshToken();
        jdbc.update("UPDATE public.auth_refresh_token SET revoked_at = revoked_at - INTERVAL '5 minutes' "
                + "WHERE replaced_by_id IS NOT NULL AND user_id = ?", user.getId());

        assertThatThrownBy(() -> authService.refresh(first)).isInstanceOf(InvalidRefreshTokenException.class);
        assertThatThrownBy(() -> authService.refresh(second)).isInstanceOf(InvalidRefreshTokenException.class);
    }

    @Test
    void logoutRevokesTheLoginAndUnknownTokensAreRejected() {
        User user = createCashier();
        String token = authService.login(user.getUsername(), PASSWORD).refreshToken();

        authService.logout(token);
        authService.logout(token); // idempotent

        assertThatThrownBy(() -> authService.refresh(token)).isInstanceOf(InvalidRefreshTokenException.class);
        assertThatThrownBy(() -> authService.refresh("not-a-real-token")).isInstanceOf(InvalidRefreshTokenException.class);
        assertThatThrownBy(() -> authService.refresh(null)).isInstanceOf(InvalidRefreshTokenException.class);
    }

    @Test
    void roleChangesApplyOnRefreshAndDisablingRevokesTokens() {
        User user = createCashier();
        String token = authService.login(user.getUsername(), PASSWORD).refreshToken();

        authService.updateRoles(user.getId(), Set.of(Role.MANAGER));
        AuthController.AuthResponse renewed = authService.refresh(token);
        assertThat(renewed.user().roles()).containsExactly("MANAGER");

        authService.updateEnabled(user.getId(), false);
        assertThatThrownBy(() -> authService.refresh(renewed.refreshToken()))
                .isInstanceOf(InvalidRefreshTokenException.class);
    }

    @Test
    void expiredRefreshTokensAreRejected() {
        User user = createCashier();
        String token = authService.login(user.getUsername(), PASSWORD).refreshToken();
        jdbc.update("UPDATE public.auth_refresh_token SET expires_at = now() - INTERVAL '1 second' WHERE user_id = ?",
                user.getId());

        assertThatThrownBy(() -> authService.refresh(token)).isInstanceOf(InvalidRefreshTokenException.class);
    }
}

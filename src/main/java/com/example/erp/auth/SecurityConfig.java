package com.example.erp.auth;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.Collection;

@Configuration
@EnableMethodSecurity
class SecurityConfig {

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    SecretKey jwtSecretKey(@Value("${app.security.jwt-secret}") String secret) {
        if (secret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException("JWT_SECRET must be at least 32 bytes long");
        }
        return new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
    }

    @Bean
    JwtEncoder jwtEncoder(SecretKey jwtSecretKey) {
        return NimbusJwtEncoder.withSecretKey(jwtSecretKey).build();
    }

    @Bean
    JwtDecoder jwtDecoder(SecretKey jwtSecretKey,
                          @Value("${app.security.jwt-issuer}") String issuer,
                          @Value("${app.security.jwt-audience}") String audience) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(jwtSecretKey)
                .macAlgorithm(MacAlgorithm.HS256)
                .build();

        OAuth2TokenValidator<Jwt> issuerValidator = JwtValidators.createDefaultWithIssuer(issuer);
        OAuth2TokenValidator<Jwt> audienceValidator = new org.springframework.security.oauth2.jwt.JwtClaimValidator<Collection<String>>(
                "aud",
                claim -> claim != null && claim.contains(audience));
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(issuerValidator, audienceValidator));
        return decoder;
    }

    @Bean
    JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter authorities = new JwtGrantedAuthoritiesConverter();
        authorities.setAuthoritiesClaimName("roles");
        authorities.setAuthorityPrefix("ROLE_");

        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(authorities);
        converter.setPrincipalClaimName("sub");
        return converter;
    }

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http,
                                            JwtAuthenticationConverter jwtAuthenticationConverter) throws Exception {
        http
                .csrf(csrf -> csrf.disable())
                .cors(Customizer.withDefaults())
                .headers(headers -> headers
                        .contentTypeOptions(Customizer.withDefaults())
                        .frameOptions(frame -> frame.deny())
                        .referrerPolicy(referrer -> referrer.policy(
                                org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN)))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/api/auth/login", "/api/auth/register", "/api/auth/setup-status",
                                "/api/auth/refresh", "/api/auth/logout").permitAll()
                        .requestMatchers("/api/store/auth/login", "/api/store/auth/register",
                                "/api/store/auth/refresh", "/api/store/auth/logout").permitAll()
                        .requestMatchers("/api/store/products", "/api/store/products/**").permitAll()
                        .requestMatchers("/api/online-orders", "/api/online-orders/**")
                        .hasAnyRole("ADMIN", "MANAGER", "CASHIER")
                        .requestMatchers("/uploads/products/**").permitAll()
                        .requestMatchers(HttpMethod.GET, "/health/live", "/health/ready").permitAll()
                        // The pairing token is the authentication mechanism for the phone scanner.
                        .requestMatchers("/api/pos/scanner-sessions/**").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/store/stripe/webhook").permitAll()
                        // Shared staff reads must exclude self-registered CUSTOMER accounts.
                        .requestMatchers(HttpMethod.GET,
                                "/api/inventory/products/**",
                                "/api/inventory/stock/**",
                                "/api/pricing/prices/**",
                                "/api/pricing/promotions/**",
                                "/api/pos/tills/**",
                                "/api/pos/sessions/**",
                                "/api/pos/transactions/**",
                                "/api/procurement/alerts",
                                "/api/procurement/suppliers/**")
                        .hasAnyRole("ADMIN", "MANAGER", "CASHIER", "INVENTORY_MANAGER", "ACCOUNTANT")
                        .requestMatchers(HttpMethod.GET, "/api/procurement/orders", "/api/procurement/orders/**")
                        .hasAnyRole("ADMIN", "MANAGER", "INVENTORY_MANAGER", "ACCOUNTANT")
                        .requestMatchers("/api/inventory/**")
                        .hasAnyRole("ADMIN", "MANAGER", "INVENTORY_MANAGER")
                        .requestMatchers("/api/pricing/**")
                        .hasAnyRole("ADMIN", "MANAGER", "INVENTORY_MANAGER")
                        .requestMatchers("/api/pos/**")
                        .hasAnyRole("ADMIN", "MANAGER", "CASHIER")
                        .requestMatchers("/api/procurement/**")
                        .hasAnyRole("ADMIN", "MANAGER", "INVENTORY_MANAGER")
                        // Inventory managers see where their purchase orders stand in Finance (to invoice, paid...).
                        .requestMatchers(HttpMethod.GET, "/api/finance/purchase-order-billing")
                        .hasAnyRole("ADMIN", "MANAGER", "ACCOUNTANT", "INVENTORY_MANAGER")
                        .requestMatchers("/api/finance/**")
                        .hasAnyRole("ADMIN", "MANAGER", "ACCOUNTANT")
                        .requestMatchers("/api/store/**")
                        .hasRole("CUSTOMER")
                        .anyRequest().authenticated())
                .oauth2ResourceServer(oauth2 -> oauth2.jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter)));
        return http.build();
    }
}

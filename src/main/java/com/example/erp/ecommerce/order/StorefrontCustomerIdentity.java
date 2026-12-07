package com.example.erp.ecommerce.order;

import com.example.erp.auth.AuthService;
import org.springframework.stereotype.Component;

import java.util.UUID;

/** Resolves storefront usernames to enabled customer identities. */
@Component
public class StorefrontCustomerIdentity {

    private final AuthService authService;

    StorefrontCustomerIdentity(AuthService authService) {
        this.authService = authService;
    }

    public UUID customerId(String username) {
        return authService.customerIdForUsername(username);
    }
}

package com.example.erp.auth;

/** The refresh token is missing, unknown, expired, revoked, or its user is disabled. */
public class InvalidRefreshTokenException extends RuntimeException {
    public InvalidRefreshTokenException() {
        super("Session expirée. Veuillez vous reconnecter.");
    }
}

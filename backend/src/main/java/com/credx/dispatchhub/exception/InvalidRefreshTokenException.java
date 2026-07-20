package com.credx.dispatchhub.exception;

/**
 * Refresh token is unknown, expired, or already revoked.
 *
 * <p>The message is deliberately uniform across all three cases so the endpoint
 * cannot be used to probe which tokens ever existed.
 */
public class InvalidRefreshTokenException extends RuntimeException {

    public InvalidRefreshTokenException() {
        super("Refresh token is invalid or has expired. Please sign in again.");
    }
}

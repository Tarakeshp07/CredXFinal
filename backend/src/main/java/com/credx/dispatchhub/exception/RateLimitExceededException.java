package com.credx.dispatchhub.exception;

import lombok.Getter;

/**
 * Thrown when an authenticated caller exhausts their token bucket. Carries the
 * refill wait so the handler can emit an accurate {@code Retry-After}.
 */
@Getter
public class RateLimitExceededException extends RuntimeException {

    private final long retryAfterSeconds;

    public RateLimitExceededException(long retryAfterSeconds) {
        super("Too many requests. Please retry in " + retryAfterSeconds + " seconds.");
        this.retryAfterSeconds = retryAfterSeconds;
    }
}

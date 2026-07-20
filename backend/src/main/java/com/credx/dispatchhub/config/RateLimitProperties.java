package com.credx.dispatchhub.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Limits for the {@code @RateLimited} aspect, bound to {@code dispatchhub.ratelimit.*}
 * in application.yml - same shape as {@link FareProperties}.
 *
 * <p>{@code enabled=false} is the escape hatch used by the integration tests,
 * which would otherwise trip the limiter while driving a trip lifecycle.
 */
@Component
@ConfigurationProperties(prefix = "dispatchhub.ratelimit")
@Getter
@Setter
public class RateLimitProperties {

    private boolean enabled = true;

    /** Requests allowed inside one refill window. */
    private int capacity = 5;

    /** Length of the refill window, in seconds. */
    private long refillPeriodSeconds = 60;
}

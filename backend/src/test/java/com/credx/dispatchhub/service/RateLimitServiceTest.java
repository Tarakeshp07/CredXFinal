package com.credx.dispatchhub.service;

import com.credx.dispatchhub.config.RateLimitProperties;
import io.github.bucket4j.ConsumptionProbe;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Bucket arithmetic for the trip-request limiter. These are deliberately
 * pure-unit: no Spring context, no clock manipulation, so they stay fast and
 * run in the default (offline) suite.
 */
class RateLimitServiceTest {

    private static final int CAPACITY = 5;
    private static final long REFILL_SECONDS = 60;

    private RateLimitService service;

    @BeforeEach
    void setUp() {
        RateLimitProperties properties = new RateLimitProperties();
        properties.setEnabled(true);
        properties.setCapacity(CAPACITY);
        properties.setRefillPeriodSeconds(REFILL_SECONDS);
        service = new RateLimitService(properties);
    }

    @Nested
    @DisplayName("tryConsume")
    class TryConsume {

        @Test
        @DisplayName("allows exactly capacity requests, then refuses")
        void allowsUpToCapacity() {
            for (int i = 1; i <= CAPACITY; i++) {
                assertThat(service.tryConsume("trip-request", 1L).isConsumed())
                        .as("request %d of %d should be allowed", i, CAPACITY)
                        .isTrue();
            }

            assertThat(service.tryConsume("trip-request", 1L).isConsumed())
                    .as("request %d exceeds capacity", CAPACITY + 1)
                    .isFalse();
        }

        @Test
        @DisplayName("reports a positive refill wait once exhausted")
        void reportsRetryAfter() {
            for (int i = 0; i < CAPACITY; i++) {
                service.tryConsume("trip-request", 1L);
            }

            ConsumptionProbe probe = service.tryConsume("trip-request", 1L);

            assertThat(probe.isConsumed()).isFalse();
            assertThat(probe.getNanosToWaitForRefill()).isPositive();
        }

        @Test
        @DisplayName("buckets are per-user, so one rider cannot starve another")
        void bucketsAreScopedPerUser() {
            for (int i = 0; i < CAPACITY; i++) {
                service.tryConsume("trip-request", 1L);
            }
            assertThat(service.tryConsume("trip-request", 1L).isConsumed()).isFalse();

            assertThat(service.tryConsume("trip-request", 2L).isConsumed())
                    .as("a second rider has an untouched budget")
                    .isTrue();
        }

        @Test
        @DisplayName("buckets are per-key, so two endpoints do not share a budget")
        void bucketsAreScopedPerKey() {
            for (int i = 0; i < CAPACITY; i++) {
                service.tryConsume("trip-request", 1L);
            }
            assertThat(service.tryConsume("trip-request", 1L).isConsumed()).isFalse();

            assertThat(service.tryConsume("geocode", 1L).isConsumed())
                    .as("a different bucket family has its own budget")
                    .isTrue();
        }

        @Test
        @DisplayName("reset clears every bucket")
        void resetClearsBuckets() {
            for (int i = 0; i < CAPACITY; i++) {
                service.tryConsume("trip-request", 1L);
            }
            assertThat(service.tryConsume("trip-request", 1L).isConsumed()).isFalse();

            service.reset();

            assertThat(service.tryConsume("trip-request", 1L).isConsumed()).isTrue();
        }
    }
}

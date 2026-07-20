package com.credx.dispatchhub.service;

import com.credx.dispatchhub.config.RateLimitProperties;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import io.github.bucket4j.Refill;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-process token buckets, one per (bucket family, user).
 *
 * <p>Keyed on the authenticated user id rather than the client IP: behind a
 * proxy every rider shares an IP, so IP keying would let one rider starve the
 * rest.
 *
 * <p>State is per-instance. Running more than one backend replica gives each
 * its own budget, effectively multiplying the limit by the replica count -
 * swap in bucket4j-redis if that ever matters.
 */
@Service
@RequiredArgsConstructor
public class RateLimitService {

    private final RateLimitProperties properties;

    private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();

    /**
     * Attempts to spend one token for this user in the named bucket family.
     * Returns the probe so the caller can read the refill wait for Retry-After.
     */
    public ConsumptionProbe tryConsume(String key, Long userId) {
        Bucket bucket = buckets.computeIfAbsent(key + ":" + userId, k -> newBucket());
        return bucket.tryConsumeAndReturnRemaining(1);
    }

    private Bucket newBucket() {
        // Greedy refill drips tokens back continuously rather than all at once
        // on a window boundary, which avoids a thundering herd at each tick.
        Refill refill = Refill.greedy(
                properties.getCapacity(),
                Duration.ofSeconds(properties.getRefillPeriodSeconds()));
        Bandwidth limit = Bandwidth.classic(properties.getCapacity(), refill);
        return Bucket.builder().addLimit(limit).build();
    }

    /** Drops all buckets. Test seam - lets a test start from a clean budget. */
    public void reset() {
        buckets.clear();
    }
}

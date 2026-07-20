package com.credx.dispatchhub.service;

import com.credx.dispatchhub.config.FareProperties;
import com.credx.dispatchhub.enums.DriverStatus;
import com.credx.dispatchhub.enums.TripStatus;
import com.credx.dispatchhub.repository.DriverProfileRepository;
import com.credx.dispatchhub.repository.TripRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Computes a demand/supply surge multiplier from live conditions.
 *
 * <p>Replaces the static {@code dispatchhub.fare.surge-multiplier} with a value
 * derived from open trip requests versus available drivers.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SurgePricingService {

    /**
     * ratio (demand/supply) -> multiplier, as an upper-bound-inclusive ladder.
     *
     * <p>Banded rather than continuous on purpose: a smooth function makes the
     * quoted price jitter on every request as counts wobble by one, which reads
     * as the app being broken. A NavigableMap makes the boundaries explicit and
     * directly assertable in tests.
     */
    private static final NavigableMap<Double, BigDecimal> BANDS = new TreeMap<>();

    static {
        BANDS.put(1.0, new BigDecimal("1.0"));
        BANDS.put(2.0, new BigDecimal("1.3"));
        BANDS.put(3.0, new BigDecimal("1.6"));
    }

    /** Applied above the highest band. */
    private static final BigDecimal TOP_BAND = new BigDecimal("2.0");

    private final TripRepository tripRepository;
    private final DriverProfileRepository driverProfileRepository;
    private final FareProperties fareProperties;

    private record Cached(BigDecimal value, Instant computedAt) {
    }

    private final AtomicReference<Cached> memo = new AtomicReference<>();

    /**
     * Current multiplier, memoised for {@code surge-recompute-seconds}.
     *
     * <p>Hand-rolled memo rather than {@code @Cacheable}: the project has no
     * cache starter, and Spring's default ConcurrentMapCacheManager has no TTL,
     * so a cached surge value would never expire. Without any caching every
     * fare estimate would run two COUNT queries.
     */
    @Transactional(readOnly = true)
    public BigDecimal currentMultiplier() {
        if (!fareProperties.isSurgeDynamicEnabled()) {
            return fareProperties.getSurgeMultiplier();
        }

        Cached cached = memo.get();
        if (cached != null && !isStale(cached)) {
            return cached.value();
        }

        BigDecimal computed = compute();
        memo.set(new Cached(computed, Instant.now()));
        return computed;
    }

    private boolean isStale(Cached cached) {
        return Duration.between(cached.computedAt(), Instant.now())
                .compareTo(Duration.ofSeconds(fareProperties.getSurgeRecomputeSeconds())) > 0;
    }

    private BigDecimal compute() {
        long demand = tripRepository.countByStatus(TripStatus.REQUESTED);
        // AVAILABLE, not "ONLINE" - DriverStatus is OFFLINE / AVAILABLE / ON_TRIP.
        // Drivers already ON_TRIP are supply that cannot be dispatched.
        long supply = driverProfileRepository.countByStatus(DriverStatus.AVAILABLE);

        double ratio = demand / (double) Math.max(supply, 1);
        BigDecimal banded = bandFor(ratio);
        BigDecimal clamped = clamp(banded);

        log.debug("Surge recomputed: demand={} supply={} ratio={} multiplier={}",
                demand, supply, ratio, clamped);
        return clamped;
    }

    /** Visible for testing: the pure ratio -> multiplier mapping. */
    BigDecimal bandFor(double ratio) {
        var entry = BANDS.ceilingEntry(ratio);
        return entry == null ? TOP_BAND : entry.getValue();
    }

    /** Visible for testing: config-driven floor and ceiling. */
    BigDecimal clamp(BigDecimal multiplier) {
        BigDecimal min = fareProperties.getSurgeMin();
        BigDecimal max = fareProperties.getSurgeMax();

        if (min != null && multiplier.compareTo(min) < 0) {
            return min;
        }
        if (max != null && multiplier.compareTo(max) > 0) {
            return max;
        }
        return multiplier;
    }

    /** Test seam: forces the next read to recompute. */
    void invalidate() {
        memo.set(null);
    }
}

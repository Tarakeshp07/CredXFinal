package com.credx.dispatchhub.geocoding;

import com.credx.dispatchhub.config.GeocodingProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Offline geocoder. Always registered, always last, and never returns empty.
 *
 * <p>This is what makes offline degradation structural rather than an error
 * path: because the terminal provider cannot fail, GeocodingService has no
 * "nothing resolved" case to handle for a non-blank query.
 *
 * <p>Known landmarks resolve to their real coordinates. Anything else gets a
 * deterministic pseudo-location derived from a hash of the normalised address.
 * Both properties matter for the demo:
 *
 * <ul>
 *   <li><b>Deterministic</b> - the same address always yields the same pin, so
 *       a fare estimate does not flicker while the rider keeps typing.
 *   <li><b>Distinct</b> - different addresses yield different pins, so distance
 *       and fare visibly change between two destinations. A constant fallback
 *       would reproduce exactly the hardcoded-placeholder problem this feature
 *       exists to remove.
 * </ul>
 */
@Component
@Order(100)
@RequiredArgsConstructor
public class LocalGazetteerGeocodingProvider implements GeocodingProvider {

    /** Roughly ±0.05 degrees, about ±5 km at San Francisco's latitude. */
    private static final double SPREAD_DEGREES = 0.05;
    private static final int HASH_BUCKETS = 2000;

    private static final Map<String, Coordinates> LANDMARKS = Map.ofEntries(
            Map.entry("ferry building", new Coordinates(37.7955, -122.3937, "Ferry Building, San Francisco, CA")),
            Map.entry("coit tower", new Coordinates(37.8024, -122.4058, "Coit Tower, San Francisco, CA")),
            Map.entry("golden gate park", new Coordinates(37.7694, -122.4862, "Golden Gate Park, San Francisco, CA")),
            Map.entry("golden gate bridge", new Coordinates(37.8199, -122.4783, "Golden Gate Bridge, San Francisco, CA")),
            Map.entry("fishermans wharf", new Coordinates(37.8080, -122.4177, "Fisherman's Wharf, San Francisco, CA")),
            Map.entry("union square", new Coordinates(37.7880, -122.4075, "Union Square, San Francisco, CA")),
            Map.entry("chase center", new Coordinates(37.7680, -122.3877, "Chase Center, San Francisco, CA")),
            Map.entry("oracle park", new Coordinates(37.7786, -122.3893, "Oracle Park, San Francisco, CA")),
            Map.entry("mission dolores park", new Coordinates(37.7596, -122.4269, "Mission Dolores Park, San Francisco, CA")),
            Map.entry("presidio", new Coordinates(37.7989, -122.4662, "Presidio of San Francisco, CA")),
            Map.entry("lombard street", new Coordinates(37.8021, -122.4187, "Lombard Street, San Francisco, CA")),
            Map.entry("alcatraz", new Coordinates(37.8270, -122.4230, "Alcatraz Island, San Francisco, CA")),
            Map.entry("sfo", new Coordinates(37.6213, -122.3790, "San Francisco International Airport (SFO)")),
            Map.entry("san francisco international airport", new Coordinates(37.6213, -122.3790, "San Francisco International Airport (SFO)")),
            Map.entry("jack london square", new Coordinates(37.7949, -122.2770, "Jack London Square, Oakland, CA")),
            Map.entry("oakland", new Coordinates(37.8044, -122.2711, "Oakland, CA")),
            Map.entry("berkeley", new Coordinates(37.8715, -122.2730, "Berkeley, CA"))
    );

    private final GeocodingProperties properties;

    @Override
    public String name() {
        return "local";
    }

    @Override
    public Optional<Coordinates> geocode(String address) {
        String normalized = normalize(address);
        if (normalized.isEmpty()) {
            return Optional.empty();
        }

        Coordinates landmark = LANDMARKS.get(normalized);
        if (landmark != null) {
            return Optional.of(landmark);
        }

        // Also match when the query merely contains a known landmark, so
        // "123 Ferry Building Plaza, SF" still lands in the right place.
        for (Map.Entry<String, Coordinates> entry : LANDMARKS.entrySet()) {
            if (normalized.contains(entry.getKey())) {
                return Optional.of(entry.getValue());
            }
        }

        return Optional.of(deriveFromHash(normalized, address));
    }

    /**
     * Two independent offsets from the configured centre, taken from different
     * halves of the hash so latitude and longitude do not move in lockstep
     * (which would put every derived address on a single diagonal line).
     */
    private Coordinates deriveFromHash(String normalized, String originalAddress) {
        int hash = normalized.hashCode();

        double latOffset = offset(Math.abs(hash % HASH_BUCKETS));
        double lngOffset = offset(Math.abs((hash / HASH_BUCKETS) % HASH_BUCKETS));

        return new Coordinates(
                properties.getFallbackCenterLat() + latOffset,
                properties.getFallbackCenterLng() + lngOffset,
                originalAddress.trim());
    }

    private double offset(int bucket) {
        // Map [0, HASH_BUCKETS) onto [-SPREAD, +SPREAD).
        return ((bucket / (double) HASH_BUCKETS) * 2 - 1) * SPREAD_DEGREES;
    }

    /**
     * Lowercase, strip punctuation, collapse whitespace.
     *
     * <p>Public because GeocodingService keys its cache with the same function:
     * two normalisers that could drift apart would mean cache misses on
     * addresses that differ only in punctuation.
     */
    public static String normalize(String address) {
        if (address == null) {
            return "";
        }
        return address.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9\\s]", "")
                .replaceAll("\\s+", " ")
                .trim();
    }
}

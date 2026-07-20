package com.credx.dispatchhub.service;

import com.credx.dispatchhub.config.GeocodingProperties;
import com.credx.dispatchhub.dto.response.GeocodeResponse;
import com.credx.dispatchhub.exception.AddressNotResolvableException;
import com.credx.dispatchhub.geocoding.Coordinates;
import com.credx.dispatchhub.geocoding.GeocodingProvider;
import com.credx.dispatchhub.geocoding.LocalGazetteerGeocodingProvider;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Composite geocoder: tries each registered provider in order and caches the
 * first answer.
 *
 * <p>Providers are injected as a list ordered by @Order, so a remote provider
 * (when enabled) is tried first and the local gazetteer acts as the terminal
 * fallback.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class GeocodingService {

    private static final int MIN_ADDRESS_LENGTH = 3;

    private final List<GeocodingProvider> providers;
    private final GeocodingProperties properties;

    private record CachedResult(Coordinates coordinates, String provider) {
    }

    /**
     * Bounded LRU. Addresses repeat heavily (a debounced input re-sends the
     * same string, and riders reuse the same few destinations) and remote
     * providers rate-limit, so caching is what keeps this usable.
     *
     * <p>Synchronized rather than ConcurrentHashMap because LinkedHashMap's
     * access-order eviction mutates on read, so reads cannot run concurrently.
     */
    private final Map<String, CachedResult> cache = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, CachedResult> eldest) {
            return size() > properties.getCacheMaxEntries();
        }
    };

    public GeocodeResponse geocode(String address) {
        String normalized = LocalGazetteerGeocodingProvider.normalize(address);

        // The ONLY failure mode. Every other input resolves, because the local
        // provider is terminal and never returns empty.
        if (normalized.length() < MIN_ADDRESS_LENGTH) {
            throw new AddressNotResolvableException(
                    "Enter at least " + MIN_ADDRESS_LENGTH + " characters of an address");
        }

        CachedResult cached = readCache(normalized);
        if (cached != null) {
            return toResponse(cached);
        }

        for (GeocodingProvider provider : providers) {
            Optional<Coordinates> resolved = provider.geocode(address);
            if (resolved.isPresent()) {
                if (!"local".equals(provider.name())) {
                    log.debug("Geocoded '{}' via {}", address, provider.name());
                } else if (providers.size() > 1) {
                    // Only interesting when a remote provider was configured and
                    // did not answer - tells an operator the stack is degraded.
                    log.warn("Geocoding fell back to the local gazetteer for '{}'", address);
                }

                CachedResult result = new CachedResult(resolved.get(), provider.name());
                writeCache(normalized, result);
                return toResponse(result);
            }
        }

        // Unreachable while LocalGazetteerGeocodingProvider is registered.
        throw new AddressNotResolvableException("Could not resolve that address");
    }

    private CachedResult readCache(String key) {
        synchronized (cache) {
            return cache.get(key);
        }
    }

    private void writeCache(String key, CachedResult result) {
        synchronized (cache) {
            cache.put(key, result);
        }
    }

    private GeocodeResponse toResponse(CachedResult result) {
        return GeocodeResponse.builder()
                .lat(result.coordinates().lat())
                .lng(result.coordinates().lng())
                .formattedAddress(result.coordinates().formattedAddress())
                .provider(result.provider())
                .build();
    }
}

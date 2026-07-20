package com.credx.dispatchhub.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Bound to {@code dispatchhub.geocoding.*}. */
@Component
@ConfigurationProperties(prefix = "dispatchhub.geocoding")
@Getter
@Setter
public class GeocodingProperties {

    /**
     * {@code local} (default) or {@code nominatim}.
     *
     * <p>Defaults to local so a fresh `docker compose up` works with no
     * outbound network at all. Using a real provider is an explicit opt-in.
     */
    private String provider = "local";

    private String baseUrl = "https://nominatim.openstreetmap.org";

    /** OpenStreetMap's usage policy requires an identifying User-Agent. */
    private String userAgent = "DispatchHub/0.1 (dispatchhub demo)";

    /**
     * Short on purpose. This call sits in the rider's typing path, so an
     * unreachable provider has to fail fast and fall through to the local
     * gazetteer rather than hanging the fare preview.
     */
    private int connectTimeoutMs = 2000;
    private int readTimeoutMs = 3000;

    /** Bound on the in-memory lookup cache. */
    private int cacheMaxEntries = 1000;

    /** Centre used by the local provider's deterministic fallback. */
    private double fallbackCenterLat = 37.7749;
    private double fallbackCenterLng = -122.4194;
}

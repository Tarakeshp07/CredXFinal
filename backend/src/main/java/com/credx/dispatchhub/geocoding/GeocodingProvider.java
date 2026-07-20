package com.credx.dispatchhub.geocoding;

import java.util.Optional;

/**
 * Turns a free-text address into coordinates.
 *
 * <p>An interface so the provider is swappable and tests never touch the
 * network. Implementations must return {@link Optional#empty()} rather than
 * throwing when they cannot resolve or cannot be reached - GeocodingService
 * treats empty as "try the next provider".
 */
public interface GeocodingProvider {

    /** Stable identifier, surfaced in the API response so the source is visible. */
    String name();

    Optional<Coordinates> geocode(String address);
}

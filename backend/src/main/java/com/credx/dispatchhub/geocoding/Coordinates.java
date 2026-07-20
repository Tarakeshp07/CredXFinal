package com.credx.dispatchhub.geocoding;

/**
 * A resolved location.
 *
 * @param formattedAddress the provider's canonical rendering of the query, so
 *                         the rider can confirm what was actually resolved
 *                         before committing to a trip
 */
public record Coordinates(double lat, double lng, String formattedAddress) {
}

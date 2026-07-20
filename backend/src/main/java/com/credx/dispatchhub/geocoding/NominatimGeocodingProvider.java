package com.credx.dispatchhub.geocoding;

import com.credx.dispatchhub.config.GeocodingProperties;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

import java.time.Duration;
import java.util.Optional;

/**
 * OpenStreetMap Nominatim geocoder. No API key required.
 *
 * <p>Registered only when {@code dispatchhub.geocoding.provider=nominatim}, so
 * the default configuration makes no outbound calls at all.
 *
 * <p>Ordered ahead of the local gazetteer: real results win, and the local
 * provider catches whatever this cannot answer.
 */
@Component
@ConditionalOnProperty(name = "dispatchhub.geocoding.provider", havingValue = "nominatim")
@Order(10)
@Slf4j
public class NominatimGeocodingProvider implements GeocodingProvider {

    private final RestClient restClient;
    private final GeocodingProperties properties;

    public NominatimGeocodingProvider(GeocodingProperties properties) {
        this.properties = properties;

        // Explicit timeouts, not the JDK defaults (which are effectively
        // infinite). Without them an unreachable provider would park a request
        // thread indefinitely and the whole fare preview would hang rather than
        // degrading to the local gazetteer.
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofMillis(properties.getConnectTimeoutMs()));
        requestFactory.setReadTimeout(Duration.ofMillis(properties.getReadTimeoutMs()));

        this.restClient = RestClient.builder()
                .baseUrl(properties.getBaseUrl())
                .requestFactory(requestFactory)
                // Required by the OSM usage policy; requests without it get blocked.
                .defaultHeader("User-Agent", properties.getUserAgent())
                .build();
    }

    @Override
    public String name() {
        return "nominatim";
    }

    @Override
    public Optional<Coordinates> geocode(String address) {
        try {
            String path = UriComponentsBuilder.fromPath("/search")
                    .queryParam("q", address)
                    .queryParam("format", "json")
                    .queryParam("limit", 1)
                    .build()
                    .toUriString();

            JsonNode results = restClient.get().uri(path).retrieve().body(JsonNode.class);

            if (results == null || !results.isArray() || results.isEmpty()) {
                return Optional.empty();
            }

            JsonNode first = results.get(0);
            return Optional.of(new Coordinates(
                    first.get("lat").asDouble(),
                    first.get("lon").asDouble(),
                    first.path("display_name").asText(address)));
        } catch (Exception e) {
            // Any failure - timeout, DNS, rate limit, malformed payload - is a
            // fall-through, never a propagated error. The contract with
            // GeocodingService is "empty means try the next provider".
            log.warn("Nominatim geocoding failed for '{}': {}", address, e.getMessage());
            return Optional.empty();
        }
    }
}

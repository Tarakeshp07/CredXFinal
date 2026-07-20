package com.credx.dispatchhub.geocoding;

import com.credx.dispatchhub.config.GeocodingProperties;
import com.credx.dispatchhub.util.GeoUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The two properties the demo depends on: same address -> same pin (so the fare
 * preview is stable while typing), different address -> different pin (so the
 * fare actually responds to what the rider types).
 */
class LocalGazetteerGeocodingProviderTest {

    private LocalGazetteerGeocodingProvider provider;

    @BeforeEach
    void setUp() {
        GeocodingProperties properties = new GeocodingProperties();
        properties.setFallbackCenterLat(37.7749);
        properties.setFallbackCenterLng(-122.4194);
        provider = new LocalGazetteerGeocodingProvider(properties);
    }

    @Test
    @DisplayName("known landmarks resolve to their real coordinates")
    void resolvesKnownLandmark() {
        var ferry = provider.geocode("Ferry Building").orElseThrow();

        assertThat(ferry.lat()).isCloseTo(37.7955, org.assertj.core.data.Offset.offset(0.01));
        assertThat(ferry.lng()).isCloseTo(-122.3937, org.assertj.core.data.Offset.offset(0.01));
        assertThat(ferry.formattedAddress()).contains("Ferry Building");
    }

    @ParameterizedTest(name = "\"{0}\" still matches the Ferry Building")
    @ValueSource(strings = {
            "ferry building",
            "FERRY BUILDING",
            "  Ferry   Building  ",
            "Ferry Building, San Francisco, CA",
            "1 Ferry Building Plaza"
    })
    @DisplayName("landmark matching survives case, spacing, punctuation and surrounding text")
    void landmarkMatchingIsForgiving(String query) {
        var resolved = provider.geocode(query).orElseThrow();

        assertThat(resolved.lat()).isCloseTo(37.7955, org.assertj.core.data.Offset.offset(0.01));
    }

    @Test
    @DisplayName("an unknown address still resolves - the local provider is terminal")
    void unknownAddressStillResolves() {
        assertThat(provider.geocode("419 Nonexistent Way, Nowhere")).isPresent();
    }

    @Test
    @DisplayName("the same unknown address always resolves to the same pin")
    void derivedCoordinatesAreDeterministic() {
        var first = provider.geocode("742 Evergreen Terrace").orElseThrow();
        var second = provider.geocode("742 Evergreen Terrace").orElseThrow();

        // Otherwise the fare estimate would drift on every keystroke.
        assertThat(first.lat()).isEqualTo(second.lat());
        assertThat(first.lng()).isEqualTo(second.lng());
    }

    @Test
    @DisplayName("different unknown addresses resolve far enough apart to change a fare")
    void derivedCoordinatesAreDistinct() {
        var a = provider.geocode("742 Evergreen Terrace").orElseThrow();
        var b = provider.geocode("31 Spooner Street").orElseThrow();

        double distanceKm = GeoUtils.distanceKm(a.lat(), a.lng(), b.lat(), b.lng());

        // A constant fallback would reproduce exactly the hardcoded-placeholder
        // problem this feature exists to remove.
        assertThat(distanceKm)
                .as("distinct addresses must produce a measurably different route")
                .isGreaterThan(0.1);
    }

    @Test
    @DisplayName("derived coordinates stay near the configured centre")
    void derivedCoordinatesStayNearCentre() {
        var resolved = provider.geocode("somewhere entirely made up").orElseThrow();

        double distanceKm = GeoUtils.distanceKm(37.7749, -122.4194, resolved.lat(), resolved.lng());

        assertThat(distanceKm)
                .as("a derived pin should be plausibly local, not on another continent")
                .isLessThan(15.0);
    }

    @Test
    @DisplayName("a blank address resolves to nothing, leaving validation to the service")
    void blankAddressIsEmpty() {
        assertThat(provider.geocode("   ")).isEmpty();
        assertThat(provider.geocode("")).isEmpty();
    }
}

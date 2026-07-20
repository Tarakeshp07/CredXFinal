package com.credx.dispatchhub.util;

import org.assertj.core.data.Offset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Regression tests for BUG-01: haversine was fed raw degrees instead of radians,
 * which inflated every distance by a factor of 180/pi.
 */
class GeoUtilsTest {

    /** Great-circle arc of one degree: 6371 km * (pi / 180). */
    private static final double ONE_DEGREE_KM = 111.19;

    private static final Offset<Double> EXACT = Offset.offset(1e-9);
    private static final Offset<Double> TIGHT = Offset.offset(0.05);

    @Test
    @DisplayName("identical points are zero km apart")
    void identicalPointsAreZero() {
        assertThat(GeoUtils.distanceKm(37.7749, -122.4194, 37.7749, -122.4194))
                .isCloseTo(0.0, EXACT);
    }

    @Test
    @DisplayName("one degree of latitude is ~111.19 km (analytic check)")
    void oneDegreeOfLatitude() {
        // A meridian arc is the same length at any longitude or latitude.
        assertThat(GeoUtils.distanceKm(0.0, 0.0, 1.0, 0.0)).isCloseTo(ONE_DEGREE_KM, TIGHT);
        assertThat(GeoUtils.distanceKm(37.0, -122.0, 38.0, -122.0)).isCloseTo(ONE_DEGREE_KM, TIGHT);
    }

    @Test
    @DisplayName("one degree of longitude shrinks with cos(latitude)")
    void oneDegreeOfLongitudeShrinksWithLatitude() {
        // At the equator a degree of longitude is a full 111.19 km...
        assertThat(GeoUtils.distanceKm(0.0, 0.0, 0.0, 1.0)).isCloseTo(ONE_DEGREE_KM, TIGHT);

        // ...but at 60 deg N it is cos(60) = 0.5 of that. This only holds if
        // lat1/lat2 actually reach Math.cos as radians, so this case catches a
        // partial fix that converts the deltas but forgets the two latitudes.
        assertThat(GeoUtils.distanceKm(60.0, 0.0, 60.0, 1.0))
                .isCloseTo(ONE_DEGREE_KM / 2.0, TIGHT);
    }

    @Test
    @DisplayName("San Francisco -> Oakland is ~13 km (the documented sample trip)")
    void sanFranciscoToOakland() {
        assertThat(GeoUtils.distanceKm(37.7749, -122.4194, 37.8044, -122.2711))
                .isBetween(13.0, 14.0);
    }

    @Test
    @DisplayName("long trips scale sensibly instead of distorting")
    void longTripsScaleSensibly() {
        // LAX -> JFK, a widely published great-circle distance of ~3970 km.
        assertThat(GeoUtils.distanceKm(33.9416, -118.4085, 40.6413, -73.7781))
                .isBetween(3900.0, 4050.0);
    }

    @Test
    @DisplayName("distance grows monotonically as the trip gets longer")
    void distanceGrowsMonotonically() {
        double shortHop = GeoUtils.distanceKm(37.7749, -122.4194, 37.7839, -122.4194);
        double cityTrip = GeoUtils.distanceKm(37.7749, -122.4194, 37.8044, -122.2711);
        double regional = GeoUtils.distanceKm(37.7749, -122.4194, 38.2000, -122.4194);

        assertThat(shortHop).isLessThan(cityTrip);
        assertThat(cityTrip).isLessThan(regional);
        assertThat(shortHop).isCloseTo(1.0, TIGHT);
        assertThat(regional).isCloseTo(47.2, Offset.offset(0.5));
    }

    @Test
    @DisplayName("distance is symmetric")
    void distanceIsSymmetric() {
        double forward = GeoUtils.distanceKm(37.7749, -122.4194, 37.8044, -122.2711);
        double backward = GeoUtils.distanceKm(37.8044, -122.2711, 37.7749, -122.4194);

        assertThat(forward).isCloseTo(backward, EXACT);
    }

    @Test
    @DisplayName("antipodal points are ~half the Earth's circumference apart")
    void antipodalPoints() {
        // pi * 6371 = 20015 km. An upper-bound sanity check on the whole formula.
        assertThat(GeoUtils.distanceKm(0.0, 0.0, 0.0, 180.0))
                .isCloseTo(20015.0, Offset.offset(1.0));
    }
}

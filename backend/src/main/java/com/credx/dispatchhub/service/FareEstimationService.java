package com.credx.dispatchhub.service;

import com.credx.dispatchhub.config.FareProperties;
import com.credx.dispatchhub.dto.response.FareEstimateResponse;
import com.credx.dispatchhub.util.GeoUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;

@Service
@RequiredArgsConstructor
public class FareEstimationService {

    /**
     * Assumed average city-driving speed used to translate distance into a
     * rough duration for the per-minute portion of the fare.
     *
     * <p>Single source of truth: TripService previously repeated this as a bare
     * {@code 30.0} literal, so the two could silently diverge.
     */
    public static final double ASSUMED_AVERAGE_SPEED_KMH = 30.0;

    private final FareProperties fareProperties;
    private final SurgePricingService surgePricingService;

    public FareEstimateResponse estimate(double pickupLat, double pickupLng, double dropoffLat, double dropoffLng) {
        double distanceKm = GeoUtils.distanceKm(pickupLat, pickupLng, dropoffLat, dropoffLng);
        double durationMinutes = durationMinutesFor(distanceKm);

        // Read the multiplier ONCE and use the same value for both the charge
        // and the disclosure, so the number shown can never disagree with the
        // number applied.
        BigDecimal surgeMultiplier = surgePricingService.currentMultiplier();
        BigDecimal fare = calculateFare(distanceKm, durationMinutes, surgeMultiplier);

        return FareEstimateResponse.builder()
                .estimatedFare(fare)
                .distanceKm(round(distanceKm))
                .estimatedDurationMinutes(round(durationMinutes))
                .surgeMultiplier(surgeMultiplier)
                .build();
    }

    /** Duration implied by distance at the assumed average speed. */
    public double durationMinutesFor(double distanceKm) {
        return (distanceKm / ASSUMED_AVERAGE_SPEED_KMH) * 60.0;
    }

    /** Applies the live surge multiplier. */
    public BigDecimal calculateFare(double distanceKm, double durationMinutes) {
        return calculateFare(distanceKm, durationMinutes, surgePricingService.currentMultiplier());
    }

    /**
     * Fare formula, unchanged apart from taking the multiplier as an argument
     * rather than reading a static property.
     */
    public BigDecimal calculateFare(double distanceKm, double durationMinutes, BigDecimal surgeMultiplier) {
        BigDecimal distanceCost = fareProperties.getPerKmRate().multiply(BigDecimal.valueOf(distanceKm));
        BigDecimal timeCost = fareProperties.getPerMinuteRate().multiply(BigDecimal.valueOf(durationMinutes));

        BigDecimal total = fareProperties.getBaseFare()
                .add(distanceCost)
                .add(timeCost)
                .multiply(surgeMultiplier);

        return total.setScale(2, RoundingMode.HALF_UP);
    }

    public double distanceKm(double pickupLat, double pickupLng, double dropoffLat, double dropoffLng) {
        return GeoUtils.distanceKm(pickupLat, pickupLng, dropoffLat, dropoffLng);
    }

    private double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}

package com.credx.dispatchhub.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FareEstimateResponse {
    private BigDecimal estimatedFare;
    private double distanceKm;
    private double estimatedDurationMinutes;

    /**
     * The multiplier actually applied to estimatedFare. Returned so the client
     * can show a surge badge - pricing the rider cannot see is pricing they
     * cannot trust.
     */
    private BigDecimal surgeMultiplier;
}

package com.credx.dispatchhub.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;

/** One completed trip in a driver's earnings breakdown. */
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TripEarningLine {
    private Long tripId;
    private Instant completedAt;
    private String pickupAddress;
    private String dropoffAddress;
    private Double distanceKm;
    /** Null for trips completed before surge pricing shipped - render as "—", not 1.0x. */
    private BigDecimal surgeMultiplier;
    private BigDecimal finalFare;
}

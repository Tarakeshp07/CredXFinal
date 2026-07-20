package com.credx.dispatchhub.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * A driver's earnings for a period.
 *
 * <p>{@code netPayout = totalGross - commission}, both derived server-side so
 * the client never has to reproduce the payout maths.
 */
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DriverEarningsResponse {
    private Long driverId;
    private String driverName;

    private Instant periodFrom;
    private Instant periodTo;

    private BigDecimal totalGross;
    private long tripCount;
    private BigDecimal commissionRate;
    private BigDecimal commission;
    private BigDecimal netPayout;

    private List<TripEarningLine> lines;
}

package com.credx.dispatchhub.service;

import com.credx.dispatchhub.config.PayoutProperties;
import com.credx.dispatchhub.dto.response.DriverEarningsResponse;
import com.credx.dispatchhub.dto.response.TripEarningLine;
import com.credx.dispatchhub.entity.DriverProfile;
import com.credx.dispatchhub.entity.Trip;
import com.credx.dispatchhub.enums.TripStatus;
import com.credx.dispatchhub.exception.ResourceNotFoundException;
import com.credx.dispatchhub.repository.DriverProfileRepository;
import com.credx.dispatchhub.repository.TripRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * Read-only earnings aggregation for a driver. No new write paths - the data
 * already exists on completed trips.
 */
@Service
@RequiredArgsConstructor
public class EarningsService {

    private static final int DEFAULT_PERIOD_DAYS = 30;

    private final TripRepository tripRepository;
    private final DriverProfileRepository driverProfileRepository;
    private final PayoutProperties payoutProperties;

    /**
     * @param requesterUserId the authenticated caller
     * @param requesterRole   their role; ADMIN may read any driver
     */
    @Transactional(readOnly = true)
    public DriverEarningsResponse getDriverEarnings(Long driverProfileId,
                                                    Instant from,
                                                    Instant to,
                                                    Long requesterUserId,
                                                    String requesterRole,
                                                    Pageable pageable) {

        DriverProfile driver = driverProfileRepository.findByIdWithUser(driverProfileId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Driver profile not found with id: " + driverProfileId));

        assertMayViewEarnings(driverProfileId, requesterUserId, requesterRole);

        Instant periodTo = to != null ? to : Instant.now();
        Instant periodFrom = from != null
                ? from
                : periodTo.minus(DEFAULT_PERIOD_DAYS, ChronoUnit.DAYS);

        TripRepository.EarningsAggregate aggregate =
                tripRepository.sumEarnings(driverProfileId, periodFrom, periodTo);

        BigDecimal totalGross = scale(aggregate.getTotalGross());
        BigDecimal commissionRate = payoutProperties.getCommissionRate();
        BigDecimal commission = scale(totalGross.multiply(commissionRate));
        BigDecimal netPayout = scale(totalGross.subtract(commission));

        Page<Trip> trips = tripRepository.findByDriverIdAndStatusAndCompletedAtBetween(
                driverProfileId, TripStatus.COMPLETED, periodFrom, periodTo, pageable);

        return DriverEarningsResponse.builder()
                .driverId(driverProfileId)
                .driverName(driver.getUser().getFullName())
                .periodFrom(periodFrom)
                .periodTo(periodTo)
                .totalGross(totalGross)
                .tripCount(aggregate.getTripCount())
                .commissionRate(commissionRate)
                .commission(commission)
                .netPayout(netPayout)
                .lines(trips.getContent().stream().map(this::toLine).toList())
                .build();
    }

    /**
     * Ownership check, mirroring TripService#assertTripParty.
     *
     * <p>@PreAuthorize alone is not sufficient here: the security filter chain
     * already grants any DRIVER access to /api/drivers/**, so without this a
     * driver could read a colleague's earnings simply by changing the id in the
     * URL. Coarse role gate at the controller, fine-grained ownership here.
     */
    private void assertMayViewEarnings(Long driverProfileId, Long requesterUserId, String requesterRole) {
        if ("ADMIN".equals(requesterRole)) {
            return;
        }

        Long ownProfileId = driverProfileRepository.findByUserId(requesterUserId)
                .map(DriverProfile::getId)
                .orElseThrow(() -> new AccessDeniedException("You do not have a driver profile"));

        if (!ownProfileId.equals(driverProfileId)) {
            throw new AccessDeniedException("You may only view your own earnings");
        }
    }

    private TripEarningLine toLine(Trip trip) {
        return TripEarningLine.builder()
                .tripId(trip.getId())
                .completedAt(trip.getCompletedAt())
                .pickupAddress(trip.getPickupAddress())
                .dropoffAddress(trip.getDropoffAddress())
                .distanceKm(trip.getDistanceKm())
                .surgeMultiplier(trip.getSurgeMultiplier())
                .finalFare(trip.getFinalFare())
                .build();
    }

    private BigDecimal scale(BigDecimal value) {
        return (value == null ? BigDecimal.ZERO : value).setScale(2, RoundingMode.HALF_UP);
    }
}

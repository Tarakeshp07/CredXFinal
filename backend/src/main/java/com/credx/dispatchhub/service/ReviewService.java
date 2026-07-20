package com.credx.dispatchhub.service;

import com.credx.dispatchhub.dto.request.ReviewRequest;
import com.credx.dispatchhub.dto.response.ReviewResponse;
import com.credx.dispatchhub.entity.DriverProfile;
import com.credx.dispatchhub.entity.Review;
import com.credx.dispatchhub.entity.Trip;
import com.credx.dispatchhub.enums.TripStatus;
import com.credx.dispatchhub.exception.DuplicateResourceException;
import com.credx.dispatchhub.exception.InvalidTripStateException;
import com.credx.dispatchhub.exception.ResourceNotFoundException;
import com.credx.dispatchhub.repository.DriverProfileRepository;
import com.credx.dispatchhub.repository.ReviewRepository;
import com.credx.dispatchhub.repository.TripRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * Handles rider → driver ratings submitted after a trip completes.
 */
@Service
@RequiredArgsConstructor
public class ReviewService {

    private final ReviewRepository reviewRepository;
    private final TripRepository tripRepository;
    private final DriverProfileRepository driverProfileRepository;

    /**
     * Submits a rating + optional comment for the driver of a completed trip.
     *
     * <p>Preconditions (all throw before any write):
     * <ol>
     *   <li>Trip exists — otherwise {@link ResourceNotFoundException} (404).</li>
     *   <li>Trip belongs to {@code riderId} — otherwise {@link ResourceNotFoundException}
     *       (404; deliberately the same as "not found" to avoid leaking other
     *       riders' trip IDs).</li>
     *   <li>Trip status is {@code COMPLETED} — otherwise {@link InvalidTripStateException}
     *       (409).</li>
     *   <li>No review already exists for this trip — otherwise
     *       {@link DuplicateResourceException} (409, friendly message).</li>
     * </ol>
     *
     * <p>Side-effect: recomputes {@code DriverProfile.rating} as the simple average
     * of all reviews for that driver (including the one just persisted).
     */
    @Transactional
    public ReviewResponse submitReview(Long tripId, Long riderId, ReviewRequest request) {

        // 1. Load trip — 404 if absent
        Trip trip = tripRepository.findByIdWithRiderAndDriver(tripId)
                .orElseThrow(() -> new ResourceNotFoundException("Trip not found with id: " + tripId));

        // 2. Ownership check — treat "not my trip" as 404 to avoid leaking IDs
        if (!trip.getRider().getId().equals(riderId)) {
            throw new ResourceNotFoundException("Trip not found with id: " + tripId);
        }

        // 3. State check — must be COMPLETED to leave a review
        if (trip.getStatus() != TripStatus.COMPLETED) {
            throw new InvalidTripStateException(
                    "A review can only be submitted for a completed trip (current status: " + trip.getStatus() + ")");
        }

        // Completed trips always have a driver; guard defensively anyway
        DriverProfile driver = trip.getDriver();
        if (driver == null) {
            throw new InvalidTripStateException("Trip has no assigned driver and cannot be reviewed");
        }

        // 4. Duplicate guard — friendly 409 before the DB unique constraint fires
        if (reviewRepository.findByTripId(tripId).isPresent()) {
            throw new DuplicateResourceException("A review has already been submitted for trip " + tripId);
        }

        // 5. Persist the review
        Review review = Review.builder()
                .trip(trip)
                .rider(trip.getRider())
                .driver(driver)
                .rating(request.rating())
                .comment(request.comment())
                .build();
        review = reviewRepository.save(review);

        // 6. Recompute driver's aggregate rating as a simple average over all reviews
        List<Review> allDriverReviews = reviewRepository.findByDriverId(driver.getId());
        double average = allDriverReviews.stream()
                .mapToInt(Review::getRating)
                .average()
                .orElse(request.rating()); // fallback: only one review, use its value
        driver.setRating(BigDecimal.valueOf(average).setScale(2, RoundingMode.HALF_UP));
        driverProfileRepository.save(driver);

        // 7. Map to response
        return toResponse(review);
    }

    private ReviewResponse toResponse(Review review) {
        return ReviewResponse.builder()
                .id(review.getId())
                .tripId(review.getTrip().getId())
                .driverId(review.getDriver().getId())
                .rating(review.getRating())
                .comment(review.getComment())
                .createdAt(review.getCreatedAt())
                .build();
    }
}

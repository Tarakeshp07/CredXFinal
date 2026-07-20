package com.credx.dispatchhub.repository;

import com.credx.dispatchhub.entity.Trip;
import com.credx.dispatchhub.enums.TripStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface TripRepository extends JpaRepository<Trip, Long> {

    /**
     * Loads a trip with a pessimistic write lock (SELECT ... FOR UPDATE) on the
     * trip row. Used by the accept-trip flow so two concurrent accepts of the
     * SAME trip are serialized: the second transaction blocks until the first
     * commits, then re-reads the now non-REQUESTED status and is rejected.
     *
     * <p>Deliberately carries NO {@code @EntityGraph}. A fetch graph over the
     * nullable {@code driver} association emits a LEFT OUTER JOIN, and Postgres
     * rejects {@code FOR UPDATE} applied to the nullable side of an outer join.
     * It would also take needless row locks on driver_profiles/users. Callers
     * are {@code @Transactional}, so the persistence context resolves the lazy
     * associations that TripService#toResponse touches.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from Trip t where t.id = :id")
    Optional<Trip> findByIdForUpdate(@Param("id") Long id);

    // NOTE: this does not eagerly join rider/driver, so anything that iterates
    // the page and touches trip.getRider()/trip.getDriver() will trigger a
    // separate SELECT per row (see TripService#toResponseList).
    Page<Trip> findAll(Pageable pageable);

    @EntityGraph(attributePaths = {"rider", "driver", "driver.user"})
    Page<Trip> findByStatus(TripStatus status, Pageable pageable);

    @EntityGraph(attributePaths = {"rider", "driver", "driver.user"})
    Page<Trip> findByRiderId(Long riderId, Pageable pageable);

    @EntityGraph(attributePaths = {"rider", "driver", "driver.user"})
    Page<Trip> findByRiderIdAndStatus(Long riderId, TripStatus status, Pageable pageable);

    @EntityGraph(attributePaths = {"rider", "driver", "driver.user"})
    Page<Trip> findByDriverId(Long driverId, Pageable pageable);

    List<Trip> findByRiderIdOrderByRequestedAtDesc(Long riderId);

    @Query("select t from Trip t left join fetch t.rider left join fetch t.driver d left join fetch d.user where t.id = :id")
    Optional<Trip> findByIdWithRiderAndDriver(@Param("id") Long id);

    /** Demand signal for SurgePricingService: how many trips are waiting on a driver. */
    long countByStatus(TripStatus status);

    long countByStatusAndRequestedAtBetween(TripStatus status, Instant from, Instant to);

    long countByRequestedAtBetween(Instant from, Instant to);

    List<Trip> findByStatusIn(List<TripStatus> statuses);

    /**
     * Interface projection for the earnings aggregate. Avoids unwrapping an
     * Object[] at the call site, which is easy to get wrong when the select
     * list changes.
     */
    interface EarningsAggregate {
        BigDecimal getTotalGross();

        long getTripCount();
    }

    /**
     * Sums completed fares for a driver over a period.
     *
     * <p>Aggregated in the database, deliberately unlike the analytics endpoint
     * which pulls rows and sums in memory: earnings is unbounded in time, so
     * loading every completed trip to add them up would not hold up.
     *
     * <p>coalesce keeps the sum at 0 rather than null for a driver with no
     * completed trips - a new driver's earnings page shows zeros, not an error.
     */
    @Query("select coalesce(sum(t.finalFare), 0) as totalGross, count(t) as tripCount "
            + "from Trip t "
            + "where t.driver.id = :driverId "
            + "and t.status = com.credx.dispatchhub.enums.TripStatus.COMPLETED "
            + "and t.completedAt between :from and :to")
    EarningsAggregate sumEarnings(@Param("driverId") Long driverId,
                                  @Param("from") Instant from,
                                  @Param("to") Instant to);

    /** Line items backing the same aggregate. */
    @EntityGraph(attributePaths = {"rider", "driver", "driver.user"})
    Page<Trip> findByDriverIdAndStatusAndCompletedAtBetween(Long driverId,
                                                            TripStatus status,
                                                            Instant from,
                                                            Instant to,
                                                            Pageable pageable);

    // Used by the admin analytics endpoint. Intentionally simple - pulls every
    // trip row for the period into memory so the service layer can aggregate
    // "trips per driver". Fine for the seed dataset, not fine at scale.
    @Query("select t from Trip t where t.requestedAt between :from and :to")
    List<Trip> findAllForAnalytics(@Param("from") Instant from, @Param("to") Instant to);
}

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

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface TripRepository extends JpaRepository<Trip, Long> {

    // @EntityGraph causes a LEFT JOIN FETCH for rider, driver, and driver.user
    // in the same SQL statement as the page query, eliminating the N+1 selects
    // that previously fired in TripService#toResponse() when iterating the page.
    // The count query that Spring Data issues for pagination is kept separate
    // (Spring Data's default behaviour) so totalElements / totalPages stay correct.
    @EntityGraph(attributePaths = {"rider", "driver", "driver.user"})
    /**
     * Loads a trip with a pessimistic write lock (SELECT ... FOR UPDATE) on the
     * trip row. Used by the accept-trip flow so two concurrent accepts of the
     * SAME trip are serialized: the second transaction blocks until the first
     * commits, then re-reads the now non-REQUESTED status and is rejected.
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

    long countByStatusAndRequestedAtBetween(TripStatus status, Instant from, Instant to);

    long countByRequestedAtBetween(Instant from, Instant to);

    List<Trip> findByStatusIn(List<TripStatus> statuses);

    // Used by the admin analytics endpoint. Intentionally simple - pulls every
    // trip row for the period into memory so the service layer can aggregate
    // "trips per driver". Fine for the seed dataset, not fine at scale.
    @Query("select t from Trip t where t.requestedAt between :from and :to")
    List<Trip> findAllForAnalytics(@Param("from") Instant from, @Param("to") Instant to);
}

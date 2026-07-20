package com.credx.dispatchhub.repository;

import com.credx.dispatchhub.entity.DriverProfile;
import com.credx.dispatchhub.enums.DriverStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface DriverProfileRepository extends JpaRepository<DriverProfile, Long> {

    Optional<DriverProfile> findByUserId(Long userId);

    /**
     * Same lookup as {@link #findByUserId(Long)} but acquires a pessimistic
     * write lock (SELECT ... FOR UPDATE) on the driver row. Used by the
     * accept-trip flow so two concurrent accepts that would assign the same
     * driver are serialized: the second transaction blocks until the first
     * commits, then re-reads the now ON_TRIP status and is correctly rejected.
     *
     * <p>No {@code @EntityGraph} here, mirroring
     * {@link TripRepository#findByIdForUpdate(Long)}: joining under FOR UPDATE
     * widens the lock beyond the row we mean to serialize on.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select d from DriverProfile d where d.user.id = :userId")
    Optional<DriverProfile> findByUserIdForUpdate(@Param("userId") Long userId);

    /** Supply signal for SurgePricingService. Unambiguous despite findByStatus being overloaded. */
    long countByStatus(DriverStatus status);

    Page<DriverProfile> findByStatus(DriverStatus status, Pageable pageable);

    // Non-paginated overload used internally (e.g. dispatch logic) — no
    // @EntityGraph here; callers that need user data should use the Pageable
    // variant or findByIdWithUser.
    List<DriverProfile> findByStatus(DriverStatus status);

    // @EntityGraph on findAll(Pageable) covers the listDrivers(null, pageable)
    // branch in DriverService where no status filter is applied.
    @EntityGraph(attributePaths = {"user"})
    Page<DriverProfile> findAll(Pageable pageable);

    @Query("select d from DriverProfile d join fetch d.user where d.id = :id")
    Optional<DriverProfile> findByIdWithUser(@Param("id") Long id);

    @Query("select d from DriverProfile d join fetch d.user "
            + "where d.status = com.credx.dispatchhub.enums.DriverStatus.AVAILABLE")
    List<DriverProfile> findAllAvailableForNearbySearch();

    /**
     * Bounding-box pre-filter for nearby-driver search. Cheap coarse pass on
     * indexed lat/lng columns; the caller still applies an exact haversine
     * check (see GeoUtils#distanceKm) to trim the box corners.
     *
     * <p>{@code join fetch d.user} keeps the response mapping from firing one
     * extra SELECT per candidate (the N+1 pattern of BUG-02).
     */
    @Query("select d from DriverProfile d join fetch d.user "
            + "where d.status = com.credx.dispatchhub.enums.DriverStatus.AVAILABLE "
            + "and d.currentLat is not null and d.currentLng is not null "
            + "and d.currentLat between :minLat and :maxLat "
            + "and d.currentLng between :minLng and :maxLng")
    List<DriverProfile> findAvailableWithinBoundingBox(@Param("minLat") double minLat,
                                                       @Param("maxLat") double maxLat,
                                                       @Param("minLng") double minLng,
                                                       @Param("maxLng") double maxLng);
}

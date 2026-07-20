package com.credx.dispatchhub.repository;

import com.credx.dispatchhub.entity.RefreshToken;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;

public interface RefreshTokenRepository extends JpaRepository<RefreshToken, Long> {

    /**
     * Locks the row for the duration of a rotation. Without the lock, two
     * concurrent refreshes presenting the same token both pass the
     * not-yet-revoked check, both issue new tokens, and one of them is
     * immediately orphaned - which then looks to the user like a random logout.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from RefreshToken r where r.tokenHash = :hash")
    Optional<RefreshToken> findByTokenHashForUpdate(@Param("hash") String hash);

    Optional<RefreshToken> findByTokenHash(String tokenHash);

    /** Reuse detected: kill every token descended from the same original login. */
    @Modifying
    @Query("update RefreshToken r set r.revoked = true where r.familyId = :familyId")
    int revokeFamily(@Param("familyId") String familyId);

    /** Backs a "sign out everywhere" action. */
    @Modifying
    @Query("update RefreshToken r set r.revoked = true where r.user.id = :userId")
    int revokeAllForUser(@Param("userId") Long userId);

    @Modifying
    @Query("delete from RefreshToken r where r.expiresAt < :cutoff")
    int deleteExpired(@Param("cutoff") Instant cutoff);
}

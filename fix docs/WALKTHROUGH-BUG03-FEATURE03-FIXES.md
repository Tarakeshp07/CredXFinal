# Walkthrough — BUG-03 & FEATURE-03 fixes

This document records the code changes made for:

- **BUG-03** — Accept-trip race condition (driver double-booking)
- **FEATURE-03** — Admin "force-cancel a stuck trip" recovery endpoint

No schema changes. No changes to any request/response JSON shapes. Six edits
across four production files, plus a new test suite.

---

## BUG-03 — Accept-trip race condition (double-booking)

### Root problem

`TripService.acceptTrip` performed a **check-then-act**: it read the driver's
`AVAILABLE` status and then wrote `ON_TRIP`, with nothing preventing two
concurrent transactions from both reading `AVAILABLE` before either write
committed. Two outcomes were possible:

- one driver assigned to **two different trips** (the documented "two riders,
  one driver" bug), and
- the **same trip accepted twice** by two drivers.

### Fix — pessimistic write locks that serialize the critical section

Two new locking finders issue `SELECT … FOR UPDATE`, so the row is locked for
the remainder of the transaction. `acceptTrip` now loads both the trip and the
driver through them.

**1. `repository/TripRepository.java`** — new locked finder:

```java
@Lock(LockModeType.PESSIMISTIC_WRITE)
@Query("select t from Trip t where t.id = :id")
Optional<Trip> findByIdForUpdate(@Param("id") Long id);
```

**2. `repository/DriverProfileRepository.java`** — new locked finder:

```java
@Lock(LockModeType.PESSIMISTIC_WRITE)
@Query("select d from DriverProfile d where d.user.id = :userId")
Optional<DriverProfile> findByUserIdForUpdate(@Param("userId") Long userId);
```

**3. `service/TripService.java` → `acceptTrip`** — swapped the two unlocked
reads for the locked ones (`findById` → `findByIdForUpdate`, `findByUserId` →
`findByUserIdForUpdate`). The status-check logic is unchanged; it is now
protected by the row locks.

### Why this works

- **Two accepts of the same trip** → the trip-row lock serializes them; the
  second transaction blocks, then re-reads a non-`REQUESTED` status →
  `InvalidTripStateException` → **HTTP 409**.
- **Two accepts assigning the same driver** → the driver-row lock serializes
  them; the second re-reads `ON_TRIP` → `DriverUnavailableException` →
  **HTTP 409**.
- The happy path is unchanged: a single accept returns **200** and flips the
  driver to `ON_TRIP`.

### Why pessimistic over the entity's existing `@Version`

Optimistic locking would make the losing writer throw and force the client to
retry, and a plain `setStatus` doesn't reliably force a version bump on the
availability guard. Pessimistic locks **block-then-reject** deterministically
and also cover the trip-side race, with no entity/schema change. The `409`
mapping for these exceptions already exists in `GlobalExceptionHandler`.

---

## FEATURE-03 — Admin force-cancel stuck trip

### Before

`AdminController.forceCancelTrip` threw `UnsupportedOperationException`, which
`GlobalExceptionHandler` maps to **HTTP 501**.

### Fix

**4. `service/TripService.java` → new `forceCancelTrip(tripId, adminUserId)`**
(`@Transactional`, placed next to `cancelTrip`). Unlike the normal cancel, it is
an admin override:

- **404** (`ResourceNotFoundException`) if the trip doesn't exist;
- **409** (`InvalidTripStateException`) if already `COMPLETED` / `CANCELLED`
  (nothing to recover);
- otherwise force-transitions to `CANCELLED`, sets `cancelledAt` and a
  `"Force-cancelled by admin (user id: …)"` reason, and appends a `CANCELLED`
  **status-history** row for the audit trail;
- releases the assigned driver `ON_TRIP → AVAILABLE` (reusing the existing
  pattern from `cancelTrip`).

**5 & 6. `controller/AdminController.java`** — injected `TripService` and
`CurrentUser` (via the existing `@RequiredArgsConstructor`), added imports, and
replaced the stub body:

```java
@PostMapping("/trips/{id}/force-cancel")
public ResponseEntity<TripResponse> forceCancelTrip(@PathVariable Long id) {
    return ResponseEntity.ok(tripService.forceCancelTrip(id, currentUser.id()));
}
```

Return type changed `Void` → `TripResponse` so the admin receives the updated
trip. The controller is already class-level `@PreAuthorize("hasRole('ADMIN')")`,
so authorization is unchanged.

---

## Files touched

| File | Change |
|------|--------|
| `backend/.../repository/TripRepository.java` | + `findByIdForUpdate` (pessimistic lock) |
| `backend/.../repository/DriverProfileRepository.java` | + `findByUserIdForUpdate` (pessimistic lock) |
| `backend/.../service/TripService.java` | `acceptTrip` uses locked finders; + `forceCancelTrip` |
| `backend/.../controller/AdminController.java` | Implemented `force-cancel`; injected `TripService` / `CurrentUser` |
| `backend/src/test/java/com/credx/dispatchhub/service/TripServiceTest.java` | **New** — unit tests for both fixes |

---

## Verification status

> ⚠️ These changes were **not compiled or run**: the environment they were
> written in has no `java`, `JAVA_HOME`, `mvn`, or Maven wrapper. They were
> verified by inspection (imports, types, Spring Data/MVC wiring). Please build
> and run the tests on a machine with the JDK 21 + Maven toolchain.

### Automated tests (added)

`backend/src/test/java/com/credx/dispatchhub/service/TripServiceTest.java`
(plain Mockito unit tests — fast, no Spring context / DB):

- **acceptTrip (BUG-03)**
  - uses the pessimistic-lock finders and **never** the unlocked ones
  - happy path assigns the driver and moves the trip to `ACCEPTED`
  - rejects when the trip is no longer `REQUESTED` (→ `InvalidTripStateException`)
  - rejects when the driver is already `ON_TRIP` (→ `DriverUnavailableException`)
  - 404 when the trip does not exist
- **forceCancelTrip (FEATURE-03)**
  - cancels an `IN_PROGRESS` trip and releases the driver to `AVAILABLE`
  - cancels a `REQUESTED` trip with no driver (no driver save)
  - rejects an already `COMPLETED` trip (→ 409)
  - rejects an already `CANCELLED` trip (→ 409)
  - 404 when the trip does not exist

Run them with:

```bash
cd backend
mvn -o test                                   # whole suite
mvn -o test -Dtest=TripServiceTest            # just these
```

### Manual / integration checks

- **BUG-03:** fire two parallel `POST /api/trips/{a}/accept` + `/{b}/accept` for
  the same driver → exactly one `200`, one `409`; and two parallel accepts of
  the same trip → one `200`, one `409`.
- **FEATURE-03:** put a trip `IN_PROGRESS`, then as an admin
  `POST /api/admin/trips/{id}/force-cancel` → `200`, trip `CANCELLED`, driver
  back to `AVAILABLE`, history row present; repeat → `409`; as a non-admin →
  `403`.

### True concurrency test (optional, requires a running DB)

The Mockito tests verify the *contract* (locked finders are used, guards
reject). The actual multi-threaded locking can only be proven against a real
transactional datastore. Outline for a `@SpringBootTest` integration test:

1. Seed one `AVAILABLE` driver and two `REQUESTED` trips (H2 or Postgres).
2. Submit two `acceptTrip` calls on two threads (e.g. `ExecutorService` +
   `CountDownLatch`), each in its own transaction.
3. Assert exactly one succeeds and one throws `DriverUnavailableException`, and
   that the driver ends up assigned to a single trip.

Note: confirm the H2 test profile honours `SELECT … FOR UPDATE` locking, or run
the concurrency test against Postgres.

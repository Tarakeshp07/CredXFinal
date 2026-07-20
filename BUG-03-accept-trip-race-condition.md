# BUG-03 — Two riders can be matched to the same driver (accept-trip race)

- **Severity:** High (data integrity; a driver assigned to two trips at once)
- **Layer:** Backend
- **Type:** Concurrency / race condition (check-then-act)
- **Primary file:** `backend/src/main/java/com/credx/dispatchhub/service/TripService.java` (`acceptTrip`)
- **Related:** `backend/src/main/java/com/credx/dispatchhub/entity/DriverProfile.java` (`@Version version` field, already present but unused for this guard)

---

## Symptom

Under concurrent load, two different `REQUESTED` trips accepted at nearly the
same moment by (or for) the same available driver can **both** succeed, leaving
one `DriverProfile` assigned to two `ACCEPTED` trips simultaneously. The schema
already has the machinery to prevent this, but the flow doesn't use it.

## Root cause

`TripService.acceptTrip` performs a **check-then-act** on driver availability
with no locking between the read and the write:

```java
if (driver.getStatus() != DriverStatus.AVAILABLE) {          // READ
    throw new DriverUnavailableException("Driver is not currently available");
}
driver.setStatus(DriverStatus.ON_TRIP);                       // ACT
driverProfileRepository.save(driver);
```

Two concurrent transactions can both read `AVAILABLE` before either writes
`ON_TRIP`, so both pass the guard and both proceed. The same window applies to
the trip's own `status` check (`trip.getStatus() != REQUESTED`): two accepts of
the *same* trip can interleave.

`DriverProfile` already declares a JPA `@Version` optimistic-lock column
(`entity/DriverProfile.java` lines 62–67), and the ER-diagram notes it was
"intended for optimistic locking on the driver-matching path" — but
`acceptTrip` never forces the version check to fire in a way that rejects the
losing writer.

## Defining terms

- **Check-then-act race** — a decision is made on a value that another thread
  can change before the follow-up write commits.
- **Optimistic locking (`@Version`)** — each update carries the row's version;
  the DB update is guarded by `WHERE version = :expected`, and a stale version
  causes `OptimisticLockException` / `ObjectOptimisticLockingFailureException`.
- **Pessimistic locking (`SELECT ... FOR UPDATE`)** — the row is locked at read
  time so a second transaction blocks until the first commits. In Spring Data:
  `@Lock(LockModeType.PESSIMISTIC_WRITE)`.
- **`OptimisticLockException` → HTTP 409** — `docs/API-DOCUMENTATION.md` already
  maps concurrent-modification conflicts to `409 Conflict`.

## Approach to fix (implementable directly)

Make the losing concurrent accept fail deterministically instead of silently
double-assigning. Pick **one** strategy:

**Option A — lean on the existing `@Version` (optimistic):**
- Ensure the `driver` row's version participates in the transaction so that two
  concurrent `AVAILABLE → ON_TRIP` transitions can't both commit. Because a mere
  `setStatus` may or may not bump the version reliably under the current flow,
  make the intent explicit — e.g. re-read the driver with
  `LockModeType.OPTIMISTIC_FORCE_INCREMENT`, or add a version-aware update — so
  the second committer hits a version conflict.
- Catch `ObjectOptimisticLockingFailureException` in this flow (or let the
  existing `GlobalExceptionHandler` map it) and surface it as
  `409 Conflict` / `DriverUnavailableException`.

**Option B — pessimistic lock (simplest to reason about):**
- Add a locked finder on `DriverProfileRepository`, e.g.
  `@Lock(LockModeType.PESSIMISTIC_WRITE)` on a `findByUserId`-style method, and
  use it inside `acceptTrip` so the driver row is locked for the duration of the
  check-then-act. The second concurrent transaction blocks, then re-reads
  `ON_TRIP` and correctly throws `DriverUnavailableException`.

Also guard the **trip** side: the `REQUESTED → ACCEPTED` transition should only
succeed once. A conditional update (or a version check on `Trip`) ensures a
second accept of the same trip returns `409` rather than overwriting.

Keep the thrown exception types consistent with today
(`DriverUnavailableException` / `InvalidTripStateException`) so the error
contract and status codes don't change for the happy path.

## Verification

- Concurrency test: fire two `POST /api/trips/{a}/accept` and
  `POST /api/trips/{b}/accept` for the same driver in parallel (two threads /
  two tokens). Exactly **one** should return `200`; the other must return
  `409` and leave the driver on a single trip.
- Fire two concurrent accepts of the **same** trip id: one `200`, one `409`.
- Confirm the normal single-accept path still returns `200` and sets the driver
  `ON_TRIP`.

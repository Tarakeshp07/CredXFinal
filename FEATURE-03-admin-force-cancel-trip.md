# FEATURE-03 — Admin "force-cancel / reassign a stuck trip" recovery endpoint (Backend)

- **Type:** Missing feature (endpoint throws `UnsupportedOperationException` → `501`)
- **Layer:** Backend
- **Endpoint:** `POST /api/admin/trips/{id}/force-cancel`
- **Primary files:**
  - `backend/src/main/java/com/credx/dispatchhub/controller/AdminController.java` (`forceCancelTrip` — throws, TODO at ~line 43)
  - `backend/src/main/java/com/credx/dispatchhub/service/TripService.java` (suggested home for `forceCancelTrip` / `reassignTrip`)
  - `backend/src/main/java/com/credx/dispatchhub/enums/TripStatus.java`, `entity/Trip.java`, `entity/TripStatusHistory.java`

---

## Current state

- `AdminController.forceCancelTrip(id)` throws
  `UnsupportedOperationException("Force-cancel for stuck trips is not implemented yet")`.
- The whole controller is `@PreAuthorize("hasRole('ADMIN')")`, so the endpoint
  is already admin-only.
- The TODO recommends putting the logic in `TripService`
  (`forceCancelTrip(tripId, adminId)` / optionally `reassignTrip(tripId, newDriverId)`)
  rather than duplicating trip state logic in the controller.

## Goal

Give admins a recovery lever for trips **stuck** in `ACCEPTED` / `ARRIVED` /
`IN_PROGRESS` (e.g. a driver's app crashed): force the trip to `CANCELLED`
regardless of the normal state-machine rules, and free the assigned driver.

## Defining terms

- **Stuck trip** — a non-terminal, actively-assigned trip that can no longer
  progress through the normal driver-driven transitions.
- **Force-transition** — an admin override of the state machine (unlike the
  normal `cancelTrip`, which still respects preconditions).
- **Driver release** — when the trip is force-cancelled, its `DriverProfile`
  must be flipped `ON_TRIP → AVAILABLE` so the driver isn't stranded.
- **Audit trail (`TripStatusHistory`)** — append a `CANCELLED` history row noting
  it was an admin force-cancel, for traceability.

## Approach (implementable directly)

1. **Service — add `forceCancelTrip(tripId, adminId)` (`@Transactional`) in `TripService`:**
   - Load the trip → `404` if absent.
   - If already `COMPLETED` / `CANCELLED`, reject with `InvalidTripStateException`
     (`409`) — nothing to recover.
   - Set `status = CANCELLED`, `cancelledAt = now`, and a
     `cancellationReason` such as `"Force-cancelled by admin"` (or accept an
     optional reason body, mirroring `CancelTripRequest`).
   - Append a `TripStatusHistory` `CANCELLED` row with a note identifying the
     admin action.
   - If `trip.getDriver()` is `ON_TRIP`, set it `AVAILABLE` and save the driver
     (reuse the pattern already in `TripService.cancelTrip`).
   - Return the updated `TripResponse`.
2. **Controller — implement `forceCancelTrip`:**
   - Change return type to `ResponseEntity<TripResponse>` and return
     `ResponseEntity.ok(tripService.forceCancelTrip(id, currentUser.id()))`
     (inject `CurrentUser` into `AdminController`, as other controllers do).
   - Remove the `throw`.
3. **Optional — reassignment (`reassignTrip(tripId, newDriverId)`):** if you also
   want the "reassign to a different available driver" path, add a second
   service method that validates the new driver is `AVAILABLE`, releases the old
   driver, assigns the new one, and records history — but the core deliverable
   is force-cancel.

Keep exception types consistent with the rest of `TripService` so error codes
match `docs/API-DOCUMENTATION.md`.

## Verification

- Put a trip in `IN_PROGRESS`, then as an admin
  `POST /api/admin/trips/{id}/force-cancel` → `200`, trip `CANCELLED`, its
  driver returns to `AVAILABLE`, and a `CANCELLED` history row is present.
- Force-cancelling an already `COMPLETED`/`CANCELLED` trip → `409`.
- A non-admin calling the endpoint → `403` (already enforced).
- No more `501`.

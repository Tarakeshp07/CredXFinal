# FEATURE-02 — Driver rating/review submission after trip completion (Backend)

- **Type:** Missing feature (stub throws `UnsupportedOperationException` → `501`)
- **Layer:** Backend
- **Endpoint:** `POST /api/trips/{id}/review`
- **Primary files:**
  - `backend/src/main/java/com/credx/dispatchhub/service/ReviewService.java` (`submitReview` — stub)
  - `backend/src/main/java/com/credx/dispatchhub/controller/TripController.java` (`submitReview` — already wired to the service, line ~114)
  - `backend/src/main/java/com/credx/dispatchhub/entity/Review.java` (entity exists)
  - `backend/src/main/java/com/credx/dispatchhub/repository/ReviewRepository.java` (`findByTripId`, `findByDriverId`)
  - DTOs: `dto/request/ReviewRequest.java` (`rating` 1–5, `comment` ≤1000), `dto/response/ReviewResponse.java`

---

## Current state

- `ReviewService.submitReview(tripId, riderId, request)` throws
  `UnsupportedOperationException("Driver rating submission is not implemented yet")`.
- The controller endpoint is **already wired** (`@PreAuthorize("hasRole('RIDER')")`,
  returns `201` with `ReviewResponse`) — only the service body is missing.
- The `Review` entity, `reviews` table, and the `uk_reviews_trip` unique
  constraint (one review per trip) all exist.
- The class-level TODO in `ReviewService` enumerates the required steps.

## Goal

Let a rider submit a 1–5 rating + optional comment for a **completed** trip's
driver, persist it once per trip, refresh the driver's aggregate rating, and
return a `ReviewResponse`.

## Defining terms

- **`Review` uniqueness (`uk_reviews_trip`)** — at most one review per trip;
  a duplicate must surface as a friendly `409`, not a raw DB constraint error.
- **Ownership + state precondition** — the review is only valid if the trip
  belongs to the requesting rider **and** its status is `COMPLETED`.
- **Aggregate rating** — `DriverProfile.rating`; recompute as a running average
  over the driver's reviews when a new one lands.
- **`DuplicateResourceException` / `ResourceNotFoundException` /
  `InvalidTripStateException`** — existing exception types mapped by
  `GlobalExceptionHandler` to `409` / `404` / `409`.

## Approach (implementable directly)

Implement `ReviewService.submitReview` (make it `@Transactional`):

1. **Load & validate the trip:**
   - Fetch the trip by `tripId` → `404` (`ResourceNotFoundException`) if absent.
   - Verify `trip.getRider().getId().equals(riderId)` → otherwise `403`/`404`
     (don't leak other riders' trips).
   - Verify `trip.getStatus() == COMPLETED` → else `InvalidTripStateException`
     (`409`): can't review a non-completed trip.
   - Verify the trip has an assigned `driver` (should be non-null once completed).
2. **Enforce one-per-trip:** `reviewRepository.findByTripId(tripId)` — if present,
   throw `DuplicateResourceException` → `409` (friendly, not a constraint 500).
3. **Persist the review:** build a `Review` with `trip`, `rider` (the `User`),
   `driver` (the trip's `DriverProfile`), `rating`, `comment`; save it.
4. **Recompute driver aggregate rating:** average the driver's ratings
   (e.g. via `reviewRepository.findByDriverId(driverId)` including the new row,
   or an incremental running average) and update `DriverProfile.rating`; save.
   - Decide scale/rounding to match how `rating` is stored (`BigDecimal`).
5. **Map to `ReviewResponse`** (`id`, `tripId`, `driverId`, `rating`, `comment`,
   `createdAt`) and return it.

The controller already returns `201 Created` — no controller change needed
beyond removing reliance on the stub.

## Verification

- As the rider who owns a `COMPLETED` trip:
  `POST /api/trips/{id}/review {"rating":5,"comment":"Great ride"}` → `201`
  with a populated `ReviewResponse`; the driver's `rating` updates.
- Submitting a second review for the same trip → `409` (friendly message).
- Reviewing a non-`COMPLETED` trip → `409`.
- Reviewing another rider's trip → `403`/`404` (not allowed).
- `rating` outside 1–5 → `400` (already enforced by `ReviewRequest` validation).

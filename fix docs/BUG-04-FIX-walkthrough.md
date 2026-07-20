# BUG-04 Fix — Trip access control (IDOR)

Fix for [BUG-04-trip-access-control.md](BUG-04-trip-access-control.md): any authenticated
rider could read (`GET /api/trips/{id}`) or cancel (`POST /api/trips/{id}/cancel`) another
rider's trip, because the service layer never verified the caller was a party to the trip.

**IDOR (Insecure Direct Object Reference)** — a user reaches another user's object just by
supplying its id, because the server never checks ownership.

---

## The bug, in code

`getTripById` restricted by **nothing** — load id, return it:

```java
// BEFORE
public TripResponse getTripById(Long tripId) {
    Trip trip = tripRepository.findByIdWithRiderAndDriver(tripId)
            .orElseThrow(() -> new ResourceNotFoundException("Trip not found with id: " + tripId));
    return toResponse(trip);   // no ownership check
}
```

`cancelTrip` was handed `requesterUserId` but only checked trip **state**, never who the
caller was — the id parameter was effectively dead for authz:

```java
// BEFORE
public TripResponse cancelTrip(Long tripId, Long requesterUserId, CancelTripRequest request) {
    Trip trip = tripRepository.findById(tripId)
            .orElseThrow(() -> new ResourceNotFoundException("Trip not found with id: " + tripId));

    // only a STATE check - requesterUserId never compared to the trip
    if (trip.getStatus() == TripStatus.COMPLETED || trip.getStatus() == TripStatus.CANCELLED) {
        throw new InvalidTripStateException("Trip is already " + trip.getStatus());
    }
    // ... proceeds to cancel
}
```

Controller's `getTrip` had **no** role gate and passed no caller context:

```java
// BEFORE
@GetMapping("/{id}")
public ResponseEntity<TripResponse> getTrip(@PathVariable Long id) {
    return ResponseEntity.ok(tripService.getTripById(id));
}
```

---

## What changed

### 1. `TripService.java` — new ownership check

New central guard. `ADMIN` passes on any trip; otherwise caller must be the trip's rider or
its assigned driver's user, else `AccessDeniedException`:

```java
/**
 * Verifies the caller is a legitimate party to the trip: an ADMIN (allowed
 * on any trip), the trip's rider, or the trip's assigned driver. Throws
 * AccessDeniedException (403) otherwise. Central to preventing IDOR - a
 * user reaching another user's trip just by supplying its id.
 */
private void assertTripParty(Trip trip, Long requesterUserId, String role) {
    if ("ADMIN".equals(role)) {
        return;
    }
    boolean isRider = trip.getRider() != null
            && trip.getRider().getId().equals(requesterUserId);
    boolean isAssignedDriver = trip.getDriver() != null
            && trip.getDriver().getUser().getId().equals(requesterUserId);
    if (!isRider && !isAssignedDriver) {
        throw new AccessDeniedException("You are not a party to this trip");
    }
}
```

Read path now takes caller id + role and checks after load:

```java
// AFTER
public TripResponse getTripById(Long tripId, Long requesterUserId, String role) {
    Trip trip = tripRepository.findByIdWithRiderAndDriver(tripId)
            .orElseThrow(() -> new ResourceNotFoundException("Trip not found with id: " + tripId));
    assertTripParty(trip, requesterUserId, role);   // <-- ownership enforced
    return toResponse(trip);
}
```

Cancel path gains `role` and checks **before** the state transition:

```java
// AFTER
public TripResponse cancelTrip(Long tripId, Long requesterUserId, String role, CancelTripRequest request) {
    Trip trip = tripRepository.findById(tripId)
            .orElseThrow(() -> new ResourceNotFoundException("Trip not found with id: " + tripId));

    assertTripParty(trip, requesterUserId, role);   // <-- 403 before any mutation

    if (trip.getStatus() == TripStatus.COMPLETED || trip.getStatus() == TripStatus.CANCELLED) {
        throw new InvalidTripStateException("Trip is already " + trip.getStatus());
    }
    // ... proceeds to cancel
}
```

Added import:

```java
import org.springframework.security.access.AccessDeniedException;
```

### 2. `CurrentUser.java` — expose caller role

```java
public String role() {
    return get().getRole();   // "ADMIN" / "RIDER" / "DRIVER"
}
```

### 3. `TripController.java` — pass context, add role gate

`getTrip` now threads id + role and is role-gated (was ungated):

```java
// AFTER
@GetMapping("/{id}")
@PreAuthorize("hasAnyRole('RIDER', 'DRIVER', 'ADMIN')")
public ResponseEntity<TripResponse> getTrip(@PathVariable Long id) {
    return ResponseEntity.ok(tripService.getTripById(id, currentUser.id(), currentUser.role()));
}
```

`cancelTrip` now passes the role through:

```java
// AFTER
return ResponseEntity.ok(tripService.cancelTrip(id, currentUser.id(), currentUser.role(), request));
```

### 4. `SecurityConfig.java` — comment now truthful

`/api/trips/**` stays `.authenticated()`, acceptable **only** because ownership is now
enforced in the service:

```java
// per-endpoint role gates (@PreAuthorize) plus fine-grained ownership checks
// (rider owns this trip / driver assigned to this trip / ADMIN) are enforced
// in TripController/TripService - see TripService.assertTripParty.
.requestMatchers("/api/trips/**").authenticated()
```

---

## Why this way

- **Fixes the IDOR.** Every read/cancel now verifies the caller is a party; the previously
  ignored `requesterUserId` is finally compared to the trip.
- **Service layer, not the URL filter.** Ownership depends on trip data (`rider`, assigned
  `driver`) the filter can't see. One `assertTripParty` used by both paths — no duplication.
- **Reused `AccessDeniedException`.** `GlobalExceptionHandler` already maps it to the
  documented **403** — no new exception type, correct response shape:

  ```java
  @ExceptionHandler(AccessDeniedException.class)
  public ResponseEntity<ErrorResponse> handleAccessDenied(...) {
      return build(HttpStatus.FORBIDDEN, "You do not have permission to perform this action", request, null);
  }
  ```

- **Check before mutation in `cancelTrip`.** A non-party gets 403 and the trip status stays
  unchanged.
- **`ADMIN` short-circuit** keeps the admin dashboard trip-detail and admin cancel working;
  rider/driver own-trip flows unchanged.
- **Lazy access is safe:** both methods run inside `@Transactional`, so
  `getDriver().getUser()` loads within the open session.

---

## Verification

| Scenario | Expected |
|----------|----------|
| Rider A `GET` rider B's trip | 403 (was 200) |
| Rider A `POST /cancel` rider B's trip | 403, trip status unchanged |
| Rider views/cancels own trip | 200 |
| Assigned driver views/cancels | 200 |
| `ADMIN` views/cancels any trip | 200 |

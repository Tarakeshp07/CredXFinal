# BUG-04 — A rider can view or cancel a trip that isn't theirs

- **Severity:** High (broken access control / IDOR)
- **Layer:** Backend
- **Type:** Authorization (missing ownership check) + RBAC configuration gap
- **Primary files:**
  - `backend/src/main/java/com/credx/dispatchhub/service/TripService.java` (`getTripById`, `cancelTrip`)
  - `backend/src/main/java/com/credx/dispatchhub/controller/TripController.java` (`getTrip`, `cancelTrip`)
  - `backend/src/main/java/com/credx/dispatchhub/config/SecurityConfig.java` (trip route rules)

---

## Symptom

Any authenticated user can read **any** trip by id, and the cancel path checks
only that the trip exists and is in a cancellable state — not that the caller is
a party to it. So rider A can fetch (`GET /api/trips/{id}`) or cancel
(`POST /api/trips/{id}/cancel`) rider B's trip.

## Root cause

Ownership enforcement was deliberately deferred from the security filter to the
controller/service layer, but the service layer doesn't actually perform it:

- `SecurityConfig` maps `/api/trips/**` to `.authenticated()` only (any logged-in
  user), with a comment saying fine-grained checks are enforced "in
  TripController/TripService instead — where that is (and isn't) done
  consistently."
- `TripController.getTrip` calls `tripService.getTripById(id)` with **no**
  requester context at all; `getTripById` loads the trip and returns it,
  restricting by nothing. (The method's own Javadoc says callers "are expected
  to apply their own authorization" — but `getTrip` doesn't.)
- `TripController.cancelTrip` passes `currentUser.id()` into
  `tripService.cancelTrip(...)`, but `cancelTrip` only checks trip **state**
  (`COMPLETED`/`CANCELLED`), never that `requesterUserId` is the trip's rider
  (or its assigned driver). The parameter is effectively ignored for authz.

## Defining terms

- **IDOR (Insecure Direct Object Reference)** — a user reaches another user's
  object just by supplying its id, because the server never checks ownership.
- **Ownership check** — verifying the authenticated principal is a legitimate
  party to the resource (here: the trip's `rider` user, or the assigned
  `driver`'s user, or an `ADMIN`).
- **`CurrentUser` / `UserPrincipal`** — existing helpers exposing the caller's
  `id` and `role`; use these to compare against the trip.
- **`403 Forbidden`** — `docs/API-DOCUMENTATION.md` already defines 403 as
  "authenticated but not authorized for this role/resource" — the correct
  response when the ownership check fails.

## Approach to fix (implementable directly)

Enforce that the caller is party to the trip, for both read and cancel:

1. **`getTripById` / `getTrip`:** thread the caller's id and role into the read
   path (e.g. add `requesterUserId` + role params, or resolve them from
   `CurrentUser` inside the service). After loading the trip, allow the response
   only if the caller is:
   - the trip's rider (`trip.getRider().getId().equals(requesterUserId)`), **or**
   - the assigned driver's user
     (`trip.getDriver() != null && trip.getDriver().getUser().getId().equals(requesterUserId)`),
     **or**
   - an `ADMIN`.
   Otherwise throw a forbidden-mapped exception (→ `403`).

2. **`cancelTrip`:** apply the same party check on the already-passed
   `requesterUserId` (plus role) before performing the state transition. An
   `ADMIN` may cancel any trip; a `RIDER` may cancel only their own; a `DRIVER`
   only a trip assigned to them.

3. **RBAC hardening (`SecurityConfig`):** the `/api/trips/**` rule staying
   `.authenticated()` is acceptable **only** because ownership is now enforced
   in the service. Confirm the method-level `@PreAuthorize` role gates on each
   endpoint are still correct (e.g. `getTrip` currently has none — decide
   whether it should require an authenticated role and rely on the new ownership
   check). Keep the split intentional and documented.

Use the existing exception types / `GlobalExceptionHandler` so the unauthorized
case returns the documented `403` shape. Do not weaken any endpoint that is
already correctly locked down.

## Verification

- As rider A, request rider B's trip id via `GET /api/trips/{id}` → expect
  `403` (was `200`).
- As rider A, `POST /api/trips/{B-trip}/cancel` → expect `403`, and confirm the
  trip's status is unchanged.
- Regression: rider viewing/cancelling **their own** trip still works (`200`);
  the assigned driver can still view/cancel; `ADMIN` can still view/cancel any
  trip; the admin dashboard trip-detail page is unaffected.

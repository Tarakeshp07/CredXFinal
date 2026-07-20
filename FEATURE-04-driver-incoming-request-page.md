# FEATURE-04 — Driver-facing "incoming trip request" page (Frontend)

- **Type:** Missing feature (placeholder UI shell — no data wired)
- **Layer:** Frontend (Angular)
- **Route:** `/incoming-requests` (`roleGuard(['DRIVER'])`, already registered in `app.routes.ts`)
- **Primary files:**
  - `frontend/src/app/features/drivers/incoming-request/incoming-request.component.ts` (static shell)
  - `frontend/src/app/core/services/trip.service.ts` (accept + list calls)
  - `frontend/src/app/core/services/driver.service.ts` (availability / profile)
  - Reference pattern: `features/trips/trip-detail/trip-detail.component.ts` (polling + signal), `features/trips/trip-list/trip-list.component.ts`

---

## Current state

`IncomingRequestComponent` is a static placeholder: a header plus an empty-state
card ("Live trip requests will appear here once you're online"). It's routed so
the driver nav link resolves, but it fetches nothing. The component's TODO
describes the intended behavior.

## Goal

For an **AVAILABLE** driver, show current `REQUESTED` trips as actionable cards,
refreshed on an interval, each with an **Accept** action
(`POST /api/trips/{id}/accept`). Ignored requests simply drop off on the next
poll.

## Defining terms

- **Polling** — periodic re-fetch (e.g. RxJS `interval` / `timer` +
  `switchMap`), the same interim approach used by `TripDetailComponent` (a
  WebSocket/SSE upgrade is a later TODO, shared with trip detail).
- **Availability gate** — nothing should show unless the driver is
  `AVAILABLE` (`DriverService.updateAvailability` / `getMyDriverProfile`).
- **Angular Signals** — hold the request list / loading / error as signals,
  matching the trip-detail page.
- **`takeUntilDestroyed` / `DestroyRef`** — stop the polling stream on destroy.

## Approach (implementable directly)

1. **Convert the shell into a live component** (keep it standalone):
   - Inject `TripService` (and `DriverService` for availability).
   - Hold `requests = signal<Trip[]>([])`, `loading`, `error`, and the driver's
     availability state as signals.
2. **Source of requests:** if there's no dedicated "open requests" endpoint,
   list `REQUESTED` trips the driver may accept. Options, in order of preference:
   - a nearby/available-requests query if/when one exists
     (see `FEATURE-01`), or
   - reuse an existing trip listing filtered to `status=REQUESTED`.
   Add a typed method to `TripService` if a suitable call isn't already exposed.
3. **Poll:** on init, start an `interval(...)`/`timer(...)` piped through
   `switchMap` to re-fetch, updating the `requests` signal; tear down with
   `takeUntilDestroyed`. Only poll while the driver is `AVAILABLE`; show the
   empty-state card otherwise (preserve the existing empty-state styling).
4. **Accept action:** each card gets an **Accept** button calling
   `tripService.acceptTrip(id)` → on success, navigate to `/trips/{id}` (or
   remove the card and refresh). Handle the `409` case (someone else accepted /
   driver no longer available) with a user-facing message — this ties into
   `BUG-03` (race condition) on the backend.
5. **UX:** loading indicator while fetching (avoid the blank-table issue noted
   elsewhere), and keep styling consistent with the rest of the app
   (Material cards, `dh-page` classes already used in the shell).

## Verification

- Log in as a driver, go `AVAILABLE`; a rider creates a trip → the request
  appears within one poll interval.
- Clicking **Accept** assigns the trip and navigates to its detail page; the
  request disappears from the list.
- If another driver accepts first, the action surfaces a `409` message instead
  of failing silently.
- While `OFFLINE`, the page shows the empty state and does not poll.
- No leaked subscription after navigating away.

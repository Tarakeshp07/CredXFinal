# FEATURE-05 — Rider trip history page (Frontend)

- **Type:** Missing feature (placeholder UI shell — backend already works)
- **Layer:** Frontend (Angular)
- **Route:** `/trip-history` (`roleGuard(['RIDER'])`, already registered in `app.routes.ts`)
- **Primary files:**
  - `frontend/src/app/features/trips/trip-history/trip-history.component.ts` (static shell)
  - `frontend/src/app/core/services/trip.service.ts` (`getMyTrips` — already implemented)
  - Reference pattern: `features/trips/trip-list/trip-list.component.ts` (paginated Material table)
- **Backend:** `GET /api/trips/my` (paginated, supports `status` filter) — already working.

---

## Current state

`TripHistoryComponent` is a placeholder shell (header + "Trip history is coming
soon" card), routed so the "My trip history" nav link doesn't 404. The
component's TODO spells out the plan: call `TripService.getMyTrips(...)` and
render a paginated list with links into `TripDetailComponent`.

**This is the lowest-effort feature** — the service method and backend endpoint
already exist; only the UI needs building.

## Goal

Render the authenticated rider's own trips as a paginated list (with an optional
status filter), each row linking to `/trips/{id}`.

## Defining terms

- **`TripService.getMyTrips(page, size, status)`** — existing typed call backed
  by `GET /api/trips/my`; returns a paginated page (`PageResponse` shape:
  `content`, `page`, `size`, `totalElements`, `totalPages`, `last`).
- **`mat-table` + `mat-paginator`** — the Material pattern already used by
  `TripListComponent` (admin trips list); mirror it for consistency.
- **`TripStatus` filter** — optional server-side filter, same enum values as the
  admin list.
- **Empty state / loading** — show a spinner while loading and an empty-state
  message when the rider has no trips (avoids the blank-table issues flagged
  elsewhere in the app).

## Approach (implementable directly)

1. **Replace the shell** with a real standalone component modeled on
   `TripListComponent`:
   - Inject `TripService`; hold the page result, `loading`, and current
     `page`/`size`/`status` (signals or component fields, matching the
     reference component's style).
   - On init and on paginator/filter changes, call
     `tripService.getMyTrips(page, size, status)` and bind the result.
2. **Table:** columns such as requested date, pickup → dropoff, status
   (reuse `TripStatusChipComponent` from `features/shared/components`), and
   fare. Each row navigates to `/trips/{id}` (router link) into the existing
   `TripDetailComponent`.
3. **Pagination:** wire `mat-paginator` to the response's `totalElements` /
   `page` / `size`, same as the admin list.
4. **Optional status filter:** a `mat-select` of `TripStatus` values that
   re-queries with the `status` param.
5. **States:** loading spinner while the request is in flight; a friendly
   empty-state card when `content` is empty; keep Material styling consistent
   with the rest of the app.

No backend or service changes are required — this is purely wiring the existing
`getMyTrips` call to a table UI.

## Verification

- Log in as a rider with existing trips, open `/trip-history` → the trips render
  in a paginated table, newest first.
- Paginating fetches the next page; the status filter narrows results.
- Clicking a row opens that trip's detail page.
- A rider with no trips sees the empty state, not a blank table.
- Loading shows a spinner rather than an empty flash.

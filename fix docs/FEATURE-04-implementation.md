# FEATURE-04 Implementation — Driver "incoming trip request" page

Implements [FEATURE-04-driver-incoming-request-page.md](FEATURE-04-driver-incoming-request-page.md):
turned the static placeholder at `/incoming-requests` into a live, polling page that shows
open `REQUESTED` trips to an **AVAILABLE** driver and lets them **Accept**.

---

## Problem it solves

The page was a static shell — routed, but wired to nothing:

```typescript
// BEFORE — incoming-request.component.ts (whole component)
@Component({ /* ...inline template with an empty-state card... */ })
export class IncomingRequestComponent {}
```

There was also **no backend endpoint a driver could call** to see open requests:

- `GET /api/trips` → `@PreAuthorize("hasRole('ADMIN')")` (admin only)
- `GET /api/trips/my` → RIDER only
- `GET /api/trips/driver/{id}` → that driver's *assigned* trips, not the open pool

So the feature needed a small backend addition plus the full frontend component.

---

## What was implemented

### 1. Backend — open-request endpoint

The driver needs REQUESTED, unassigned trips. `TripRepository.findByStatus` already existed,
so the service just wraps it:

```java
// TripService.java (new)
/**
 * Lists trips still open for a driver to accept - i.e. in REQUESTED status
 * with no driver assigned yet. Backs the driver-facing "incoming requests"
 * page, which polls this on an interval.
 */
@Transactional(readOnly = true)
public Page<TripResponse> listAvailableRequests(Pageable pageable) {
    return tripRepository.findByStatus(TripStatus.REQUESTED, pageable).map(this::toResponse);
}
```

New controller endpoint, gated to drivers (and admins):

```java
// TripController.java (new)
@GetMapping("/available")
@PreAuthorize("hasAnyRole('DRIVER', 'ADMIN')")
public ResponseEntity<PageResponse<TripResponse>> getAvailableRequests(
        @PageableDefault(size = 20, sort = "requestedAt") Pageable pageable) {
    return ResponseEntity.ok(PageResponse.of(tripService.listAvailableRequests(pageable)));
}
```

> **Route ordering note:** the literal path `/available` is matched by Spring MVC *ahead* of
> the `/{id}` template (`getTrip`), so `GET /api/trips/available` is never mistaken for a trip
> with id `"available"`.

### 2. Frontend service — typed call

```typescript
// trip.service.ts (new)
// Open trip requests a driver may accept (REQUESTED, unassigned).
getAvailableRequests(page: number, size: number): Observable<PageResponse<Trip>> {
  const params = new HttpParams().set('page', page).set('size', size);
  return this.http.get<PageResponse<Trip>>(`${this.baseUrl}/available`, { params });
}
```

### 3. Frontend — live component

State held in **signals** (matching `TripDetailComponent`):

```typescript
readonly loading = signal(true);
readonly available = signal(false);
readonly requests = signal<Trip[]>([]);
readonly error = signal<string | null>(null);
readonly actionError = signal<string | null>(null);
readonly accepting = signal<number | null>(null); // trip id whose Accept is in flight
```

**Poll + availability gate** — one stream. Each tick re-reads the driver profile, then fetches
the request pool only while `AVAILABLE`. Teardown via `takeUntilDestroyed(destroyRef)`:

```typescript
interval(environment.pollingIntervalMs)
  .pipe(
    startWith(0),                                   // fetch immediately, don't wait one interval
    switchMap(() => this.driverService.getMyDriverProfile()),
    switchMap((profile) => {
      const isAvailable = profile.status === 'AVAILABLE';
      this.available.set(isAvailable);
      if (!isAvailable) {
        this.requests.set([]);                      // offline/on-trip: clear + stop request poll
        this.loading.set(false);
        return EMPTY;                               // skip request fetch this tick
      }
      return this.tripService.getAvailableRequests(0, REQUESTS_PAGE_SIZE);
    }),
    takeUntilDestroyed(this.destroyRef)             // no leaked subscription on navigate-away
  )
  .subscribe({
    next: (page) => {
      this.requests.set(page.content);
      this.error.set(null);
      this.loading.set(false);
    },
    error: () => {
      this.error.set('Unable to load incoming requests.');
      this.loading.set(false);
    }
  });
```

**Accept action** — calls `acceptTrip`, navigates to the trip on success, handles the `409`
race explicitly:

```typescript
accept(trip: Trip): void {
  this.actionError.set(null);
  this.accepting.set(trip.id);
  this.tripService.acceptTrip(trip.id).subscribe({
    next: (accepted) => {
      this.accepting.set(null);
      this.router.navigate(['/trips', accepted.id]);   // success -> trip detail
    },
    error: (err: HttpErrorResponse) => {
      this.accepting.set(null);
      const apiError = err.error as ApiErrorResponse | undefined;
      if (err.status === 409) {
        // Someone else accepted first, or driver no longer AVAILABLE (BUG-03 guard).
        this.actionError.set(
          apiError?.message ?? 'This request was just taken or you are no longer available.'
        );
        this.requests.update((list) => list.filter((r) => r.id !== trip.id)); // drop stale card
      } else {
        this.actionError.set(apiError?.message ?? 'Unable to accept this request. Please try again.');
      }
    }
  });
}
```

**Template** — Angular `@if` / `@for` control flow, five states, Material cards, reusing the
app's `dh-page` / `dh-empty-state` / `dh-loading-state` classes:

```html
@if (loading()) {
  <div class="dh-loading-state"><mat-spinner diameter="40"></mat-spinner><p>Loading incoming requests...</p></div>
} @else if (!available()) {
  <mat-card class="dh-empty-state"><mat-icon>notifications_off</mat-icon>
    <p>Live trip requests will appear here once you're online.</p></mat-card>
} @else if (error()) {
  <mat-card class="dh-empty-state"><mat-icon>error_outline</mat-icon><p>{{ error() }}</p></mat-card>
} @else if (requests().length === 0) {
  <mat-card class="dh-empty-state"><mat-icon>notifications_active</mat-icon>
    <p>No incoming requests right now.</p></mat-card>
} @else {
  <div class="request-grid">
    @for (trip of requests(); track trip.id) {
      <mat-card class="request-card">
        <!-- pickup / dropoff / fare / distance -->
        <button mat-raised-button color="primary"
                [disabled]="accepting() !== null" (click)="accept(trip)">
          @if (accepting() === trip.id) { <mat-spinner diameter="18"></mat-spinner> }
          @else { Accept }
        </button>
      </mat-card>
    }
  </div>
}
```

---

## Why it was done this way

| Decision | Reason |
|----------|--------|
| **New `/available` endpoint** | No existing endpoint let a *driver* see the open request pool; `/api/trips` is ADMIN-only. Reuses `findByStatus`, so no new query. |
| **Polling with `interval` + `switchMap`** | Same interim pattern as `TripDetailComponent`; `switchMap` cancels an in-flight fetch if a new tick fires. WebSocket/SSE is a shared later TODO. |
| **Re-read profile each tick** | Keeps the page reactive if the driver toggles availability elsewhere; when not AVAILABLE the stream returns `EMPTY` and the empty state shows — no request polling. |
| **`takeUntilDestroyed(destroyRef)`** | Tears the stream down on navigation — no leaked subscription. |
| **Signals for all state** | Consistent with the rest of the app; template reads `loading()`, `requests()`, etc. |
| **Explicit `409` handling** | Ties to BUG-03 (accept race). On conflict we show a message and drop the stale card instead of failing silently. |
| **`accepting` signal** | Disables Accept buttons and shows a spinner on the one in flight, preventing double-accept. |
| **Reused `dh-*` classes + inline error signals** | The app has no snackbar infra; errors surface as banners/empty-states exactly like `register`/`trip-detail`. |

---

## Files touched

**Backend**
- `service/TripService.java` — `listAvailableRequests(Pageable)`
- `controller/TripController.java` — `GET /api/trips/available` (`DRIVER`/`ADMIN`)

**Frontend**
- `core/services/trip.service.ts` — `getAvailableRequests(page, size)`
- `features/drivers/incoming-request/incoming-request.component.ts` — live component (was static shell)
- `features/drivers/incoming-request/incoming-request.component.html` — new template
- `features/drivers/incoming-request/incoming-request.component.scss` — new styles

---

## Verification (from the feature doc)

| Scenario | Expected |
|----------|----------|
| Driver AVAILABLE, rider creates a trip | Request appears within one poll interval |
| Click **Accept** | Trip assigned, navigates to `/trips/{id}`, card disappears |
| Another driver accepts first | `409` message surfaced, card dropped — not a silent failure |
| Driver OFFLINE | Empty state shown, no request polling |
| Navigate away | Stream torn down, no leaked subscription |

> Not build-verified in this environment (`node_modules` not installed / no local Maven).
> Run `mvn compile` in `backend/` and `npm install && npm run build` in `frontend/`.

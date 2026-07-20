# BUG-05 — "Request a ride" fare preview isn't live, and submit errors are swallowed

- **Severity:** Medium (UX correctness; misleading estimate + silent failure)
- **Layer:** Frontend (Angular)
- **Type:** Reactivity bug + missing error handling
- **Primary file:** `frontend/src/app/features/trips/request-ride/request-ride.component.ts`
- **Related:** `frontend/src/app/features/trips/request-ride/request-ride.component.html`, `core/services/trip.service.ts`

---

## Symptom

Two distinct problems on the "Request a ride" page:

1. **Stale preview.** The fare estimate is fetched **once** on page load and
   never updates. Editing the pickup or dropoff field afterwards leaves the
   preview showing the original number — it doesn't behave like a live preview.
2. **Silent submit failure.** The submit `subscribe` has no error callback, so
   if the backend rejects the request, `submitting()` stays `true` forever and
   the rider sees nothing. In particular `dropoffAddress` is **not** marked
   required in the form (`dropoffAddress: ['']`) but the server may reject a
   blank drop-off — the rejection is invisible.

## Root cause

In `RequestRideComponent`:

- `ngOnInit()` calls `tripService.estimateFare(...)` a single time with the
  hardcoded `PLACEHOLDER_PICKUP` / `PLACEHOLDER_DROPOFF` coordinates and sets
  the `fareEstimate` signal. There is **no subscription to
  `form.valueChanges`**, so subsequent edits never re-trigger an estimate. (The
  in-file comment states this outright.)
- `submit()` subscribes with only a success handler:
  ```ts
  .subscribe((trip) => { this.submitting.set(false); this.router.navigate(...); });
  // no error handler -> submitting() never resets on failure
  ```

Note: the pickup/dropoff coordinates are intentionally hardcoded placeholders
(real geocoding is out of scope per the file's header comment). This bug is
about **reactivity and error handling**, not about geocoding — the preview
should still refresh when the form changes, and failures should surface.

## Defining terms

- **Reactive preview** — the estimate should recompute in response to form
  input changes, typically by subscribing to `form.valueChanges`.
- **`valueChanges` (Angular Reactive Forms)** — an `Observable` that emits on
  every form-value change; the idiomatic hook for live previews.
- **`debounceTime` / `switchMap` (RxJS)** — debounce rapid keystrokes and cancel
  the previous in-flight estimate so only the latest request resolves.
- **`takeUntilDestroyed` / `DestroyRef`** — unsubscribe the `valueChanges`
  stream when the component is destroyed to avoid a leak.
- **Signals** — `fareEstimate`, `submitting`, `submitError` are already Angular
  signals; update them from the stream / error callback.

## Approach to fix (implementable directly)

1. **Make the preview live.** In `ngOnInit` (or the constructor), subscribe to
   `this.form.valueChanges` and re-request the estimate on change:
   - pipe through `debounceTime(300)` and `switchMap(...)` so only the latest
     request wins and keystrokes don't spam the API;
   - guard against invalid/empty input before calling the service;
   - set `fareEstimate` from each response;
   - manage teardown with `takeUntilDestroyed(this.destroyRef)`.
   Keep the initial on-load estimate (or let the first `valueChanges`/`startWith`
   emission drive it). Because coordinates are placeholders, the estimate can
   remain based on them — the point is that the panel reacts to form activity
   rather than freezing after load.

2. **Handle submit errors.** Add an error callback (or `error:` handler object)
   to the `requestTrip(...)` subscription that:
   - resets `submitting.set(false)`, and
   - sets `submitError` with a rider-facing message (surface it in the
     template).

3. **Fix the validator mismatch.** Align client and server requirements for
   `dropoffAddress`: either mark it `Validators.required` in the form group so
   the UI blocks an empty drop-off before submit, **or** confirm the backend
   truly permits blank and adjust expectations. Pick whichever matches the
   server contract for `TripRequest` (`@NotBlank`) so the form can't submit
   something the API will reject.

## Verification

- Load the page, note the estimate, then edit the pickup/dropoff field →
  the preview updates (after the debounce) instead of staying frozen.
- Force a backend rejection (e.g. submit with a blank drop-off if the server
  requires it, or with the backend down) → `submitting()` resets and an error
  message is shown, rather than a stuck spinner.
- Happy path: valid submit still navigates to `/trips/{id}`.
- Confirm no console errors and no leaked subscription after leaving the page.

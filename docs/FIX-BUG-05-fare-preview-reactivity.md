# FIX BUG-05 — Live fare preview + surfaced submit errors

- **Status:** Fixed
- **Files changed:**
  - `frontend/src/app/features/trips/request-ride/request-ride.component.ts`
  - `frontend/src/app/features/trips/request-ride/request-ride.component.html`
  - `frontend/src/app/features/trips/request-ride/request-ride.component.scss`
- **Backend changes:** none. The server contract was already correct; the client
  was the side that disagreed with it.

Three defects were reported. All three are fixed, plus two adjacent problems the
report did not mention that would have kept the page broken anyway.

---

## 1. Stale preview — the estimate never refreshed

### Before

`ngOnInit` fired exactly one estimate and nothing ever re-triggered it. The
in-file comment admitted as much.

```ts
// BEFORE
ngOnInit(): void {
  // Kicks off a single fare estimate on load. The form does not currently
  // re-subscribe when pickup/dropoff values change afterwards, so editing
  // either address field after the first estimate does not refresh the
  // preview shown to the rider.
  this.tripService
    .estimateFare({ /* placeholder coords */ })
    .subscribe((estimate) => this.fareEstimate.set(estimate));
}
```

### After

One stream, driven by `form.valueChanges`, with the initial load folded in via
`startWith` so there is a single place that writes `fareEstimate`:

```ts
// AFTER
ngOnInit(): void {
  this.form.valueChanges
    .pipe(
      startWith(this.form.getRawValue()),
      debounceTime(ESTIMATE_DEBOUNCE_MS),
      distinctUntilChanged(
        (a, b) => a.pickupAddress === b.pickupAddress && a.dropoffAddress === b.dropoffAddress
      ),
      tap(() => {
        this.estimating.set(true);
        this.estimateError.set(false);
      }),
      switchMap(() =>
        this.tripService
          .estimateFare({
            pickupLat: PLACEHOLDER_PICKUP.lat,
            pickupLng: PLACEHOLDER_PICKUP.lng,
            dropoffLat: PLACEHOLDER_DROPOFF.lat,
            dropoffLng: PLACEHOLDER_DROPOFF.lng
          })
          .pipe(
            catchError(() => {
              this.estimating.set(false);
              this.estimateError.set(true);
              return EMPTY;
            })
          )
      ),
      takeUntilDestroyed(this.destroyRef)
    )
    .subscribe((estimate) => {
      this.fareEstimate.set(estimate);
      this.estimating.set(false);
    });
}
```

What each operator is doing, and why it is not optional:

| Operator | Purpose |
|---|---|
| `startWith(...)` | Drives the on-load estimate through the same pipe, so load and edit share one code path |
| `debounceTime(300)` | One request per typing pause instead of one per keystroke |
| `distinctUntilChanged` | Suppresses re-estimates when a value was re-set to the same text |
| `tap` | Flips `estimating` before the request so the UI can show it is refreshing |
| `switchMap` | Cancels the in-flight request when a newer edit arrives — a slow early response can never overwrite a newer one |
| `catchError` → `EMPTY` | Keeps the outer stream alive across a failed estimate |
| `takeUntilDestroyed` | Unsubscribes on destroy, no leak |

### The `catchError` placement is the subtle part

`catchError` is **inside** the `switchMap`, wrapping the inner request. This is
load-bearing and easy to get wrong:

```ts
// WRONG - one failed estimate permanently kills the preview
this.form.valueChanges.pipe(
  switchMap(() => this.tripService.estimateFare({ ... })),
  catchError(() => EMPTY)          // <- catches on the OUTER stream
)

// RIGHT - the failure is contained to that one request
this.form.valueChanges.pipe(
  switchMap(() => this.tripService.estimateFare({ ... }).pipe(
    catchError(() => EMPTY)        // <- catches on the INNER observable
  ))
)
```

In RxJS an error terminates the observable it propagates to. Caught on the outer
stream, the first transient 500 would complete `valueChanges` and the preview
would freeze for the rest of the page's life — reintroducing the exact bug being
fixed, but harder to spot because it needs a failed request to show up.

## 2. Silent submit failure

### Before

```ts
// BEFORE
.subscribe((trip) => {
  this.submitting.set(false);
  this.router.navigate(['/trips', trip.id]);
});
// NOTE: no error handler on this subscribe - if the backend rejects the
// request, submitting() never resets and nothing is shown to the rider.
```

`submitting()` stayed `true`, which keeps `[disabled]="submitting()"` on the
button — a permanently stuck spinner with no message.

### After

```ts
// AFTER
this.submitting.set(true);
this.submitError.set(null);   // clear any error from a previous attempt

// ...

.subscribe({
  next: (trip) => {
    this.submitting.set(false);
    this.router.navigate(['/trips', trip.id]);
  },
  error: (err: HttpErrorResponse) => {
    this.submitting.set(false);
    this.submitError.set(this.toRiderMessage(err));
  }
});
```

The template already rendered `submitError()`, so no markup change was needed for
this part — the signal was simply never being set.

### The error message needed more than the report suggested

The obvious move is to copy the pattern from `login.component.ts`:

```ts
// login.component.ts - the existing house pattern
const apiError = err.error as ApiErrorResponse | undefined;
this.errorMessage.set(apiError?.message ?? 'Unable to log in. Please try again.');
```

**That pattern produces a useless message for this endpoint.** Checking
`GlobalExceptionHandler.handleValidation`, a bean-validation 400 sets `message` to
a fixed generic string and puts the actionable text in `fieldErrors`:

```java
ErrorResponse body = ErrorResponse.builder()
        .status(HttpStatus.BAD_REQUEST.value())
        .message("Validation failed for one or more fields")   // <- generic
        .fieldErrors(fieldErrors)                              // <- the real detail
        .build();
```

So `apiError?.message` would show the rider **"Validation failed for one or more
fields"**. The fix prefers `fieldErrors` and falls back progressively:

```ts
/**
 * Turns an ApiErrorResponse into something worth showing a rider.
 *
 * A 400 from bean validation carries the generic "Validation failed for one or
 * more fields" in `message`; the actionable text is in `fieldErrors`, so
 * prefer that when present.
 */
private toRiderMessage(err: HttpErrorResponse): string {
  const apiError = err.error as ApiErrorResponse | undefined;

  const fieldMessages = apiError?.fieldErrors?.map((fe) => fe.message).filter(Boolean) ?? [];
  if (fieldMessages.length > 0) {
    return fieldMessages.join(' ');
  }

  if (apiError?.message) {
    return apiError.message;
  }

  // status 0 means the request never reached the server (offline, CORS, DNS).
  return err.status === 0
    ? 'Could not reach the server. Check your connection and try again.'
    : 'Unable to request your ride. Please try again.';
}
```

Now a blank drop-off reaching the server yields **"Dropoff address is required"**
(the `@NotBlank` message from `TripRequest`) instead of boilerplate.

`login.component.ts` and `register.component.ts` have the same weakness. I did not
change them — out of scope for this bug — but the helper is worth promoting to
`core/utils/` when someone touches those files.

## 3. Validator mismatch

The report asked to confirm the server contract before picking a side. Confirmed —
`TripRequest.dropoffAddress` **is** `@NotBlank`:

```java
@NotBlank(message = "Dropoff address is required")
String dropoffAddress
```

So the client was wrong, not the server. Added the matching validator:

```ts
readonly form = this.fb.group({
  pickupAddress: ['', [Validators.required]],
  // Required to match @NotBlank on the server's TripRequest.dropoffAddress -
  // without this the form happily submits something the API rejects.
  dropoffAddress: ['', [Validators.required]]
});
```

And the corresponding `mat-error`, which the pickup field already had but drop-off
did not:

```html
<input matInput formControlName="dropoffAddress" placeholder="Ferry Building, San Francisco, CA" />
<mat-icon matPrefix>flag</mat-icon>
@if (form.controls.dropoffAddress.hasError('required') && form.controls.dropoffAddress.touched) {
  <mat-error>Dropoff address is required</mat-error>
}
```

The invalid state is now caught client-side by the existing `form.invalid` guard
in `submit()`, so the bad request is never sent. The error handling from §2 still
matters as the backstop for everything else the server can reject.

## 4. Two problems the report did not mention

### 4.1 The preview refreshes but the number will not change

The coordinates are hardcoded placeholders — `PLACEHOLDER_PICKUP` and
`PLACEHOLDER_DROPOFF` are fixed San Francisco points, and geocoding is explicitly
out of scope. **Every re-estimate therefore posts identical coordinates and gets
back an identical fare.**

The stream is genuinely live and will produce different numbers the moment those
constants become geocoded values, but as it stands the visible amount will not
move when you type. Verifying by "edit a field and watch the number change" would
therefore look like a failure. Two things make the behavior observable instead:

```ts
readonly estimating = signal(false);
```

```html
<mat-card class="fare-card" [class.fare-card--updating]="estimating()">
  <h2>
    Fare estimate
    @if (estimating() && fareEstimate()) {
      <mat-spinner diameter="16" class="fare-inline-spinner"></mat-spinner>
    }
  </h2>
```

```scss
// Dim the previous amount while a newer estimate is in flight, so the rider can
// tell the number is being refreshed rather than frozen.
.fare-card--updating .fare-amount,
.fare-card--updating .fare-meta {
  opacity: 0.55;
}
```

The reliable verification is the network tab (§5), not the rendered figure.

I also updated the file's header comment so the next reader is not misled:

```ts
/**
 * ...
 * Because the coordinates are fixed, the re-fetched estimate currently resolves
 * to the same amount every time. The stream below is still wired up correctly so
 * that swapping these constants for geocoded values makes the preview live with
 * no further changes.
 */
```

### 4.2 A failed estimate showed an infinite spinner

The template's `@else` branch assumed "no estimate yet" always means "still
loading". With `fareEstimate()` null after a failed request, the card spun
forever. Added an explicit error branch:

```html
@if (fareEstimate(); as estimate) {
  <div class="fare-amount">${{ estimate.estimatedFare.toFixed(2) }}</div>
  <p class="fare-meta">{{ estimate.distanceKm.toFixed(1) }} km &middot; ~{{ estimate.estimatedDurationMinutes.toFixed(0) }} min</p>
} @else if (estimateError()) {
  <p class="error-text">Estimate unavailable right now.</p>
} @else {
  <div class="dh-loading-state">
    <mat-spinner diameter="28"></mat-spinner>
  </div>
}
```

## 5. Verification

### 5.1 What was actually run

The Angular AOT build passes, which type-checks the component **and** compiles the
template — so the new `estimating()` / `estimateError()` bindings and the
`mat-error` block are verified, not just asserted:

```
Application bundle generation complete. [2.511 seconds]
Output location: /home/suryaguru/StudioProjects/CredXFinal/frontend/dist/dispatchhub-frontend
EXIT: 0
```

I also diffed the type-checker against a clean baseline (`git stash` of my
changes, `tsc --noEmit`, then restore). Identical error sets before and after:
**zero new errors introduced.**

### 5.2 Getting to a green build required working around two pre-existing repo defects

Neither is caused by this fix, but you cannot build the frontend as committed, so
they are worth flagging:

**a. The TypeScript pin is incompatible with Angular 20.** `package.json` pins
`typescript@~5.6.0`; `@angular-devkit/build-angular@20.3.32` requires
`>=5.8 <6.0`. A plain `npm install` fails outright, and even with
`--legacy-peer-deps` the build dies:

```
Error: The Angular Compiler requires TypeScript >=5.8.0 and <6.0.0 but 5.6.3 was found instead.
```

I built against a locally installed `typescript@5.8.3` (`npm install --no-save`,
so `package.json` and the lockfile were untouched). **The pin is still broken in
the repo** — bumping it to `~5.8.0` is a one-line change I left alone because it is
outside this bug.

**b. Five `TS2729` errors block compilation.** The repo-wide pattern of using a
constructor-injected field in a class-field initializer:

```
login.component.ts(38,24):        error TS2729: Property 'fb' is used before its initialization.
register.component.ts(43,24):     error TS2729: Property 'fb' is used before its initialization.
dashboard.component.ts(24,31):    error TS2729: Property 'authService' is used before its initialization.
main-layout.component.ts(38,31):  error TS2729: Property 'authService' is used before its initialization.
request-ride.component.ts(42,24): error TS2729: Property 'fb' is used before its initialization.
```

I fixed the one in `request-ride.component.ts` — it is the file this bug owns, and
the fix is to switch to `inject()`, which the codebase already uses in
`trip-detail.component.ts`:

```ts
// BEFORE - constructor injection, but `form` initializes before `fb` exists
readonly form = this.fb.group({ ... });
constructor(
  private fb: FormBuilder,
  private tripService: TripService,
  private router: Router
) {}

// AFTER
private readonly destroyRef = inject(DestroyRef);
private readonly fb = inject(FormBuilder);
private readonly tripService = inject(TripService);
private readonly router = inject(Router);

readonly form = this.fb.group({ ... });
```

The other four still have it. To prove the build, I temporarily silenced those
four, confirmed the green build above, then reverted them — `git status` shows
only the three request-ride files modified. **They remain broken on `main`** and
need the same `inject()` treatment in a separate change.

### 5.3 Not run: browser and unit tests

There is no test file for this component and I did not add one, nor did I run the
page in a browser. `ng test` needs a Karma/Chrome setup that is not available
here. The runtime behavior below is reasoned from the code and the AOT build, not
observed:

| Check | How |
|---|---|
| Preview refreshes on edit | Devtools Network → type in either field → a new `POST /api/trips/estimate-fare` ~300 ms after you stop. The amount will not change (§4.1) |
| Debounce works | Type a long string quickly → one request, not one per character |
| No stuck spinner on failure | Stop the backend, submit → button re-enables, message appears under the form |
| Validation message | Clear drop-off, blur, submit → "Dropoff address is required", no network request |
| No leak | Navigate away mid-debounce → no console error, no late request |
| Happy path | Valid submit → navigates to `/trips/{id}` |

## 6. Environment note

`npm install` was run in `frontend/`, so `node_modules/` now exists (gitignored).
It contains a `--legacy-peer-deps` resolution plus an unsaved `typescript@5.8.3`,
so it does **not** match what `package.json` describes. Delete it and reinstall
once the TS pin is corrected. The generated `package-lock.json` and `dist/` were
removed — the repo tracked neither.

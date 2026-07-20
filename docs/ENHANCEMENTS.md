# DispatchHub — Enhancement Implementation Guide

This document lays out a concrete, code-grounded approach for each of the
"Enhancement Opportunities" listed in the [README](../README.md#enhancement-opportunities).
Every section has two parts:

- **Functional** — what the user/operator gets and how it behaves.
- **Technical** — where it plugs into the existing `Controller → Service → Repository → Entity`
  backend and the Angular standalone/signals frontend, plus the concrete files to touch.

The guiding principle from the evaluation criteria is *fit the existing
architecture, don't bolt on*. Each approach below reuses the conventions
already in the repo: DTOs at every boundary, `@PreAuthorize` + ownership
checks, `FareProperties`-style config, signal-based frontend state, and the
`environment.ts` config seam.

Priority ordering (effort vs. standout value):

| # | Enhancement | Effort | Value | Suggested order |
|---|---|---|---|---|
| 1 | Rate limiting on `POST /api/trips` | Low | Medium | 1st |
| 2 | Integration/contract tests for trip state machine | Low–Med | High | 2nd |
| 3 | Refresh tokens | Medium | High | 3rd |
| 4 | Real-time trip updates (SSE) | Medium | High | 4th |
| 5 | Surge pricing (dynamic) | Medium | Medium | 5th |
| 6 | Driver earnings/payout view | Med | Medium | 6th |
| 7 | Geocoding integration | Med | Medium | 7th |
| 8 | Dockerize full stack | Low–Med | Medium | anytime |

---

## 1. Rate limiting on `POST /api/trips`

### Functional
A rider (or a script using a rider's token) cannot spam trip requests. Beyond
N requests inside a rolling window, the API returns `429 Too Many Requests`
with the standard error shape and a `Retry-After` header. The rider UI shows a
friendly "You're requesting too fast, try again in a moment" message rather
than silently failing.

### Technical
The limiter must key on the authenticated rider, not just IP (behind a proxy
all riders can share an IP). `CurrentUser.id()` is already available in the
request scope.

**Approach A — in-process, zero infra (recommended for the time box):**
- Add [Bucket4j](https://bucket4j.com/) (`com.bucket4j:bucket4j-core`) to
  `backend/pom.xml`.
- Create `RateLimitService` holding a `ConcurrentHashMap<Long, Bucket>` keyed
  by user id. Configure e.g. 5 requests / 60s refill (greedy).
- Enforce it in a small `HandlerInterceptor` or, cleaner and more targeted, a
  dedicated method annotation:
  - New annotation `@RateLimited` + an `@Aspect` (`spring-boot-starter-aop`)
    around `TripController.requestTrip`. The aspect reads the current user id
    from the `CurrentUser` bean, resolves the bucket, and calls
    `tryConsume(1)`.
  - On failure throw a new `RateLimitExceededException`.
- Map it in `GlobalExceptionHandler`:
  ```java
  @ExceptionHandler(RateLimitExceededException.class)
  public ResponseEntity<ErrorResponse> handleRateLimit(RateLimitExceededException ex) {
      return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
          .header(HttpHeaders.RETRY_AFTER, String.valueOf(ex.getRetryAfterSeconds()))
          .body(/* same ErrorResponse shape used everywhere else */);
  }
  ```
- Make limits configurable the same way fares already are — a
  `RateLimitProperties` bean bound to `dispatchhub.ratelimit.*` in
  `application.yml` (`capacity`, `refill-period-seconds`), mirroring
  `FareProperties`.

**Approach B — distributed:** back the buckets with Redis
(`bucket4j-redis` + Lettuce). Only worth it if the app is expected to run
multi-instance; otherwise it adds infra the challenge doesn't need. Note the
choice in the PR.

**Files:** `pom.xml`, new `config/RateLimitProperties.java`,
`service/RateLimitService.java`, `annotation/RateLimited.java` +
`aspect/RateLimitAspect.java`, new `exception/RateLimitExceededException.java`,
`exception/GlobalExceptionHandler.java`, `application.yml`.

**Frontend:** in `error.interceptor.ts`, special-case `status === 429` to show
the retry toast; `request-ride.component.ts` already needs an error handler on
its `requestTrip` subscribe (see the NOTE in that file) — wire the 429 message
there.

**Verify:** loop `curl`/Postman `POST /api/trips` past the threshold with one
token → expect `429` + `Retry-After`. Unit-test `RateLimitService` bucket math.

---

## 2. Integration / contract tests for the trip state machine

### Functional
Confidence that the lifecycle `REQUESTED → ACCEPTED → ARRIVED → IN_PROGRESS →
COMPLETED` (and `CANCELLED` from any non-terminal state) is enforced: illegal
transitions are rejected, ownership rules hold, and the accept-trip race is
serialized. This is the highest-ROI item — it protects every other change.

### Technical
There's already a test seam: `backend/src/test/java/.../service/TripServiceTest.java`
and `GeoUtilsTest.java`. Extend rather than invent.

**Two layers:**

1. **Service-level state-machine tests** (fast, no web layer) in
   `TripServiceTest`:
   - Parameterized test over every `(fromStatus, action)` pair asserting that
     illegal actions throw `InvalidTripStateException` and legal ones advance
     status + stamp the right timestamp (`acceptedAt`, `arrivedAt`, …).
   - Ownership: a driver not assigned to a trip calling `arrive/start/complete`
     → rejected; a rider reading another rider's trip → rejected
     (`assertTripParty`).
   - Use Mockito for repositories (pattern already in the file) so these stay
     unit-speed.

2. **Integration/contract tests** (full Spring context + real transitions):
   - `@SpringBootTest` + `MockMvc`, running against **Testcontainers
     PostgreSQL** (add `org.testcontainers:postgresql` + `junit-jupiter`) so
     JPA, the pessimistic lock in `findByIdForUpdate`, and Postgres semantics
     are exercised for real — an H2 substitute would not reproduce the
     `SELECT ... FOR UPDATE` behavior faithfully.
   - Drive the real HTTP contract: register rider + driver → `POST /api/trips`
     → `POST /{id}/accept` → arrive → start → complete, asserting status and
     JSON shape at each step (this doubles as living API documentation).
   - **Concurrency/contract test for BUG-03:** fire two `accept` calls on the
     same `REQUESTED` trip from two threads; assert exactly one `200` and one
     `409/InvalidTripState`, and that the trip ends with a single assigned
     driver. This locks in the race fix already made on this branch.

**Files:** extend `TripServiceTest.java`; new
`src/test/java/.../TripLifecycleIntegrationTest.java`; `pom.xml`
(testcontainers, spring-security-test); optional
`src/test/resources/application-test.yml`.

**Verify:** `mvn test` green; deliberately break a transition guard and confirm
a test goes red.

---

## 3. Refresh tokens instead of a single long-lived JWT

### Functional
Access tokens become short-lived (e.g. 15 min), so a leaked token has a small
blast radius. A long-lived, **revocable** refresh token (e.g. 7 days) lets the
client transparently obtain new access tokens without re-login. Logout and
"revoke all sessions" actually invalidate access — impossible today because the
current JWT is stateless and lives 24h (`JWT_EXPIRATION_MS=86400000`).

### Technical
Keep the access token exactly as-is (`JwtService.generateToken`), just shorten
`dispatchhub.jwt.expiration-ms`. Add a **stored, opaque** refresh token so it
can be revoked (a stateless refresh JWT can't be).

**Backend:**
- New entity `RefreshToken { id, user, tokenHash, expiresAt, revoked, createdAt }`.
  Store only a **SHA-256 hash** of the random token (never the raw value), same
  spirit as password hashing already in `AuthService`.
- `RefreshTokenService`: `issue(user)` → generates a `SecureRandom` 256-bit
  token, persists its hash, returns the raw token once. `rotateAndValidate(raw)`
  → look up by hash, check not expired/revoked, revoke the old row, issue a new
  one (**rotation** — detects reuse of a stolen token).
- Extend `AuthResponse` with `refreshToken` (+ existing `token`/`expiresInMs`).
  `AuthService.login/register` call `refreshTokenService.issue(user)`.
- New endpoints on `AuthController` (already `permitAll` under `/api/auth/**`):
  - `POST /api/auth/refresh { refreshToken }` → new access + rotated refresh.
  - `POST /api/auth/logout { refreshToken }` → revoke it.
- Optional: a scheduled cleanup (`@Scheduled`) purging expired rows.

**Frontend:**
- `AuthService` stores both tokens (`dispatchhub_token` +
  `dispatchhub_refresh`).
- `auth.interceptor.ts` stays attaching the access token; add refresh logic in
  `error.interceptor.ts`: on `401`, call `/auth/refresh` once, retry the failed
  request (`switchMap`), and gate concurrent 401s behind a single in-flight
  refresh (a `BehaviorSubject<boolean>` lock) so a burst of 401s triggers one
  refresh, not many. On refresh failure → `authService.logout()` + redirect to
  login.

**Files:** new `entity/RefreshToken.java`,
`repository/RefreshTokenRepository.java`, `service/RefreshTokenService.java`,
new request DTO `RefreshTokenRequest.java`; edit `AuthController.java`,
`AuthService.java`, `AuthResponse.java`, `application.yml`
(`refresh-expiration-ms`); frontend `auth.service.ts`, `error.interceptor.ts`,
`user.model.ts`.

**Security notes:** rotation + reuse-detection (if a revoked token is
presented, revoke the whole family/user). Consider delivering the refresh token
as an `HttpOnly` cookie to keep it out of JS if XSS is a concern — trade-off
vs. the current localStorage model; call it out in the PR.

**Verify:** log in → wait past access expiry (or set it to 30s) → make a call →
observe silent refresh in the network tab; call `/logout` then try to refresh →
rejected.

---

## 4. Real-time trip updates via SSE (replace interval polling)

### Functional
The trip detail page updates the instant status changes (driver accepts,
arrives, starts, completes) instead of lagging by one poll interval. Lower
server load than every client polling `GET /api/trips/{id}` on a timer.

### Technical
There's an explicit seam for this: `TripDetailComponent` polls with
`interval(environment.pollingIntervalMs)` and the `TODO` at
`trip-detail.component.ts:61` marks exactly where a push channel plugs in. The
signal `trip()` is already the single source of truth the UI renders — a push
implementation just `set()`s that same signal.

**SSE over WebSocket/STOMP** is the right call here: updates are one-directional
(server → client), SSE rides plain HTTP (works through the existing security
filter chain and CORS config with no new protocol), and it's far less machinery
than STOMP for this use case.

**Backend:**
- `SseEmitterRegistry` (a `@Component`): `Map<Long tripId, List<SseEmitter>>`
  (use `CopyOnWriteArrayList`), with add-on-subscribe and
  remove-on-completion/timeout/error.
- New endpoint `GET /api/trips/{id}/stream` on `TripController` returning
  `SseEmitter` (`produces = TEXT_EVENT_STREAM_VALUE`), guarded by the **same**
  `@PreAuthorize` + `tripService.assertTripParty` ownership check the existing
  `getTrip` uses — never leave the stream open before the ownership check.
- In `TripService`, after any successful transition
  (`accept/arrive/start/complete/cancel`) call
  `registry.publish(tripId, TripResponse)`. Reuse the existing
  `TripResponse` DTO as the event payload so the client type is unchanged.
- Heartbeat: send a comment/ping every ~20s so proxies don't drop idle
  connections; set a generous emitter timeout.

**Frontend:**
- `TripService.streamTrip(id)` → `new EventSource(...)` wrapped as an
  `Observable<Trip>` (attach the JWT — `EventSource` can't set headers, so
  either accept a short-lived token as a query param on this endpoint or use a
  small polyfill/`fetch`-based SSE that supports headers; document the choice).
- In `TripDetailComponent`, replace the `interval(...).pipe(...)` block with a
  subscription to `streamTrip()`, still doing `this.trip.set(trip)` — the rest
  of the component is untouched.
- Keep a **polling fallback**: if `EventSource` errors/unsupported, fall back to
  the current interval poll. This preserves resilience and lets you ship
  incrementally.

**Files:** new `sse/SseEmitterRegistry.java`; edit `TripController.java`,
`TripService.java`; frontend `trip.service.ts`, `trip-detail.component.ts`,
`environment.ts` (stream URL toggle). Confirm `open-in-view: false` interplay —
build the `TripResponse` inside the transactional service method before
publishing, so no lazy load happens on the emitter thread.

**Verify:** open trip detail as a rider; from another session drive the trip
through states as the driver; UI updates within a second without a poll tick.

---

## 5. Surge pricing based on real-time supply/demand

### Functional
`surge-multiplier` is currently a static `1.0` in `application.yml`. Replace it
with a value computed from live conditions: when demand (open `REQUESTED` trips)
outstrips supply (`ONLINE`/available drivers), the multiplier rises; the rider
sees the surge reflected in the fare estimate *and* a small "1.4× surge" badge
so pricing stays transparent.

### Technical
`FareEstimationService.calculateFare` already multiplies by
`fareProperties.getSurgeMultiplier()`. The change is to make that factor
*computed* instead of a constant, without touching the fare formula itself.

**Backend:**
- `SurgePricingService.currentMultiplier()`:
  - demand = count of `REQUESTED` unassigned trips (a `countByStatus` on
    `TripRepository`; add the derived query).
  - supply = count of available drivers (`DriverProfileRepository` by
    `DriverStatus.ONLINE`).
  - `ratio = demand / max(supply, 1)`; map to a multiplier via banded steps
    (e.g. `ratio ≤ 1 → 1.0`, `≤ 2 → 1.3`, `≤ 3 → 1.6`, else `2.0`), **clamped**
    to a configurable `min/max` (add `dispatchhub.fare.surge-max` etc. to
    `FareProperties`). Banding avoids jittery prices.
  - Cache the result briefly (`@Cacheable` with a short TTL, or a
    `Duration`-guarded memo) so every estimate doesn't run two count queries;
    recompute every ~30–60s.
- `FareEstimationService.estimate` and `calculateFare` take the multiplier from
  `SurgePricingService` instead of the static property (keep the static value as
  the fallback/floor). Return the applied multiplier in `FareEstimateResponse`
  (add a `surgeMultiplier` field) so the client can display it.
- Persist the applied multiplier on the `Trip` at request time (add a
  `surge_multiplier` column) so a completed trip's fare is auditable and doesn't
  retroactively change.

**Frontend:**
- `request-ride.component.ts` shows a surge badge when `surgeMultiplier > 1`
  from the estimate response. (This dovetails with fixing the fare-preview
  reactivity so the estimate — and its surge — refreshes live.)

**Files:** new `service/SurgePricingService.java`; edit
`FareEstimationService.java`, `FareProperties.java`, `application.yml`,
`FareEstimateResponse.java`, `TripService` (stamp multiplier on request),
`Trip.java` + schema; frontend request-ride component/model.

**Verify:** seed many `REQUESTED` trips / few `ONLINE` drivers → estimate
multiplier climbs; restore balance → returns to `1.0`. Unit-test the
ratio→multiplier banding and clamp.

---

## 6. Driver earnings / payout view

### Functional
A driver sees their earnings: total, this-week, per-trip breakdown of completed
trips, and (optionally) a simple payout summary (platform commission vs. driver
take-home). Admins could view any driver's earnings.

### Technical
The data already exists — `Trip.finalFare` is set on completion and trips link
to a `DriverProfile`. This is mostly an aggregation + read endpoint + a UI page,
no new write paths.

**Backend:**
- Aggregate query on `TripRepository` (JPQL, done in the DB — not in-memory like
  the analytics endpoint deliberately does):
  ```java
  @Query("select coalesce(sum(t.finalFare),0), count(t) from Trip t " +
         "where t.driver.id = :driverId and t.status = 'COMPLETED' " +
         "and t.completedAt between :from and :to")
  ```
  Plus a paginated `findByDriverIdAndStatus(..., COMPLETED, ...)` for the
  line-item list.
- `EarningsService.getDriverEarnings(driverProfileId, from, to)` returns a new
  `DriverEarningsResponse { totalGross, tripCount, commission, netPayout,
  periodFrom, periodTo, List<TripEarningLine> }`. Commission = `gross ×
  configurable rate` (`dispatchhub.payout.commission-rate` in `application.yml`,
  bound via a properties bean like `FareProperties`).
- Endpoint `GET /api/drivers/{id}/earnings?from=&to=` on `DriverController`
  (already `hasAnyRole('ADMIN','DRIVER')` at the filter level). Enforce that a
  DRIVER can only read **their own** driver profile id — mirror the ownership
  pattern used for trips; an ADMIN may read any.

**Frontend:**
- New standalone `DriverEarningsComponent` under `features/drivers/earnings/`,
  added to `app.routes.ts` behind `roleGuard(['DRIVER','ADMIN'])`, plus a nav
  link in `main-layout.component` for drivers.
- Reuse `stat-card.component.ts` for the KPI tiles (total / this week / trips)
  and a Material table for the per-trip breakdown — matches the existing admin
  dashboard + trips list look, satisfying the UI-consistency criterion.
- `DriverService.getEarnings(id, from, to)` + `DriverEarnings` model mirroring
  the DTO.

**Files:** new `service/EarningsService.java`,
`dto/response/DriverEarningsResponse.java`,
`config/PayoutProperties.java`; edit `TripRepository.java`,
`DriverController.java`, `application.yml`; frontend new earnings
component/model + `driver.service.ts`, `app.routes.ts`,
`main-layout.component`.

**Verify:** complete a few trips as a driver, open the earnings page, cross-check
the sum against the trips' `finalFare`. Confirm a driver gets `403` reading
another driver's earnings.

---

## 7. Geocoding integration (real addresses instead of placeholder coords)

### Functional
"Request a ride" accepts typed pickup/dropoff **addresses** and turns them into
real coordinates, so fare estimates reflect the actual route. Today
`request-ride.component.ts` hardcodes `PLACEHOLDER_PICKUP/DROPOFF` San Francisco
coords (see the NOTE block there).

### Technical
Geocode **server-side**, not in the browser — keeps the provider API key off the
client and lets the backend cache and validate. Abstract behind an interface so
the provider is swappable and tests don't hit the network.

**Backend:**
- `GeocodingProvider` interface: `Optional<Coordinates> geocode(String address)`.
- Implementations:
  - `NominatimGeocodingProvider` (OpenStreetMap, no API key — good default for a
    challenge) using Spring's `RestClient`/`WebClient`, honoring the usage
    policy (set a `User-Agent`, low rate).
  - Optionally a Google/Mapbox impl selected via
    `dispatchhub.geocoding.provider` config.
  - A `NoOpGeocodingProvider` / test double returning fixed coords for tests and
    offline dev, chosen via a `@ConditionalOnProperty` toggle so the app still
    runs with no external dependency.
- New endpoint `GET /api/geocode?q=<address>` → `{ lat, lng, formattedAddress }`,
  or fold geocoding into the request flow: accept addresses on `TripRequest` and
  geocode inside `TripService.requestTrip` (fail with a validation-style error
  if an address can't be resolved). Prefer a dedicated geocode endpoint so the
  UI can show a confirmed address + resolved pin before submit.
- Cache lookups (`@Cacheable` keyed by normalized address) — addresses repeat and
  providers rate-limit.

**Frontend:**
- Replace the two hardcoded constants: on address blur / debounced input, call
  `TripService.geocode(address)` and store the returned coords in signals; send
  those to `estimateFare`/`requestTrip` instead of the placeholders.
- Optional UX: autocomplete dropdown of provider suggestions. Minimum viable:
  free-text field → geocode on blur → show resolved address + estimate.

**Files:** new `geocoding/GeocodingProvider.java` + impls,
`config/GeocodingProperties.java`, `controller` addition (or `TripController`
`/geocode`); edit `TripService`/`TripRequest` if geocoding inline;
`application.yml`; frontend `request-ride.component.ts`, `trip.service.ts`,
model.

**Verify:** type a real address → coordinates resolve and the fare estimate
changes vs. a different address; unreachable/garbage address → graceful error,
no submit with bad coords. Keep the placeholder path as an offline fallback so
the demo never hard-fails on a network hiccup.

---

## 8. Dockerize backend + frontend + Postgres (one-command startup)

### Functional
`docker compose up` brings up Postgres, the Spring Boot API, and the Angular
app together with correct wiring — no manual DB creation, no separate
`mvn`/`npm` terminals. Lowers setup friction for reviewers.

### Technical
The app is already env-var driven (`DB_URL`, `JWT_SECRET`,
`CORS_ALLOWED_ORIGINS`, …) via `${VAR:default}` in `application.yml`, so
containerizing is mostly packaging + compose wiring.

- **Backend `Dockerfile`** (multi-stage): `maven:3.9-eclipse-temurin-21` builds
  the jar → `eclipse-temurin:21-jre` runs it. Expose 8080. Read DB creds from
  env (already supported).
- **Frontend `Dockerfile`** (multi-stage): `node:20` runs `npm ci && npm run
  build` → serve the static `dist/` from `nginx:alpine`. Add an nginx config
  that proxies `/api` to the backend service (or point
  `environment.prod.ts` at the compose backend host).
- **`docker-compose.yml`**: `postgres:15` (with a named volume + healthcheck),
  `backend` (`depends_on` postgres healthy, env for DB + JWT), `frontend`
  (`depends_on` backend). Since the schema uses `ddl-auto: update` and
  `DataLoader` seeds an empty DB on first boot, no manual SQL step is needed —
  call that out in the README.
- Add a `.dockerignore` per module (exclude `target/`, `node_modules/`,
  `.git`). Parameterize secrets through a compose `.env` file, never bake the
  real `JWT_SECRET` into an image.

**Files:** `backend/Dockerfile`, `frontend/Dockerfile`,
`frontend/nginx.conf`, `docker-compose.yml`, `.dockerignore` files, README
setup section.

**Verify:** `docker compose up` on a clean machine → visit `http://localhost`
→ register/login works against the containerized API and DB.

---

## Cross-cutting conventions to preserve

Whatever you pick up, keep it consistent with what's already here so it reads as
part of the codebase, not bolted on:

- **DTOs at every boundary** — never serialize entities directly (the codebase
  is strict about this).
- **Config via `@ConfigurationProperties`** beans bound to `dispatchhub.*` in
  `application.yml`, exactly like `FareProperties` — don't scatter `@Value`s.
- **Errors via `GlobalExceptionHandler`** with the existing `ErrorResponse`
  shape; add a typed exception per new failure mode.
- **Authorization = `@PreAuthorize` (coarse) + service-level ownership checks
  (fine)**, following `TripService.assertTripParty`. Never rely on role alone
  where an ownership rule exists.
- **Frontend state in signals**, HTTP in the `core/services` layer, config in
  `environment.ts`; new pages are standalone components wired through
  `app.routes.ts` guards and the role-driven nav in `main-layout`.
- **Write the verification you did** into the PR description (manual steps are
  fine; automated tests are a bonus per the evaluation criteria).

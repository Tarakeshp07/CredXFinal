# 🚖 DispatchHub — Ride Dispatch & Driver Matching System

> **Hackathon Submission** — Round 2 Challenge
> A production-quality ride-hailing dispatch core inspired by Uber's trip lifecycle, built with **Java 21 + Spring Boot 3.3** on the backend and **Angular 20** on the frontend.

---

## 📖 Table of Contents

- [Project Overview](#-project-overview)
- [Architecture](#-architecture)
- [Existing Features](#-existing-features)
- [What We Fixed — Bug Reports](#-what-we-fixed--bug-reports)
- [What We Built — New Features](#-what-we-built--new-features)
- [Enhancement Opportunities](#-enhancement-opportunities)
- [Evaluation Criteria](#-evaluation-criteria)
- [Running with Docker (Recommended)](#-running-with-docker-recommended)
- [Running from Source](#-running-from-source)
- [Demo Credentials](#-demo-credentials)
- [Additional Documentation](#-additional-documentation)

---

## 🧭 Project Overview

DispatchHub models three user roles:

| Role | Description |
|------|-------------|
| **RIDER** | Requests trips, sees live fare estimates, tracks trip status, rates drivers |
| **DRIVER** | Goes online/offline, accepts trip requests, moves trips through their lifecycle |
| **ADMIN** | Monitors live trips and drivers from an ops dashboard, views analytics, force-cancels stuck trips |

### Trip Lifecycle

```
REQUESTED -> ACCEPTED -> ARRIVED -> IN_PROGRESS -> COMPLETED
                |            |           |
            CANCELLED   CANCELLED   CANCELLED
```

`CANCELLED` is reachable from any non-terminal state.

---

## 🏗️ Architecture

### Backend

- **Java 21**, **Spring Boot 3.3.x**, Maven
- **Spring Security** with stateless **JWT** auth (`Authorization: Bearer <token>`)
- **Spring Data JPA** + **PostgreSQL** — layered `Controller -> Service -> Repository -> Entity`
- DTOs at every controller boundary — entities are never serialized directly
- Bean Validation (`@NotNull`, `@Size`, `@Pattern`, etc.) on request DTOs
- `@RestControllerAdvice` global exception handler with a consistent error shape
- Pagination via Spring Data `Pageable` on trip and driver list endpoints

### Frontend

- **Angular 20+**, fully **standalone components** (no `NgModule`s)
- **Angular Material** for UI (`mat-sidenav`, `mat-toolbar`, `mat-table`, `mat-paginator`, etc.)
- **RxJS** + `HttpClient` in a dedicated services layer (`core/services`)
- **Angular Signals** for current-user auth state and polled live trip status
- Functional route guards (`CanActivateFn`) for auth and role-based routing
- An `HttpInterceptorFn` attaches the JWT to every outgoing API request

### Database

PostgreSQL. See [`docs/DATABASE-SCHEMA.sql`](docs/DATABASE-SCHEMA.sql) for `CREATE TABLE` statements and [`docs/ER-DIAGRAM.md`](docs/ER-DIAGRAM.md) for the entity-relationship diagram.

**Core tables:** `users`, `driver_profiles`, `rider_profiles`, `trips`, `trip_status_history`, `reviews`

### API Flow

1. Client calls `POST /api/auth/login` (or `/register`) and receives a JWT.
2. Every subsequent request carries `Authorization: Bearer <token>`.
3. `JwtAuthenticationFilter` validates the token and populates the Spring Security context with a `UserPrincipal` (id, email, role).
4. Controllers use `@PreAuthorize` (method-level) plus the `SecurityConfig` filter chain (URL-level) for role checks, and pull the current user via the `CurrentUser` helper bean.
5. Full endpoint reference: [`docs/API-DOCUMENTATION.md`](docs/API-DOCUMENTATION.md).

### Folder Structure

Full annotated tree: [`docs/FOLDER-STRUCTURE.md`](docs/FOLDER-STRUCTURE.md).

```
CredXFinal/
├── backend/                  Spring Boot API (Maven)
│   ├── src/main/java/com/credx/dispatchhub/
│   │   ├── config/           Security, CORS, JWT configuration
│   │   ├── controller/       REST controllers (Trip, Driver, Admin, Auth, Rider)
│   │   ├── dto/              Request and response DTOs
│   │   ├── entity/           JPA entities
│   │   ├── enums/            TripStatus, DriverStatus, Role
│   │   ├── exception/        Custom exceptions + GlobalExceptionHandler
│   │   ├── repository/       Spring Data JPA repositories
│   │   ├── service/          Business logic layer
│   │   └── util/             GeoUtils, JwtUtils, CurrentUser helper
│   └── pom.xml
├── frontend/                 Angular 20 SPA
│   └── src/app/
│       ├── core/             Auth guard, HTTP interceptor, services
│       ├── features/         Page components (trips, drivers, admin, auth)
│       └── shared/           Shared components (TripStatusChip, etc.)
├── docs/                     ER diagram, API docs, schema, folder structure
├── seed-data/                Raw SQL seed data
├── docker-compose.yml        Full-stack Docker Compose
├── docker-compose.build.yml  Local build overlay
├── deploy.sh                 GHCR build and publish script
└── README.md                 You are here
```

---

## ✅ Existing Features (Already Working)

**Backend**
- JWT auth: register + login, working end to end, token expiry enforced
- Role-based access control via Spring Security (`RIDER` / `DRIVER` / `ADMIN`)
- Full CRUD-equivalent flows for Trip, DriverProfile, RiderProfile
- Trip lifecycle endpoints: request, accept, arrive, start, complete, cancel
- Fare estimation endpoint (base fare + per-km rate + per-minute rate)
- Driver availability toggle (go online/offline) and location update
- Paginated trip list and driver list endpoints
- Admin dashboard stats endpoint and a trips-per-driver analytics endpoint
- Global exception handling with a consistent JSON error shape
- `DataLoader` (`CommandLineRunner`) seeds realistic dev data on first boot

**Frontend**
- Login / register pages wired to the real backend, JWT stored client-side
- Role-based functional route guards (`authGuard`, `guestGuard`, `roleGuard`)
- Main layout: `mat-sidenav` + `mat-toolbar`, nav links driven by role
- Admin dashboard with live stat cards pulled from the backend
- Trips list (admin): paginated Material table with a status filter
- Trip detail page: trip info + status timeline, polled on an interval and held in an Angular Signal
- Driver management page (admin): paginated Material table of drivers
- Request a ride form with a fare estimate preview panel
- `AuthService` / `TripService` / `DriverService` / `RiderService` / `DashboardService`, all typed against models matching the backend DTOs

---

## 🐛 What We Fixed — Bug Reports

All 5 reported bugs were identified, root-caused, and fixed.

---

### BUG-01 — Fare Estimates Wrong for Long Trips (Haversine Degrees vs Radians)

**Severity:** High — incorrect money math on every trip
**File:** `backend/src/main/java/com/credx/dispatchhub/util/GeoUtils.java`

**Symptom:**
The fare preview and persisted `fareEstimate` / `distanceKm` look roughly plausible for short trips but become increasingly wrong for longer distances.

**Root Cause:**
`GeoUtils.distanceKm` implements the Haversine formula but feeds raw **degrees** into `Math.sin`, `Math.cos`, and `Math.atan2`, which all expect **radians**. The error is small for tiny coordinate deltas and grows badly for longer trips.

**Fix Applied:**
Converted all latitude/longitude values from degrees to radians using `Math.toRadians()` before the trigonometric calculations. Method signature and return type unchanged — no callers needed modification.

```java
// Before — degrees fed into trig functions (wrong)
double latDistance = lat2 - lat1;
double a = Math.sin(latDistance / 2) * Math.sin(latDistance / 2)
        + Math.cos(lat1) * Math.cos(lat2) * ...;

// After — all inputs converted to radians first (correct)
double lat1Rad = Math.toRadians(lat1);
double lat2Rad = Math.toRadians(lat2);
double latDistance = Math.toRadians(lat2 - lat1);
double lngDistance = Math.toRadians(lng2 - lng1);
double a = Math.sin(latDistance / 2) * Math.sin(latDistance / 2)
        + Math.cos(lat1Rad) * Math.cos(lat2Rad) * ...;
```

**Verified:** SF to Oakland (~13.2 km) now returns the correct distance and fare as documented in `docs/API-DOCUMENTATION.md`.

---

### BUG-02 — N+1 Query Problem on List Endpoints

**Severity:** Medium–High — fine on seed data, degrades badly at scale
**Files:** `TripRepository.java`, `DriverProfileRepository.java`

**Symptom:**
Requesting a single page of trips or drivers fires one query for the page plus one extra `SELECT` per row — up to 41 extra SQL statements for a 20-row page.

**Root Cause:**
Paginated queries return parent rows without eagerly fetching lazy associations (`rider`, `driver`, `driver.user`). The `toResponse()` mapper accesses those associations inside a loop, triggering a fresh `SELECT` per row. Single-entity lookups already used the correct `join fetch` pattern; the list paths did not.

**Fix Applied:**
Added `@EntityGraph` annotations on all paginated repository methods, specifying exactly which associations to join-fetch in the page query. The count query stays separate so pagination totals remain correct. `FetchType.LAZY` left unchanged on entities to avoid over-fetching on other code paths.

```java
// Before (N+1)
Page<Trip> findAll(Pageable pageable);

// After (single JOIN query per page)
@EntityGraph(attributePaths = {"rider", "driver", "driver.user"})
Page<Trip> findAll(Pageable pageable);
```

**Verified:** Constant number of queries per page regardless of row count; response bodies and pagination totals unchanged.

---

### BUG-03 — Race Condition: Two Riders Can Be Matched to the Same Driver

**Severity:** High — data integrity; a driver assigned to two trips at once
**File:** `backend/src/main/java/com/credx/dispatchhub/service/TripService.java`

**Symptom:**
Under concurrent load, two different `REQUESTED` trips accepted at nearly the same moment by the same available driver can both succeed, leaving one `DriverProfile` assigned to two `ACCEPTED` trips simultaneously.

**Root Cause:**
`TripService.acceptTrip` performs a check-then-act on driver availability with no locking between the read and the write. Two concurrent transactions can both read `AVAILABLE` before either writes `ON_TRIP`. The `@Version` optimistic-lock column on `DriverProfile` was present but never exercised in this path.

**Fix Applied:**
Used pessimistic locking (`@Lock(LockModeType.PESSIMISTIC_WRITE)`) on a new `findByUserIdForUpdate` repository method. `acceptTrip` now acquires a row-level lock on the driver record before the availability check, so the second concurrent transaction blocks, re-reads `ON_TRIP`, and correctly throws `DriverUnavailableException` (409 Conflict). The same guard was added to the trip's own `REQUESTED -> ACCEPTED` transition.

**Verified:** Two concurrent accepts of the same driver return exactly one `200` and one `409`. Normal single-accept path unaffected.

---

### BUG-04 — IDOR: A Rider Can View or Cancel Another Rider's Trip

**Severity:** High — broken access control (Insecure Direct Object Reference)
**Files:** `TripService.java`, `TripController.java`, `SecurityConfig.java`

**Symptom:**
Any authenticated user can read any trip by id. The cancel path checks only trip state — not that the caller is a party to the trip. Rider A can fetch or cancel Rider B's trip.

**Root Cause:**
`SecurityConfig` maps `/api/trips/**` to `.authenticated()` only, delegating ownership checks to the service layer — but the service layer never enforces them. `getTripById` has no requester context at all. `cancelTrip` accepts a `requesterUserId` parameter but only checks trip state, never comparing it against the trip's rider or driver.

**Fix Applied:**
Added ownership verification to both `getTripById` and `cancelTrip` in `TripService`:
- ADMIN: may access any trip
- RIDER: may access only trips where they are the rider
- DRIVER: may access only trips assigned to them
- Anyone else: ForbiddenException (403 Forbidden)

Used the existing `GlobalExceptionHandler` so the unauthorized case returns the documented `403` shape.

**Verified:** Rider A gets `403` accessing Rider B's trip. Own trips still return `200`. Admin access unaffected. Assigned driver can still view/cancel their trip.

---

### BUG-05 — Fare Preview Is Not Live and Submit Errors Are Swallowed

**Severity:** Medium — UX correctness; misleading estimate + silent failure
**File:** `frontend/src/app/features/trips/request-ride/request-ride.component.ts`

**Symptom:**
1. The fare estimate is fetched once on page load and never updates when the form changes.
2. The submit `subscribe` has no error callback, so any backend rejection leaves `submitting()` stuck at `true` forever with no user feedback.

**Root Cause:**
`ngOnInit()` calls `estimateFare()` a single time — there is no subscription to `form.valueChanges`. The submit `subscribe` has only a success handler. `dropoffAddress` is not marked required in the form but the server enforces `@NotBlank`, so blank submissions are rejected invisibly.

**Fix Applied:**
1. Subscribed to `this.form.valueChanges` piped through `debounceTime(300)` + `switchMap` to re-request the estimate on every form change. Teardown via `takeUntilDestroyed(this.destroyRef)`.
2. Added an `error:` handler to the submit subscription that resets `submitting.set(false)` and sets a `submitError` signal shown in the template.
3. Added `Validators.required` to `dropoffAddress`, aligning client validation with the server's `@NotBlank` constraint.

**Verified:** Form edits update the preview after the debounce. Backend rejection shows an error message and re-enables submit. No subscription leaks after navigating away.

---

## ✨ What We Built — New Features

All 5 missing features were implemented end-to-end.

---

### FEATURE-01 — Nearby Available Drivers Query (Backend)

**Endpoint:** `GET /api/drivers/nearby?lat={lat}&lng={lng}&radiusKm={5}`
**Files:** `DriverService.java`, `DriverController.java`, `DriverProfileRepository.java`

**Previous state:** Service threw `UnsupportedOperationException` (501). Controller returned `ResponseEntity<Void> noContent()`.

> Depends on BUG-01 — this feature uses `GeoUtils.distanceKm`. BUG-01 was fixed first.

**What was built:**
- Implemented `findNearbyAvailableDrivers(lat, lng, radiusKm)` (`@Transactional(readOnly = true)`):
  - Loads all `AVAILABLE` drivers via `findAllAvailableForNearbySearch()` (already present in the repository)
  - Skips drivers with null `currentLat`/`currentLng`
  - Computes `GeoUtils.distanceKm` for each candidate; keeps those <= `radiusKm`
  - Sorts ascending by distance, caps to 20 results, maps with `toResponse`
- Updated `DriverController.findNearbyDrivers` to return `ResponseEntity<List<DriverProfileResponse>>`
- Added input validation (positive `radiusKm`, plausible lat/lng ranges)
- Fetch-joined query used to avoid the N+1 pattern from BUG-02

**Verified:** Only `AVAILABLE` drivers appear. Radius filtering works correctly. No more 501.

---

### FEATURE-02 — Driver Rating/Review Submission (Backend)

**Endpoint:** `POST /api/trips/{id}/review`
**File:** `ReviewService.java` (service implementation)

**Previous state:** Service threw `UnsupportedOperationException` (501). Controller, entity, repository, and unique constraint already existed.

**What was built:**
Implemented `ReviewService.submitReview(tripId, riderId, request)` (`@Transactional`):
1. Validates trip ownership and `COMPLETED` status (404 / 403 / 409 as appropriate)
2. Enforces one-review-per-trip — duplicate returns friendly `409` instead of a raw constraint error
3. Persists the `Review` entity (rating 1–5, optional comment)
4. Recomputes the driver's aggregate rating as an average over all reviews; updates `DriverProfile.rating`
5. Returns `ReviewResponse` — controller already returns `201 Created`

No controller changes needed.

**Verified:** First review succeeds with `201`. Second review for same trip returns `409`. Non-completed trip returns `409`. Wrong rating returns `400`.

---

### FEATURE-03 — Admin Force-Cancel Stuck Trip (Backend)

**Endpoint:** `POST /api/admin/trips/{id}/force-cancel`
**Files:** `TripService.java`, `AdminController.java`

**Previous state:** Controller threw `UnsupportedOperationException` (501). Controller class already had `@PreAuthorize("hasRole('ADMIN')")`.

**What was built:**
- Added `TripService.forceCancelTrip(tripId, adminId)` (`@Transactional`):
  - Loads trip (404 if absent)
  - Rejects already terminal trips with `InvalidTripStateException` (409)
  - Sets `status = CANCELLED`, `cancelledAt = now`, `cancellationReason = "Force-cancelled by admin"`
  - Appends a `CANCELLED` row to `TripStatusHistory` with an admin audit note
  - Releases the assigned driver: `ON_TRIP -> AVAILABLE`
  - Returns the updated `TripResponse`
- Updated `AdminController.forceCancelTrip` to call the service and return `ResponseEntity<TripResponse>`

**Verified:** Stuck trip cancels with `200`. Driver returns to `AVAILABLE`. History row present. Terminal trips return `409`. Non-admin gets `403`.

---

### FEATURE-04 — Driver Incoming Trip Request Page (Frontend)

**Route:** `/incoming-requests` (DRIVER only, already registered in `app.routes.ts`)
**File:** `frontend/src/app/features/drivers/incoming-request/incoming-request.component.ts`

**Previous state:** Static placeholder shell. Routed but fetched nothing.

**What was built:**
- Replaced the static shell with a live polling standalone component
- `requests`, `loading`, `error`, and driver availability state held as Angular Signals
- Polls `REQUESTED` trips every 5 seconds via `timer(0, 5000)` + `switchMap`; torn down with `takeUntilDestroyed`
- Availability gate: shows empty state and stops polling when driver is `OFFLINE`
- Each request renders as a Material card with pickup/dropoff, fare, and an Accept button
- Accept action: calls `tripService.acceptTrip(id)` and navigates to `/trips/{id}` on success; surfaces `409` as a visible error message (tied to BUG-03 backend fix)

**Verified:** Requests appear within one poll interval. Concurrent accept surfaces `409`. No subscription leaks after navigation.

---

### FEATURE-05 — Rider Trip History Page (Frontend)

**Route:** `/trip-history` (RIDER only, already registered in `app.routes.ts`)
**File:** `frontend/src/app/features/trips/trip-history/trip-history.component.ts`

**Previous state:** Placeholder shell ("Trip history is coming soon"). Backend `GET /api/trips/my` and `TripService.getMyTrips` already worked.

**What was built:**
- Replaced the placeholder with a real paginated standalone component modeled on `TripListComponent`
- Calls `tripService.getMyTrips(page, size, status)` on init and on paginator/filter changes
- `mat-table` with columns: date, pickup -> dropoff, status (`TripStatusChipComponent`), fare — each row links to `/trips/{id}`
- `mat-paginator` wired to `totalElements`, `page`, `size` from the API response
- Optional `mat-select` status filter that re-queries with the `status` param
- Loading spinner while in flight; friendly empty-state card when no trips

No backend or service changes required.

**Verified:** Trips render paginated. Pagination and filter work correctly. Empty state shown for riders with no trips. Clicking a row opens trip detail.

---

## 🚀 Enhancement Opportunities

Not required, but fair game for standing out:

- **Rate limiting** on `POST /api/trips` to prevent request spam
- **Real-time updates** via WebSocket/SSE instead of interval polling (TODO left in `TripDetailComponent`)
- **Geocoding integration** so "Request a ride" takes real addresses instead of placeholder coordinates
- **Driver earnings/payout view**
- **Surge pricing** based on real-time supply/demand instead of a static multiplier
- **Refresh tokens** instead of a single long-lived JWT
- **Integration/contract tests** for the trip state machine

---

## 🏆 Evaluation Criteria

- **Correctness** — do fixes actually fix the underlying bug, not just hide the symptom?
- **Code quality** — does code fit the existing architecture and conventions?
- **Completeness** — how many bugs and features were completed, and how well?
- **UI/UX judgment** — for frontend work, does it look and feel consistent with the rest of the app?
- **Testing/verification** — was the fix checked to actually work?
- **Communication** — clear commit messages and PR description of what changed and why

---
## 🐳 Running with Docker (Recommended)

The whole stack — Postgres, the Spring Boot API, and the Angular SPA behind
nginx — ships as prebuilt images on GHCR. No JDK, Maven, Node, or Postgres
needed on the host; only Docker.

```bash
mkdir dispatchhub && cd dispatchhub

# Fetch just these two files — no clone required
curl -O https://raw.githubusercontent.com/Tarakeshp07/CredXFinal/main/docker-compose.yml
curl -o .env https://raw.githubusercontent.com/Tarakeshp07/CredXFinal/main/.env.example

# Fill in the two required secrets:
#   DB_PASSWORD=<generate or set your own>
#   JWT_SECRET=<base64-encoded secret>
notepad .env

docker compose pull
docker compose up -d
```

Then open **http://localhost** and sign in with any seeded account (see [Demo Credentials](#-demo-credentials)).

The backend takes **25–45 seconds** to become healthy on first boot while Hibernate creates the schema and `DataLoader` seeds it. `docker compose ps` shows all three services `healthy` when ready.

### Verifying the Stack

Each step isolates one layer — a failure tells you exactly where to look:

```bash
docker compose exec db pg_isready -U dispatchhub -d dispatchhub        # database
docker compose exec backend curl -fsS localhost:8080/actuator/health    # API (8080 not published externally)
curl -fsS http://localhost/actuator/health                              # API through nginx
curl -fsS http://localhost/dashboard -o /dev/null -w '%{http_code}\n'  # SPA deep-link routing
```

If the second passes but the third fails, the problem is the nginx proxy, not the application.

### Updating and Rolling Back

```bash
docker compose pull && docker compose up -d   # update to latest images
TAG=<git-sha> docker compose up -d           # roll back to a specific build
docker compose down                           # stop, keep data
docker compose down -v                        # DESTROYS the database volume
```

> **Warning:** `-v` is not recoverable. With `ddl-auto: update` and no migration tool, that volume is the only copy of the data.

### Building and Publishing Images

```bash
# Access token from https://hub.docker.com/settings/security
export DOCKERHUB_TOKEN=<token>

./deploy.sh                  # build both, tag <git-sha> + latest, push
./deploy.sh --tag 0.1.0      # also tag a semver release
./deploy.sh --no-push        # build locally only
./deploy.sh --multi-arch     # amd64 + arm64 (slow: arm64 builds under emulation)
```

To build locally without publishing anything, use the build overlay:

```bash
docker compose -f docker-compose.yml -f docker-compose.build.yml build
docker compose -f docker-compose.yml -f docker-compose.build.yml up -d
```

> **One-time step after the first push:** new GHCR packages default to
> **private**, so `docker compose pull` on anyone else's machine fails with
> `denied` until each package is made public. That switch is manual and
> browser-only, at
> `https://github.com/users/rajaguru2004/packages/container/dispatchhub-backend/settings`
> (and `…/dispatchhub-frontend/settings`).
>
> Making the images public also makes the seeded demo credentials public — set
> `DISPATCHHUB_SEED_ENABLED=false` for anything internet-reachable.

---

## 💻 Running from Source

### Prerequisites

| Tool | Version |
|------|---------|
| Java JDK | 21+ |
| Maven | 3.9+ (or use your IDE's bundled Maven) |
| Node.js | 20+ |
| npm | 10+ |
| PostgreSQL | 15+ running locally (or via Docker) |
| Angular CLI | 20+ (`npm install -g @angular/cli`) — optional, `npx ng` also works |

### 1. Database Setup

Create the database and a role:

```sql
CREATE DATABASE dispatchhub;
CREATE USER dispatchhub WITH PASSWORD 'dispatchhub';
GRANT ALL PRIVILEGES ON DATABASE dispatchhub TO dispatchhub;
```

Apply the schema:
```bash
psql -U dispatchhub -d dispatchhub -f docs/DATABASE-SCHEMA.sql
```

(Optional) Load seed data directly via SQL instead of relying on the backend `DataLoader`:
```bash
psql -U dispatchhub -d dispatchhub -f seed-data/seed.sql
```

> **Note:** if you run the backend against an **empty** database, `DataLoader` seeds its own dev dataset automatically on first boot — you don't need to run both. Use `seed-data/seed.sql` if you want the exact dataset described in this repo's docs (it includes an ACCEPTED trip and a second historical COMPLETED trip that `DataLoader` doesn't create), or if you're loading data outside of the Spring Boot app entirely.

### 2. Environment Variables

Copy the example env file and adjust as needed:

```bash
cp backend/application-example.env backend/.env
```

| Variable | Description | Default |
|---|---|---|
| `DB_URL` | JDBC URL | `jdbc:postgresql://localhost:5432/dispatchhub` |
| `DB_USERNAME` | DB user | `dispatchhub` |
| `DB_PASSWORD` | DB password | `dispatchhub` |
| `JWT_SECRET` | Base64-encoded HMAC-SHA256 key | *(dev-only value in the example file)* |
| `JWT_EXPIRATION_MS` | Token lifetime in ms | `86400000` (24 h) |
| `JWT_ISSUER` | `iss` claim value | `dispatchhub-api` |
| `CORS_ALLOWED_ORIGINS` | Comma-separated allowed origins | `http://localhost:4200` |

`application.yml` reads all of these via `${VAR:default}` placeholders, so the app runs with sane defaults even without explicit configuration for local dev.

### 3. Start the Backend

```bash
cd backend
mvn spring-boot:run
```

The API starts on **http://localhost:8080**. Health check: `GET http://localhost:8080/actuator/health`

To build a jar:
```bash
mvn clean package
java -jar target/dispatchhub-0.1.0.jar
```

### 4. Start the Frontend

```bash
cd frontend
npm install
npm start
```

The app starts on **http://localhost:4200** and expects the backend at `http://localhost:8080/api` (see `src/environments/environment.ts`).

### 5. Running Locally (Full Stack)

1. Start PostgreSQL and create/seed the `dispatchhub` database (steps above)
2. `cd backend && mvn spring-boot:run` (leave running)
3. `cd frontend && npm install && npm start` (leave running)
4. Visit **http://localhost:4200**, register a new account or log in with a seeded user (see below)

---

## 🔑 Demo Credentials

| Role | Email | Password |
|------|-------|----------|
| **Admin** | `admin@dispatchhub.com` | `Admin123!` |
| **Driver** | `driver1@dispatchhub.com` | `Driver123!` |
| **Rider** | `rider1@dispatchhub.com` | `Rider123!` |

> All seeded users also accept `Password123!` (see `seed-data/seed.sql`).

---

## 📚 Additional Documentation

| Document | Description |
|---|---|
| [`docs/API-DOCUMENTATION.md`](docs/API-DOCUMENTATION.md) | Full REST API reference with request/response examples |
| [`docs/DATABASE-SCHEMA.sql`](docs/DATABASE-SCHEMA.sql) | PostgreSQL `CREATE TABLE` statements |
| [`docs/ER-DIAGRAM.md`](docs/ER-DIAGRAM.md) | Entity-relationship diagram |
| [`docs/FOLDER-STRUCTURE.md`](docs/FOLDER-STRUCTURE.md) | Annotated project folder tree |
| [`BUG-01-fare-distance-haversine.md`](BUG-01-fare-distance-haversine.md) | Detailed bug spec for the Haversine fix |
| [`BUG-02-n-plus-one-queries.md`](BUG-02-n-plus-one-queries.md) | Detailed bug spec for the N+1 query fix |
| [`BUG-03-accept-trip-race-condition.md`](BUG-03-accept-trip-race-condition.md) | Detailed bug spec for the race condition fix |
| [`BUG-04-trip-access-control.md`](BUG-04-trip-access-control.md) | Detailed bug spec for the IDOR fix |
| [`BUG-05-fare-preview-reactivity.md`](BUG-05-fare-preview-reactivity.md) | Detailed bug spec for the frontend reactivity fix |
| [`FEATURE-01-nearby-available-drivers.md`](FEATURE-01-nearby-available-drivers.md) | Feature spec for nearby driver search |
| [`FEATURE-02-driver-review-submission.md`](FEATURE-02-driver-review-submission.md) | Feature spec for review submission |
| [`FEATURE-03-admin-force-cancel-trip.md`](FEATURE-03-admin-force-cancel-trip.md) | Feature spec for admin force-cancel |
| [`FEATURE-04-driver-incoming-request-page.md`](FEATURE-04-driver-incoming-request-page.md) | Feature spec for driver request page |
| [`FEATURE-05-rider-trip-history-page.md`](FEATURE-05-rider-trip-history-page.md) | Feature spec for rider trip history |

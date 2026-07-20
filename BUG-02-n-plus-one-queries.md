# BUG-02 — List endpoints issue far more SQL queries than they should (N+1)

- **Severity:** Medium–High (performance; fine on seed data, degrades badly at scale)
- **Layer:** Backend
- **Type:** Performance / data-access (N+1 select)
- **Primary files:**
  - `backend/src/main/java/com/credx/dispatchhub/service/TripService.java` (`listTrips`, `listTripsForRider`, `listTripsForDriver`)
  - `backend/src/main/java/com/credx/dispatchhub/service/DriverService.java` (`listDrivers`)
  - `backend/src/main/java/com/credx/dispatchhub/repository/TripRepository.java`
  - `backend/src/main/java/com/credx/dispatchhub/repository/DriverProfileRepository.java`

---

## Symptom

Requesting a single page of trips (`GET /api/trips`) or drivers
(`GET /api/drivers`) fires one query for the page plus **one extra `SELECT` per
row** (and, for trips, more than one per row). With `spring.jpa.show-sql=true`
enabled, a 20-row page produces dozens of statements.

## Root cause

The page queries used by these endpoints do **not** eagerly fetch the lazy
associations that the response mapper then touches:

- `TripRepository.findAll(Pageable)` / `findByStatus` / `findByRiderId*` /
  `findByDriverId` return `Trip` rows without joining `rider` or `driver`.
  `TripService.toResponse()` then calls `trip.getRider()`, `trip.getDriver()`,
  and `driver.getUser()` — each a `FetchType.LAZY` association — triggering a
  fresh `SELECT` per row. The code comments in `TripService.listTrips` and in
  `TripRepository.findAll` explicitly acknowledge this ("up to 41 additional
  SELECTs" for a 20-row page: 1 rider + 1 driver's user per row).
- `DriverService.listDrivers` has the same shape: the page query does not join
  `DriverProfile.user`, but `toResponse()` calls `driver.getUser()` per row.

Note there is already a precedent for the fix in the codebase: single-entity
lookups use `@Query ... join fetch` (`TripRepository.findByIdWithRiderAndDriver`,
`DriverProfileRepository.findByIdWithUser`). The list paths just don't use the
same technique.

## Defining terms

- **N+1 select problem** — one query to load N parent rows, then N additional
  queries to load a lazily-associated field for each row.
- **`FetchType.LAZY`** — the association is not loaded until first accessed;
  accessing it inside a loop is what generates the extra queries.
- **`join fetch` (JPQL)** — instructs JPA/Hibernate to load the association in
  the same SQL statement as the parent.
- **`@EntityGraph`** — a Spring Data annotation that declares which
  associations to fetch eagerly for a given repository method, works with
  derived queries and `Pageable`.

## Approach to fix (implementable directly)

Make the paginated queries fetch their associations in one round trip. Choose
**one** consistent technique per repository:

**Option A — `@EntityGraph` (cleanest with `Pageable` + derived queries):**
- On `TripRepository` list methods (`findAll`, `findByStatus`,
  `findByRiderId`, `findByRiderIdAndStatus`, `findByDriverId`) add
  `@EntityGraph(attributePaths = {"rider", "driver", "driver.user"})`.
- On `DriverProfileRepository.findByStatus(..., Pageable)` and the paginated
  `findAll` path used by `listDrivers`, add
  `@EntityGraph(attributePaths = {"user"})`.
- `@EntityGraph` composes correctly with pagination (count query stays separate,
  so the page total remains right).

**Option B — explicit `join fetch` JPQL** mirroring
`findByIdWithRiderAndDriver`. If you go this route with `Pageable`, provide a
matching `countQuery` so total counts stay correct, and be aware that fetching a
`@OneToMany` collection together with pagination causes in-memory paging — here
the associations are `@ManyToOne` / `@OneToOne`, so this is safe.

Do **not** switch the entities to `FetchType.EAGER` globally — that would
over-fetch on every code path, not just these lists.

Keep method names/signatures stable so `TripService` / `DriverService` need no
changes (annotation-only edits on the repository interfaces).

## Verification

- Enable `spring.jpa.show-sql=true` (or Hibernate statistics) and hit
  `GET /api/trips?size=20` and `GET /api/drivers?size=20`.
- Before: ~1 + (rows × N) statements. After: a small constant number
  (the page query + its count query), independent of row count.
- Confirm response bodies are byte-for-byte unchanged and pagination totals
  (`totalElements`, `totalPages`, `last`) are still correct.

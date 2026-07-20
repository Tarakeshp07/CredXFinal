# FEATURE-01 — "Nearby available drivers" query (Backend)

- **Type:** Missing feature (stub throws `UnsupportedOperationException` → `501`)
- **Layer:** Backend
- **Endpoint:** `GET /api/drivers/nearby?lat={}&lng={}&radiusKm={5}`
- **Primary files:**
  - `backend/src/main/java/com/credx/dispatchhub/service/DriverService.java` (`findNearbyAvailableDrivers` — stub)
  - `backend/src/main/java/com/credx/dispatchhub/controller/DriverController.java` (`findNearbyDrivers` — currently returns `noContent`, TODO)
  - `backend/src/main/java/com/credx/dispatchhub/repository/DriverProfileRepository.java` (`findAllAvailableForNearbySearch` — already present, unused)
  - `backend/src/main/java/com/credx/dispatchhub/util/GeoUtils.java` (`distanceKm`)

---

## Current state

- `DriverService.findNearbyAvailableDrivers(lat, lng, radiusKm)` throws
  `UnsupportedOperationException("Nearby driver search is not implemented yet")`.
- `DriverController.findNearbyDrivers` calls the service and returns
  `ResponseEntity<Void>` `noContent()` — it does **not** return the driver list
  and its return type must change once implemented.
- `DriverProfileRepository.findAllAvailableForNearbySearch()` already exists and
  returns all `AVAILABLE` drivers — a ready starting point.

> ⚠️ **Depends on `BUG-01`.** This feature uses `GeoUtils.distanceKm`, which is
> currently broken (degrees vs radians). Fix `BUG-01-fare-distance-haversine.md`
> first, or the radius filtering will be wrong.

## Goal

Given a rider's `lat`/`lng` and a `radiusKm` (default 5), return the `AVAILABLE`
drivers within that radius, closest first, as a list of `DriverProfileResponse`.

## Defining terms

- **Bounding-box pre-filter** — cheap coarse filter on `currentLat`/`currentLng`
  using a lat/lng delta derived from `radiusKm`, before the exact distance math.
  `1° latitude ≈ 111 km`; `1° longitude ≈ 111 × cos(latitude) km`.
- **Haversine distance** — exact great-circle distance for the precise
  in/out-of-radius decision and for sorting (`GeoUtils.distanceKm`).
- **`DriverStatus.AVAILABLE`** — only online, unassigned drivers are candidates.
- **`DriverProfileResponse`** — existing response DTO; reuse the private
  `toResponse` mapper in `DriverService`.

## Approach (implementable directly)

1. **Service — implement `findNearbyAvailableDrivers`:**
   - Load candidates via `driverProfileRepository.findAllAvailableForNearbySearch()`
     (or add a bounding-box query for scale — see step 4).
   - Skip drivers with `null` `currentLat`/`currentLng`.
   - For each, compute `GeoUtils.distanceKm(lat, lng, currentLat, currentLng)`.
   - Keep those `<= radiusKm`, sort ascending by distance, cap the result to a
     reasonable size (e.g. 20), map with `toResponse`.
   - Annotate `@Transactional(readOnly = true)`.
2. **Controller — fix `findNearbyDrivers`:**
   - Change the return type to
     `ResponseEntity<List<DriverProfileResponse>>` and return
     `ResponseEntity.ok(driverService.findNearbyAvailableDrivers(lat, lng, radiusKm))`.
   - Remove the `noContent()` placeholder and the stub TODO.
   - Add input validation (e.g. `radiusKm > 0`, plausible lat/lng ranges).
3. **N+1 awareness:** `toResponse` touches `driver.getUser()`. If the candidate
   query doesn't `join fetch` the user, this repeats `BUG-02`'s N+1 pattern —
   prefer a fetch-joined query for the candidate set.
4. **Optional scale-up:** replace the "load all available" query with a
   bounding-box `@Query` on `currentLat`/`currentLng`, then haversine-filter the
   smaller set (the repository's existing TODO comment describes exactly this).

## Verification

- `GET /api/drivers/nearby?lat=37.7749&lng=-122.4194&radiusKm=5` returns a
  JSON array of drivers, sorted nearest-first, all with `status=AVAILABLE`.
- A driver just outside the radius is excluded; widening `radiusKm` includes it.
- `OFFLINE` / `ON_TRIP` drivers never appear.
- No `501`; response shape matches `DriverProfileResponse`.

# FEATURE-01 Implementation — Nearby Available Drivers

**Endpoint:** `GET /api/drivers/nearby?lat={}&lng={}&radiusKm={5}`
**Status before:** `501 Not Implemented` (service stub threw `UnsupportedOperationException`)
**Status after:** `200 OK` with a nearest-first JSON array of `DriverProfileResponse`

Files changed:

| File | Change |
|---|---|
| `repository/DriverProfileRepository.java` | Added bounding-box query; added `join fetch` to the existing available-drivers query |
| `service/DriverService.java` | Implemented `findNearbyAvailableDrivers` + input validation |
| `controller/DriverController.java` | Return type changed to `List<DriverProfileResponse>`, removed `noContent()` stub |

`util/GeoUtils.java` needed no change — BUG-01 (degrees vs radians) was already fixed in commit `c127983`, so `distanceKm` returns correct kilometres.

---

## 1. Repository — bounding-box pre-filter

### Problem

The only candidate query loaded **every** `AVAILABLE` driver in the system and had no `join fetch`, so:

- a 500-driver roster meant 500 rows shipped to the JVM to answer a 5 km question, and
- mapping each row to a DTO touched `driver.getUser()`, which is `FetchType.LAZY` — one extra `SELECT` per driver. That is exactly the N+1 pattern documented in BUG-02.

### Fix

Two things: fetch-join the existing query, and add a real bounding-box query.

```java
@Query("select d from DriverProfile d join fetch d.user "
        + "where d.status = com.credx.dispatchhub.enums.DriverStatus.AVAILABLE")
List<DriverProfile> findAllAvailableForNearbySearch();

/**
 * Bounding-box pre-filter for nearby-driver search. Cheap coarse pass on
 * indexed lat/lng columns; the caller still applies an exact haversine
 * check (see GeoUtils#distanceKm) to trim the box corners.
 *
 * <p>{@code join fetch d.user} keeps the response mapping from firing one
 * extra SELECT per candidate (the N+1 pattern of BUG-02).
 */
@Query("select d from DriverProfile d join fetch d.user "
        + "where d.status = com.credx.dispatchhub.enums.DriverStatus.AVAILABLE "
        + "and d.currentLat is not null and d.currentLng is not null "
        + "and d.currentLat between :minLat and :maxLat "
        + "and d.currentLng between :minLng and :maxLng")
List<DriverProfile> findAvailableWithinBoundingBox(@Param("minLat") double minLat,
                                                   @Param("maxLat") double maxLat,
                                                   @Param("minLng") double minLng,
                                                   @Param("maxLng") double maxLng);
```

Why a bounding box rather than haversine in SQL: haversine in a `WHERE` clause is not sargable — the DB cannot use an index on it and must evaluate trig for every row. `BETWEEN` on two plain columns is. So the DB does the cheap coarse cut, and Java does the exact cut on the small survivor set.

Three filters live in the query, deliberately:

- `status = AVAILABLE` — `OFFLINE` / `ON_TRIP` drivers can never reach the result set.
- `currentLat/currentLng is not null` — a driver who never reported a location is not "nearby" anything, and would NPE on unboxing.
- the two `between` clauses — the box.

---

## 2. Service — the search itself

### Constants

```java
private static final int MAX_NEARBY_RESULTS = 20;
private static final double MAX_RADIUS_KM = 100.0;
private static final double KM_PER_DEGREE_LAT = 111.0;
/** Floor on km-per-degree-longitude so a near-pole search can't blow up the box. */
private static final double MIN_KM_PER_DEGREE_LNG = 1.0;
```

### The method

```java
@Transactional(readOnly = true)
public List<DriverProfileResponse> findNearbyAvailableDrivers(double lat, double lng, double radiusKm) {
    validateSearchArgs(lat, lng, radiusKm);

    double latDelta = radiusKm / KM_PER_DEGREE_LAT;
    // Longitude degrees shrink toward the poles; clamp cos() so a near-pole
    // search widens the box instead of dividing by ~0.
    double lngKmPerDegree = Math.max(KM_PER_DEGREE_LAT * Math.cos(Math.toRadians(lat)), MIN_KM_PER_DEGREE_LNG);
    double lngDelta = radiusKm / lngKmPerDegree;

    List<DriverProfile> candidates = driverProfileRepository.findAvailableWithinBoundingBox(
            lat - latDelta, lat + latDelta, lng - lngDelta, lng + lngDelta);

    return candidates.stream()
            .filter(d -> d.getCurrentLat() != null && d.getCurrentLng() != null)
            .map(d -> Map.entry(d, GeoUtils.distanceKm(lat, lng, d.getCurrentLat(), d.getCurrentLng())))
            .filter(e -> e.getValue() <= radiusKm)
            .sorted(Map.Entry.comparingByValue())
            .limit(MAX_NEARBY_RESULTS)
            .map(e -> toResponse(e.getKey()))
            .toList();
}
```

Walking it:

**Box maths.** `1° latitude ≈ 111 km` everywhere, so `latDelta = radiusKm / 111`. Longitude is the tricky one: meridians converge at the poles, so `1° longitude ≈ 111 × cos(latitude) km`. At the equator that is 111 km; at 60° N it is ~55.5 km, so the same 5 km radius needs roughly twice the longitude delta. `Math.cos` takes radians, hence `Math.toRadians(lat)`.

**The clamp.** At latitude 89.9999° `cos` approaches 0 and `radiusKm / (111 × cos)` explodes toward infinity, producing a nonsense box. `Math.max(..., MIN_KM_PER_DEGREE_LNG)` floors the divisor at 1 km/degree, which caps `lngDelta` and makes a polar search degrade into "scan a wide longitude span" — over-inclusive, never wrong, because the haversine pass still rejects anything outside the true radius.

**Compute distance once per driver.** The `Map.entry(driver, distance)` pairing exists so `distanceKm` is called exactly once per candidate. Sorting with a naive `Comparator.comparingDouble(d -> distanceKm(...))` would re-run the trig on every comparison — O(n log n) haversine calls instead of O(n).

**`<= radiusKm`, not `<`.** A driver exactly on the radius boundary is inside it.

**`sorted` then `limit`.** Order matters: sort the full filtered set, then take 20. Limiting first would return an arbitrary 20 and then order those, which is not "the 20 nearest".

**`@Transactional(readOnly = true)`.** The stub had no transaction at all. `readOnly` lets the JPA provider skip dirty-checking and flush on this path, and it holds one connection open for the single query rather than per-statement.

### Correctness note: box ⊃ circle

The bounding box is a square that circumscribes the search circle, so its corners extend past `radiusKm` by up to `√2 ×` at 45° bearings. That is intentional and safe:

- **No false negatives** — every point inside the circle is inside the square, so the DB pass can't drop a valid driver.
- **False positives are removed** — the corner drivers survive the SQL pass but fail `e.getValue() <= radiusKm`.

The box is a performance filter. The haversine is the correctness filter.

### Validation

```java
private void validateSearchArgs(double lat, double lng, double radiusKm) {
    if (Double.isNaN(lat) || lat < -90 || lat > 90) {
        throw new IllegalArgumentException("lat must be between -90 and 90");
    }
    if (Double.isNaN(lng) || lng < -180 || lng > 180) {
        throw new IllegalArgumentException("lng must be between -180 and 180");
    }
    if (Double.isNaN(radiusKm) || radiusKm <= 0 || radiusKm > MAX_RADIUS_KM) {
        throw new IllegalArgumentException("radiusKm must be greater than 0 and at most " + MAX_RADIUS_KM);
    }
}
```

`GlobalExceptionHandler` already maps `IllegalArgumentException` to `400 Bad Request`, so no new handler was needed:

```java
@ExceptionHandler(IllegalArgumentException.class)
public ResponseEntity<ErrorResponse> handleIllegalArgument(IllegalArgumentException ex, HttpServletRequest request) {
    return build(HttpStatus.BAD_REQUEST, ex.getMessage(), request, null);
}
```

The `MAX_RADIUS_KM = 100` ceiling matters: without it, `radiusKm=20000` produces a box covering the planet and the endpoint becomes a full-table scan that any unauthenticated caller can trigger. The `isNaN` checks matter because every comparison against `NaN` is false — `NaN` would slip past bare range checks and then poison the box maths.

---

## 3. Controller — return the list

### Before

```java
@GetMapping("/nearby")
public ResponseEntity<Void> findNearbyDrivers(
        @RequestParam double lat,
        @RequestParam double lng,
        @RequestParam(defaultValue = "5") double radiusKm) {
    driverService.findNearbyAvailableDrivers(lat, lng, radiusKm);
    return ResponseEntity.noContent().build();
}
```

The result was computed and thrown away; `ResponseEntity<Void>` could not carry it.

### After

```java
/**
 * Nearby AVAILABLE drivers for the rider-facing ride-request flow
 * (e.g. "3 drivers nearby" before requesting). Nearest first.
 */
@GetMapping("/nearby")
public ResponseEntity<List<DriverProfileResponse>> findNearbyDrivers(
        @RequestParam double lat,
        @RequestParam double lng,
        @RequestParam(defaultValue = "5") double radiusKm) {
    return ResponseEntity.ok(driverService.findNearbyAvailableDrivers(lat, lng, radiusKm));
}
```

Plus `import java.util.List;`. `radiusKm` keeps its `defaultValue = "5"`, so the documented default behaviour is unchanged.

Validation stayed in the service rather than moving to bean-validation annotations on the params: it's a cross-field rule (the radius ceiling interacts with the latitude clamp), and keeping it in the service means any future caller — the dispatch matcher, a scheduled job — gets the same guarantees without re-declaring annotations.

---

## 4. Query count

| | Queries |
|---|---|
| Before (had the stub worked, no fetch join) | 1 + N (one per driver's user) |
| After | 1 |

Independent of result size, because `join fetch d.user` populates the `user` association in the same statement that returns the driver rows — so `toResponse`'s `driver.getUser().getFullName()` reads an already-hydrated object instead of triggering a lazy load.

---

## 5. Verification

Against the acceptance criteria in `FEATURE-01-nearby-available-drivers.md`:

| Criterion | How it's met |
|---|---|
| Returns JSON array, nearest first | `sorted(Map.Entry.comparingByValue())` on haversine distance, mapped through `toResponse` |
| Driver just outside radius excluded; widening includes it | `filter(e -> e.getValue() <= radiusKm)` against exact haversine |
| `OFFLINE` / `ON_TRIP` never appear | `status = AVAILABLE` in the JPQL `where` |
| No 501 | Stub `throw` replaced by a real implementation |
| Shape matches `DriverProfileResponse` | Reuses the existing private `toResponse` mapper unchanged |

Manual checks worth running once the app is up:

```bash
# baseline — expect a sorted array
curl "localhost:8080/api/drivers/nearby?lat=37.7749&lng=-122.4194&radiusKm=5"

# boundary — a driver at ~6 km is absent here, present below
curl "localhost:8080/api/drivers/nearby?lat=37.7749&lng=-122.4194&radiusKm=5"
curl "localhost:8080/api/drivers/nearby?lat=37.7749&lng=-122.4194&radiusKm=10"

# validation — all 400
curl "localhost:8080/api/drivers/nearby?lat=37.7749&lng=-122.4194&radiusKm=0"
curl "localhost:8080/api/drivers/nearby?lat=999&lng=-122.4194"
```

**Not yet run:** the project has no `mvnw` wrapper and neither `mvn` nor `gradle` is on this machine's `PATH`, so the changes above are **not compiled or tested**. Build and exercise the endpoints before trusting them.

---

## 6. Follow-ups not taken

- **Composite index on `(status, current_lat, current_lng)`** — the bounding-box query is written to be sargable, but without an index the DB still scans. Worth adding as a migration when the roster grows.
- **PostGIS `ST_DWithin`** — the repository's original TODO mentioned it. It would replace the box + Java haversine with a single indexed spatial predicate, at the cost of an extension dependency.
- **Auth on the endpoint** — `/api/drivers/nearby` carries no `@PreAuthorize`, matching the other public read endpoints on this controller. It does expose driver names, plates, and live coordinates to any caller who can reach it, which is worth a deliberate decision rather than an inherited default.

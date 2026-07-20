# FIX BUG-01 — Haversine fed degrees instead of radians

- **Status:** Fixed
- **Files changed:**
  - `backend/src/main/java/com/credx/dispatchhub/util/GeoUtils.java` (the fix)
  - `backend/src/test/java/com/credx/dispatchhub/util/GeoUtilsTest.java` (new regression tests)
- **Callers touched:** none. Method signature unchanged, so `FareEstimationService`
  and `TripService` pick up the correction for free.

---

## 1. What was broken

`GeoUtils.distanceKm` implemented the haversine great-circle formula but passed
**raw degrees** into `Math.sin` / `Math.cos` / `Math.atan2`. Java trig functions
take **radians**.

```java
// BEFORE — GeoUtils.java
public static double distanceKm(double lat1, double lng1, double lat2, double lng2) {
    double latDistance = lat2 - lat1;          // degrees
    double lngDistance = lng2 - lng1;          // degrees

    double a = Math.sin(latDistance / 2) * Math.sin(latDistance / 2)
            + Math.cos(lat1) * Math.cos(lat2)  // lat1/lat2 in degrees -> wrong
            * Math.sin(lngDistance / 2) * Math.sin(lngDistance / 2);
    double c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));

    return EARTH_RADIUS_KM * c;
}
```

Three separate places consumed degrees where radians were required:

| Expression | Needed | Got |
|---|---|---|
| `Math.sin(latDistance / 2)` | radians | degrees |
| `Math.sin(lngDistance / 2)` | radians | degrees |
| `Math.cos(lat1)`, `Math.cos(lat2)` | radians | degrees |

## 2. The fix

Convert to radians before any trig call. Deltas are converted **after**
subtraction (equivalent to converting first — conversion is linear), and the two
latitudes get their own radian locals so the parameters are never mutated.

```java
// AFTER — GeoUtils.java
/**
 * Great-circle distance between two lat/lng points, in kilometers.
 *
 * <p>Coordinates are supplied in degrees; {@link Math} trig functions operate
 * in radians, so every value is converted before it reaches a trig call.
 */
public static double distanceKm(double lat1, double lng1, double lat2, double lng2) {
    double latDistance = Math.toRadians(lat2 - lat1);
    double lngDistance = Math.toRadians(lng2 - lng1);

    double lat1Rad = Math.toRadians(lat1);
    double lat2Rad = Math.toRadians(lat2);

    double a = Math.sin(latDistance / 2) * Math.sin(latDistance / 2)
            + Math.cos(lat1Rad) * Math.cos(lat2Rad)
            * Math.sin(lngDistance / 2) * Math.sin(lngDistance / 2);
    double c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));

    return EARTH_RADIUS_KM * c;
}
```

Diff summary — four lines, one file:

```diff
-        double latDistance = lat2 - lat1;
-        double lngDistance = lng2 - lng1;
+        double latDistance = Math.toRadians(lat2 - lat1);
+        double lngDistance = Math.toRadians(lng2 - lng1);
+
+        double lat1Rad = Math.toRadians(lat1);
+        double lat2Rad = Math.toRadians(lat2);

         double a = Math.sin(latDistance / 2) * Math.sin(latDistance / 2)
-                + Math.cos(lat1) * Math.cos(lat2)
+                + Math.cos(lat1Rad) * Math.cos(lat2Rad)
                 * Math.sin(lngDistance / 2) * Math.sin(lngDistance / 2);
```

`EARTH_RADIUS_KM = 6371.0` was already correct and is unchanged.

## 3. Correction to the bug report

**The original `BUG-01` describes the symptom backwards.** The root-cause
diagnosis (degrees vs radians) and the prescribed fix were right, but two claims
in the report do not hold. Measured against the fixed implementation:

> "Distances for real city trips come out **far too small**"

They came out far too **large**. SF → Oakland returned **959.49 km** instead of
13.44 km.

> "The error is small for tiny deltas […] and grows badly as the coordinate
> deltas increase"

The opposite. For short trips the error is a **constant 57.2958× overstatement**
— exactly `180/π`, the missing conversion factor. Measured:

```
dlat=0.001 deg  fixed=   0.1112 km  buggy=   6.3710 km  ratio=57.2958
dlat=0.010 deg  fixed=   1.1119 km  buggy=  63.7100 km  ratio=57.2958
dlat=0.100 deg  fixed=  11.1195 km  buggy= 637.1000 km  ratio=57.2958
dlat=0.500 deg  fixed=  55.5975 km  buggy=3185.5000 km  ratio=57.2958
```

For very long trips the ratio actually *shrinks* toward 1, because the
degrees-as-radians inputs wrap past a full period and the formula saturates
against the Earth's circumference. LAX → JFK was only 1.15× off (4582 km vs the
correct 3974 km) — the least-wrong case, not the worst.

So the real behavior was: **every trip inflated ~57×, with the distortion becoming
erratic rather than worse on long trips.** The practical consequence is the same
— all fare math was wrong — but anyone hunting this by looking for "too small"
distances would have been searching in the wrong direction.

One thing that did *not* happen: I scanned all 20,475,625 lat/lng combinations on
a 1°×15° grid and the buggy version produced **zero NaN** results. The
`Math.cos(lat1) * Math.cos(lat2)` term can go negative with degree inputs, which
could in principle drive `a` negative and make `Math.sqrt(a)` return NaN, but no
valid coordinate pair actually triggers it. There was no crash risk — only silently
wrong numbers.

## 4. Money impact

Using the configured rates from `application.yml` (`base-fare: 2.50`,
`per-km-rate: 1.20`, `per-minute-rate: 0.25`, `surge-multiplier: 1.0`) and the
`ASSUMED_AVERAGE_SPEED_KMH = 30.0` in `FareEstimationService`:

| Trip | Distance (fixed) | Fare (fixed) | Distance (buggy) | Fare (buggy) |
|---|---|---|---|---|
| SF → Oakland | 13.44 km | **$25.34** | 959.49 km | $1,633.64 |
| SF → 47 km regional | 47.27 km | **$82.86** | 2,708.31 km | $4,606.63 |

Both the per-km and per-minute components were affected, because
`FareEstimationService` derives duration from distance:

```java
double distanceKm = GeoUtils.distanceKm(pickupLat, pickupLng, dropoffLat, dropoffLng);
double durationMinutes = (distanceKm / ASSUMED_AVERAGE_SPEED_KMH) * 60.0;
```

A wrong `distanceKm` propagates into `durationMinutes`, so the error hit the fare
twice. `TripService.requestTrip()` repeats the same computation and persists the
result to `Trip.distanceKm` / `Trip.fareEstimate`, so bad values were also written
to the DB.

**Existing rows are not corrected by this fix.** Any `Trip` persisted before this
change still carries an inflated `distanceKm` and `fareEstimate`. Seeded rows from
`DataLoader` are hardcoded (13.2, 3.1, 4.6, 6.8 km) and are fine, but any trip
created by the running app is not. A backfill is out of scope for this bug and
should be tracked separately if the environment has real data.

## 5. Verification

### 5.1 Regression tests

Added `backend/src/test/java/com/credx/dispatchhub/util/GeoUtilsTest.java`. The
key test is the one that would still fail if someone converted only the deltas and
forgot the two latitudes — a partial fix that passes a naive north-south check:

```java
@Test
@DisplayName("one degree of longitude shrinks with cos(latitude)")
void oneDegreeOfLongitudeShrinksWithLatitude() {
    // At the equator a degree of longitude is a full 111.19 km...
    assertThat(GeoUtils.distanceKm(0.0, 0.0, 0.0, 1.0)).isCloseTo(ONE_DEGREE_KM, TIGHT);

    // ...but at 60 deg N it is cos(60) = 0.5 of that. This only holds if
    // lat1/lat2 actually reach Math.cos as radians, so this case catches a
    // partial fix that converts the deltas but forgets the two latitudes.
    assertThat(GeoUtils.distanceKm(60.0, 0.0, 60.0, 1.0))
            .isCloseTo(ONE_DEGREE_KM / 2.0, TIGHT);
}
```

Full coverage: identical points, one degree of latitude (analytic 111.19 km),
longitude shrinking by `cos(lat)`, the documented SF → Oakland trip, LAX → JFK,
monotonic growth across 1 km / 13 km / 47 km, symmetry, and antipodal points
(20,015 km = `π × 6371`).

### 5.2 Measured results

```
identical points                       actual=      0.0000  expected=      0.0000  PASS
1 deg latitude                         actual=    111.1949  expected=    111.1900  PASS
1 deg latitude @ 37N                   actual=    111.1949  expected=    111.1900  PASS
1 deg longitude @ equator              actual=    111.1949  expected=    111.1900  PASS
1 deg longitude @ 60N (cos 60 = 0.5)   actual=     55.5969  expected=     55.5950  PASS
SF -> Oakland                          actual=     13.4381  expected=     13.5000  PASS
1 km hop                               actual=      1.0008  expected=      1.0000  PASS
47 km regional                         actual=     47.2690  expected=     47.2000  PASS
LAX -> JFK                             actual=   3974.3362  expected=   3975.0000  PASS
antipodal                              actual=  20015.0868  expected=  20015.0000  PASS
symmetry (fwd - bwd)                   actual=      0.0000  expected=      0.0000  PASS
```

SF → Oakland lands at **13.44 km**, matching the `13.2 km` sample in
`docs/API-DOCUMENTATION.md` (the doc's figure is a hand-rounded road-ish estimate;
13.44 km is the exact great-circle value between those two coordinates).

### 5.3 How this was run — caveat

**The JUnit suite has not been executed.** This machine has no `mvn` on `PATH`,
no Maven wrapper in `backend/`, and no JDK 21 — only a JRE plus the JDK 17 bundled
with Android Studio at `/opt/android-studio/jbr`. The numbers above come from
compiling the real `GeoUtils.java` with that JDK 17 and running a standalone
harness against it, which exercises the identical code path but does not prove the
JUnit file compiles or that Maven is green.

To actually run the tests once Maven and a JDK 21 are available:

```bash
cd backend
mvn -Dtest=GeoUtilsTest test
```

### 5.4 Manual API check

```bash
curl -X POST http://localhost:8080/api/trips/estimate-fare \
  -H 'Content-Type: application/json' \
  -H "Authorization: Bearer $TOKEN" \
  -d '{"pickupLat":37.7749,"pickupLng":-122.4194,"dropoffLat":37.8044,"dropoffLng":-122.2711}'
```

Expected: `distanceKm` ≈ 13.44, `estimatedDurationMinutes` ≈ 26.88,
`estimatedFare` ≈ 25.34. Before the fix this returned ≈ 959 km and ≈ $1633.

## 6. Why this class of bug survives review

The formula is *textually* correct — every term of haversine is present and in the
right place. The defect is entirely in the units of the inputs, which Java's type
system cannot express: `double` degrees and `double` radians are the same type.
The pre-fix code reads as correct to anyone checking the formula's shape rather
than its units.

The mitigation now in place is the `cos(latitude)` test in §5.1: it fails loudly
for a degrees-in-radians-out mistake in a way a simple north-south distance check
does not, because a north-south trip never exercises the `Math.cos(lat)` term.

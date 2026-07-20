# BUG-01 — Fare estimates are wrong for anything but very short trips

- **Severity:** High (incorrect money math on every trip)
- **Layer:** Backend
- **Type:** Correctness / algorithm bug
- **Primary file:** `backend/src/main/java/com/credx/dispatchhub/util/GeoUtils.java`
- **Affected callers:** `FareEstimationService.estimate()` / `calculateFare()`, `TripService.requestTrip()` (both compute distance → fare), and (once implemented) nearby-driver search.

---

## Symptom

The fare preview and the persisted `fareEstimate` / `distanceKm` look roughly
plausible for a trip of a couple of kilometers, but become increasingly
nonsensical the longer the trip gets. Distances for real city trips come out
far too small (or otherwise distorted), so the per-km and per-minute components
of the fare are wrong.

## Root cause

`GeoUtils.distanceKm` implements the haversine great-circle formula but **feeds
raw degrees into the trigonometric functions instead of radians**. `Math.sin`,
`Math.cos`, and `Math.atan2` in Java all expect **radians**.

```java
// GeoUtils.java (current)
double latDistance = lat2 - lat1;          // still in degrees
double lngDistance = lng2 - lng1;          // still in degrees

double a = Math.sin(latDistance / 2) * Math.sin(latDistance / 2)
        + Math.cos(lat1) * Math.cos(lat2)  // lat1/lat2 in degrees -> wrong
        * Math.sin(lngDistance / 2) * Math.sin(lngDistance / 2);
double c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
return EARTH_RADIUS_KM * c;
```

Because the inputs are never converted, the whole formula is evaluated on the
wrong scale. The error is small for tiny deltas (near the origin `sin(x) ≈ x`
whether `x` is degrees or radians *feels* close for very short hops) and grows
badly as the coordinate deltas increase — exactly the "fine for 2 km, garbage
for a long trip" behavior described.

## Defining terms

- **Haversine formula** — standard formula for the great-circle distance
  between two latitude/longitude points on a sphere.
- **Radians vs degrees** — Java `Math` trig functions operate in radians;
  `radians = degrees × π / 180`. Latitude/longitude are supplied in degrees.
- **`EARTH_RADIUS_KM = 6371.0`** — mean Earth radius; correct and unchanged.

## Approach to fix (implementable directly)

Convert every latitude/longitude value from degrees to radians **before** using
it in a trig function. Two equivalent ways:

1. Convert the two latitudes and the two deltas with `Math.toRadians(...)`
   inside `distanceKm`, then apply the existing formula. Concretely:
   - `lat1 = Math.toRadians(lat1)` and `lat2 = Math.toRadians(lat2)`
   - `latDistance = Math.toRadians(lat2Deg - lat1Deg)`
   - `lngDistance = Math.toRadians(lng2Deg - lng1Deg)`
   - keep the rest of the body identical.
2. Or add a small private `toRadians` helper if you prefer not to mutate the
   parameters.

Keep the method signature `distanceKm(double lat1, double lng1, double lat2,
double lng2)` and return type unchanged so no callers need touching. This is a
pure, self-contained fix in one file.

## Verification

- Unit-check a known pair, e.g. San Francisco `(37.7749, -122.4194)` →
  Oakland Jack London Sq `(37.8044, -122.2711)` should be **~13 km** (matches
  the `18.40 / 13.2 km` example in `docs/API-DOCUMENTATION.md`), not a fraction
  of a km.
- Call `POST /api/trips/estimate-fare` with the doc's sample coordinates and
  confirm `distanceKm` ≈ 13.2 and `estimatedFare` is in the documented range.
- Confirm a ~1 km trip and a ~50 km trip both scale sensibly.

package com.credx.dispatchhub.trip;

import com.credx.dispatchhub.AbstractPostgresIntegrationTest;
import com.credx.dispatchhub.dto.request.DriverAvailabilityRequest;
import com.credx.dispatchhub.dto.request.TripRequest;
import com.credx.dispatchhub.enums.DriverStatus;
import com.credx.dispatchhub.enums.UserRole;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Drives the trip state machine over real HTTP against real Postgres.
 *
 * <p>Doubles as executable API documentation: the request/response shape
 * asserted here is the contract the Angular client codes against.
 */
class TripLifecycleIntegrationTest extends AbstractPostgresIntegrationTest {

    private static final TripRequest SF_TRIP = new TripRequest(
            37.7749, -122.4194, "Ferry Building, San Francisco",
            37.7849, -122.4094, "Coit Tower, San Francisco");

    private String goOnline(String driverToken) throws Exception {
        mockMvc.perform(patch("/api/drivers/me/availability")
                        .header("Authorization", bearer(driverToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new DriverAvailabilityRequest(DriverStatus.AVAILABLE))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AVAILABLE"));
        return driverToken;
    }

    private long requestTrip(String riderToken) throws Exception {
        String body = mockMvc.perform(post("/api/trips")
                        .header("Authorization", bearer(riderToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(SF_TRIP)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("REQUESTED"))
                .andExpect(jsonPath("$.requestedAt").value(notNullValue()))
                .andExpect(jsonPath("$.fareEstimate").value(notNullValue()))
                .andExpect(jsonPath("$.distanceKm").value(notNullValue()))
                // Not yet dispatched, so no driver is attached.
                .andExpect(jsonPath("$.driverId").doesNotExist())
                .andReturn().getResponse().getContentAsString();

        return asJson(body).get("id").asLong();
    }

    @Test
    @DisplayName("full happy path: REQUESTED -> ACCEPTED -> ARRIVED -> IN_PROGRESS -> COMPLETED")
    void fullLifecycle() throws Exception {
        String riderToken = registerAndGetToken(uniqueEmail("rider"), UserRole.RIDER);
        String driverToken = goOnline(registerAndGetToken(uniqueEmail("driver"), UserRole.DRIVER));

        long tripId = requestTrip(riderToken);

        // Accept. This is the step that exercises findByIdForUpdate's
        // SELECT ... FOR UPDATE against real Postgres - it fails here if the
        // lock is ever paired with a fetch graph over the nullable driver join.
        mockMvc.perform(post("/api/trips/{id}/accept", tripId)
                        .header("Authorization", bearer(driverToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.acceptedAt").value(notNullValue()))
                .andExpect(jsonPath("$.driverId").value(notNullValue()))
                .andExpect(jsonPath("$.driverName").value(notNullValue()));

        mockMvc.perform(post("/api/trips/{id}/arrive", tripId)
                        .header("Authorization", bearer(driverToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ARRIVED"))
                .andExpect(jsonPath("$.arrivedAt").value(notNullValue()));

        mockMvc.perform(post("/api/trips/{id}/start", tripId)
                        .header("Authorization", bearer(driverToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.startedAt").value(notNullValue()));

        mockMvc.perform(post("/api/trips/{id}/complete", tripId)
                        .header("Authorization", bearer(driverToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.completedAt").value(notNullValue()))
                // Falls back to the estimate when no explicit finalFare is sent.
                .andExpect(jsonPath("$.finalFare").value(notNullValue()));

        // Completing releases the driver back to the pool and credits the trip.
        mockMvc.perform(get("/api/drivers/me")
                        .header("Authorization", bearer(driverToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AVAILABLE"))
                .andExpect(jsonPath("$.totalTrips").value(1));
    }

    @Test
    @DisplayName("a rider can cancel a REQUESTED trip")
    void riderCancels() throws Exception {
        String riderToken = registerAndGetToken(uniqueEmail("rider"), UserRole.RIDER);
        long tripId = requestTrip(riderToken);

        mockMvc.perform(post("/api/trips/{id}/cancel", tripId)
                        .header("Authorization", bearer(riderToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Changed my mind\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.cancelledAt").value(notNullValue()))
                .andExpect(jsonPath("$.cancellationReason").value("Changed my mind"));
    }

    @Test
    @DisplayName("starting a REQUESTED trip is rejected with 409")
    void illegalTransitionRejected() throws Exception {
        String riderToken = registerAndGetToken(uniqueEmail("rider"), UserRole.RIDER);
        String driverToken = goOnline(registerAndGetToken(uniqueEmail("driver"), UserRole.DRIVER));

        long tripId = requestTrip(riderToken);

        mockMvc.perform(post("/api/trips/{id}/start", tripId)
                        .header("Authorization", bearer(driverToken)))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("completing a trip that was never started is rejected with 409")
    void completeWithoutStartRejected() throws Exception {
        String riderToken = registerAndGetToken(uniqueEmail("rider"), UserRole.RIDER);
        String driverToken = goOnline(registerAndGetToken(uniqueEmail("driver"), UserRole.DRIVER));

        long tripId = requestTrip(riderToken);
        mockMvc.perform(post("/api/trips/{id}/accept", tripId)
                        .header("Authorization", bearer(driverToken)))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/trips/{id}/complete", tripId)
                        .header("Authorization", bearer(driverToken)))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("a rider cannot read another rider's trip")
    void foreignRiderIsDenied() throws Exception {
        String riderA = registerAndGetToken(uniqueEmail("rider"), UserRole.RIDER);
        String riderB = registerAndGetToken(uniqueEmail("rider"), UserRole.RIDER);

        long tripId = requestTrip(riderA);

        mockMvc.perform(get("/api/trips/{id}", tripId)
                        .header("Authorization", bearer(riderB)))
                .andExpect(status().isForbidden());

        // ...and the owner still can.
        mockMvc.perform(get("/api/trips/{id}", tripId)
                        .header("Authorization", bearer(riderA)))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("a driver cannot advance a trip assigned to another driver")
    void foreignDriverIsDenied() throws Exception {
        String riderToken = registerAndGetToken(uniqueEmail("rider"), UserRole.RIDER);
        String driverA = goOnline(registerAndGetToken(uniqueEmail("driver"), UserRole.DRIVER));
        String driverB = goOnline(registerAndGetToken(uniqueEmail("driver"), UserRole.DRIVER));

        long tripId = requestTrip(riderToken);
        mockMvc.perform(post("/api/trips/{id}/accept", tripId)
                        .header("Authorization", bearer(driverA)))
                .andExpect(status().isOk());

        // NOTE: this asserts the CURRENT contract. TripService#getOwnedTripForDriver
        // signals a non-owning driver with InvalidTripStateException -> 409,
        // where 403 would be the more accurate status. Asserting reality rather
        // than the ideal keeps the test honest; changing it is a separate call.
        mockMvc.perform(post("/api/trips/{id}/arrive", tripId)
                        .header("Authorization", bearer(driverB)))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("an OFFLINE driver cannot accept a trip")
    void offlineDriverCannotAccept() throws Exception {
        String riderToken = registerAndGetToken(uniqueEmail("rider"), UserRole.RIDER);
        // Registered drivers start OFFLINE; deliberately skip goOnline here.
        String driverToken = registerAndGetToken(uniqueEmail("driver"), UserRole.DRIVER);

        long tripId = requestTrip(riderToken);

        mockMvc.perform(post("/api/trips/{id}/accept", tripId)
                        .header("Authorization", bearer(driverToken)))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("an unauthenticated caller is rejected")
    void anonymousIsRejected() throws Exception {
        // 403, not 401: the filter chain configures no AuthenticationEntryPoint,
        // so Spring Security falls back to AccessDeniedHandler for anonymous
        // requests. Asserting the real contract - returning 401 here would be
        // more conventional and is worth a follow-up.
        mockMvc.perform(get("/api/trips/1"))
                .andExpect(status().isForbidden());
    }
}

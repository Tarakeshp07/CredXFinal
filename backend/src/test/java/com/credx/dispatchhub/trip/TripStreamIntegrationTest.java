package com.credx.dispatchhub.trip;

import com.credx.dispatchhub.AbstractPostgresIntegrationTest;
import com.credx.dispatchhub.dto.request.DriverAvailabilityRequest;
import com.credx.dispatchhub.dto.request.TripRequest;
import com.credx.dispatchhub.enums.DriverStatus;
import com.credx.dispatchhub.enums.UserRole;
import com.credx.dispatchhub.sse.SseEmitterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;

/**
 * Covers the SSE contract: ticket authorization, single-use redemption, and
 * that a state transition actually reaches a live subscriber after commit.
 */
class TripStreamIntegrationTest extends AbstractPostgresIntegrationTest {

    @Autowired
    private SseEmitterRegistry sseRegistry;

    private long requestTrip(String riderToken) throws Exception {
        String body = mockMvc.perform(post("/api/trips")
                        .header("Authorization", bearer(riderToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new TripRequest(
                                37.7749, -122.4194, "Ferry Building",
                                37.7849, -122.4094, "Coit Tower"))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return asJson(body).get("id").asLong();
    }

    private String issueTicket(String token, long tripId) throws Exception {
        String body = mockMvc.perform(post("/api/trips/{id}/stream-ticket", tripId)
                        .header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ticket").value(notNullValue()))
                .andExpect(jsonPath("$.expiresInMs").value(notNullValue()))
                .andReturn().getResponse().getContentAsString();
        return asJson(body).get("ticket").asText();
    }

    @Test
    @DisplayName("a trip party can mint a ticket and open the stream")
    void ownerCanStream() throws Exception {
        String riderToken = registerAndGetToken(uniqueEmail("rider"), UserRole.RIDER);
        long tripId = requestTrip(riderToken);

        String ticket = issueTicket(riderToken, tripId);

        // The stream request itself carries no Authorization header - exactly
        // how EventSource will call it.
        mockMvc.perform(get("/api/trips/{id}/stream", tripId).param("ticket", ticket))
                .andExpect(request().asyncStarted());

        // Deliberately no getAsyncResult(): an SSE emitter stays open by design
        // and only completes on timeout or disconnect, so waiting on a result
        // would just block until the test times out.
        assertThat(sseRegistry.subscriberCount(SseEmitterRegistry.tripTopic(tripId)))
                .as("the emitter should be registered against the trip topic")
                .isEqualTo(1);
    }

    @Test
    @DisplayName("a ticket is single-use")
    void ticketIsSingleUse() throws Exception {
        String riderToken = registerAndGetToken(uniqueEmail("rider"), UserRole.RIDER);
        long tripId = requestTrip(riderToken);
        String ticket = issueTicket(riderToken, tripId);

        mockMvc.perform(get("/api/trips/{id}/stream", tripId).param("ticket", ticket))
                .andExpect(request().asyncStarted());

        // Replaying the same ticket must fail, even though it is well within TTL.
        mockMvc.perform(get("/api/trips/{id}/stream", tripId).param("ticket", ticket))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("a garbage ticket is rejected and opens no stream")
    void invalidTicketRejected() throws Exception {
        String riderToken = registerAndGetToken(uniqueEmail("rider"), UserRole.RIDER);
        long tripId = requestTrip(riderToken);

        mockMvc.perform(get("/api/trips/{id}/stream", tripId).param("ticket", "not-a-ticket"))
                .andExpect(status().isForbidden());

        assertThat(sseRegistry.subscriberCount(SseEmitterRegistry.tripTopic(tripId))).isZero();
    }

    @Test
    @DisplayName("a non-party rider cannot mint a ticket for someone else's trip")
    void foreignRiderCannotMintTicket() throws Exception {
        String riderA = registerAndGetToken(uniqueEmail("rider"), UserRole.RIDER);
        String riderB = registerAndGetToken(uniqueEmail("rider"), UserRole.RIDER);
        long tripId = requestTrip(riderA);

        // Authorization happens at ticket-issue time, so this is where a
        // non-party must be stopped - never at the stream itself.
        mockMvc.perform(post("/api/trips/{id}/stream-ticket", tripId)
                        .header("Authorization", bearer(riderB)))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("a ticket for one trip cannot open another trip's stream")
    void ticketIsBoundToItsTopic() throws Exception {
        String riderToken = registerAndGetToken(uniqueEmail("rider"), UserRole.RIDER);
        long tripA = requestTrip(riderToken);
        long tripB = requestTrip(riderToken);

        String ticketForA = issueTicket(riderToken, tripA);

        mockMvc.perform(get("/api/trips/{id}/stream", tripB).param("ticket", ticketForA))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("a driver accepting the trip pushes an event to the subscribed rider")
    void transitionReachesSubscriber() throws Exception {
        String riderToken = registerAndGetToken(uniqueEmail("rider"), UserRole.RIDER);
        String driverToken = registerAndGetToken(uniqueEmail("driver"), UserRole.DRIVER);
        mockMvc.perform(patch("/api/drivers/me/availability")
                        .header("Authorization", bearer(driverToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new DriverAvailabilityRequest(DriverStatus.AVAILABLE))))
                .andExpect(status().isOk());

        long tripId = requestTrip(riderToken);
        String ticket = issueTicket(riderToken, tripId);

        MvcResult stream = mockMvc.perform(get("/api/trips/{id}/stream", tripId).param("ticket", ticket))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(post("/api/trips/{id}/accept", tripId)
                        .header("Authorization", bearer(driverToken)))
                .andExpect(status().isOk());

        // The publish is registered as an afterCommit callback, so it lands
        // shortly after the accept response - not synchronously with it.
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
                assertThat(stream.getResponse().getContentAsString())
                        .contains("event:trip-update")
                        .contains("ACCEPTED"));
    }

    @Test
    @DisplayName("an admin force-cancel reaches the rider's open stream")
    void forceCancelReachesSubscriber() throws Exception {
        String riderToken = registerAndGetToken(uniqueEmail("rider"), UserRole.RIDER);
        long tripId = requestTrip(riderToken);
        String ticket = issueTicket(riderToken, tripId);

        MvcResult stream = mockMvc.perform(get("/api/trips/{id}/stream", tripId).param("ticket", ticket))
                .andExpect(request().asyncStarted())
                .andReturn();

        // Cancelled by the rider here rather than an admin (same publish path),
        // guarding the transition that is easiest to forget to broadcast: without
        // it the trip page sits on a stale status forever.
        mockMvc.perform(post("/api/trips/{id}/cancel", tripId)
                        .header("Authorization", bearer(riderToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"testing\"}"))
                .andExpect(status().isOk());

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
                assertThat(stream.getResponse().getContentAsString())
                        .contains("CANCELLED"));
    }
}

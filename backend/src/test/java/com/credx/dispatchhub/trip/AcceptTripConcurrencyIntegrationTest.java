package com.credx.dispatchhub.trip;

import com.credx.dispatchhub.AbstractPostgresIntegrationTest;
import com.credx.dispatchhub.dto.request.DriverAvailabilityRequest;
import com.credx.dispatchhub.dto.request.TripRequest;
import com.credx.dispatchhub.enums.DriverStatus;
import com.credx.dispatchhub.enums.UserRole;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Locks in the BUG-03 fix: two drivers racing to accept the same REQUESTED trip
 * must produce exactly one winner.
 *
 * <p>Uses TestRestTemplate rather than MockMvc - MockMvc is not safe to drive
 * from multiple threads, and more importantly it would not exercise real
 * transaction boundaries, which is precisely what the pessimistic lock needs.
 */
class AcceptTripConcurrencyIntegrationTest extends AbstractPostgresIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate restTemplate;

    private HttpEntity<String> authEntity(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return new HttpEntity<>("{}", headers);
    }

    @Test
    @DisplayName("two concurrent accepts on one trip yield exactly one 200 and one 409")
    void concurrentAcceptsAreSerialized() throws Exception {
        String riderToken = registerAndGetToken(uniqueEmail("rider"), UserRole.RIDER);

        String driverA = registerAndGetToken(uniqueEmail("driver"), UserRole.DRIVER);
        String driverB = registerAndGetToken(uniqueEmail("driver"), UserRole.DRIVER);
        goOnline(driverA);
        goOnline(driverB);

        long tripId = requestTrip(riderToken);

        String url = "http://localhost:" + port + "/api/trips/" + tripId + "/accept";

        // Both threads park on the latch, then fire as close to simultaneously
        // as the JVM allows.
        CountDownLatch startGate = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);

        try {
            List<Future<ResponseEntity<String>>> results = List.of(
                    pool.submit(() -> {
                        startGate.await();
                        return restTemplate.exchange(url, HttpMethod.POST, authEntity(driverA), String.class);
                    }),
                    pool.submit(() -> {
                        startGate.await();
                        return restTemplate.exchange(url, HttpMethod.POST, authEntity(driverB), String.class);
                    }));

            startGate.countDown();

            List<Integer> statuses = results.stream()
                    .map(future -> {
                        try {
                            return future.get(30, TimeUnit.SECONDS).getStatusCode().value();
                        } catch (Exception e) {
                            throw new IllegalStateException("accept call did not complete", e);
                        }
                    })
                    .toList();

            assertThat(statuses)
                    .as("exactly one accept must win; the loser must be rejected, not queued")
                    .containsExactlyInAnyOrder(200, 409);
        } finally {
            pool.shutdownNow();
        }

        // And the trip ends up with a single assigned driver, not a last-writer-wins mess.
        ResponseEntity<String> trip = restTemplate.exchange(
                "http://localhost:" + port + "/api/trips/" + tripId,
                HttpMethod.GET,
                authEntity(riderToken),
                String.class);

        assertThat(trip.getStatusCode().value()).isEqualTo(200);
        assertThat(asJson(trip.getBody()).get("status").asText()).isEqualTo("ACCEPTED");
        assertThat(asJson(trip.getBody()).get("driverId").asLong()).isPositive();
    }

    private void goOnline(String driverToken) throws Exception {
        mockMvc.perform(patch("/api/drivers/me/availability")
                        .header("Authorization", bearer(driverToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new DriverAvailabilityRequest(DriverStatus.AVAILABLE))))
                .andExpect(status().isOk());
    }

    private long requestTrip(String riderToken) throws Exception {
        TripRequest request = new TripRequest(
                37.7749, -122.4194, "Ferry Building",
                37.7849, -122.4094, "Coit Tower");

        String body = mockMvc.perform(post("/api/trips")
                        .header("Authorization", bearer(riderToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();

        return asJson(body).get("id").asLong();
    }
}

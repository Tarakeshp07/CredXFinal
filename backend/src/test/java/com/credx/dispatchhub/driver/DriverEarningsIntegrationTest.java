package com.credx.dispatchhub.driver;

import com.credx.dispatchhub.AbstractPostgresIntegrationTest;
import com.credx.dispatchhub.dto.request.DriverAvailabilityRequest;
import com.credx.dispatchhub.dto.request.TripRequest;
import com.credx.dispatchhub.enums.DriverStatus;
import com.credx.dispatchhub.enums.UserRole;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import java.math.BigDecimal;
import java.math.RoundingMode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Earnings aggregation and, more importantly, its authorization rule: the
 * filter chain lets any DRIVER reach /api/drivers/**, so the service-level
 * ownership check is the only thing stopping one driver reading another's
 * income.
 */
class DriverEarningsIntegrationTest extends AbstractPostgresIntegrationTest {

    private String goOnline(String driverToken) throws Exception {
        mockMvc.perform(patch("/api/drivers/me/availability")
                        .header("Authorization", bearer(driverToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new DriverAvailabilityRequest(DriverStatus.AVAILABLE))))
                .andExpect(status().isOk());
        return driverToken;
    }

    private long driverProfileId(String driverToken) throws Exception {
        String body = mockMvc.perform(get("/api/drivers/me")
                        .header("Authorization", bearer(driverToken)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return asJson(body).get("id").asLong();
    }

    /** Drives one trip all the way to COMPLETED and returns its final fare. */
    private BigDecimal completeOneTrip(String riderToken, String driverToken) throws Exception {
        String created = mockMvc.perform(post("/api/trips")
                        .header("Authorization", bearer(riderToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new TripRequest(
                                37.7749, -122.4194, "Ferry Building",
                                37.8044, -122.2711, "Jack London Square"))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();

        long tripId = asJson(created).get("id").asLong();

        mockMvc.perform(post("/api/trips/{id}/accept", tripId)
                .header("Authorization", bearer(driverToken))).andExpect(status().isOk());
        mockMvc.perform(post("/api/trips/{id}/arrive", tripId)
                .header("Authorization", bearer(driverToken))).andExpect(status().isOk());
        mockMvc.perform(post("/api/trips/{id}/start", tripId)
                .header("Authorization", bearer(driverToken))).andExpect(status().isOk());

        String completed = mockMvc.perform(post("/api/trips/{id}/complete", tripId)
                        .header("Authorization", bearer(driverToken)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        return new BigDecimal(asJson(completed).get("finalFare").asText());
    }

    @Test
    @DisplayName("gross, commission and net reconcile against the completed trips")
    void earningsReconcile() throws Exception {
        String riderToken = registerAndGetToken(uniqueEmail("rider"), UserRole.RIDER);
        String driverToken = goOnline(registerAndGetToken(uniqueEmail("driver"), UserRole.DRIVER));
        long driverId = driverProfileId(driverToken);

        BigDecimal expectedGross = completeOneTrip(riderToken, driverToken)
                .add(completeOneTrip(riderToken, driverToken))
                .add(completeOneTrip(riderToken, driverToken))
                .setScale(2, RoundingMode.HALF_UP);

        String body = mockMvc.perform(get("/api/drivers/{id}/earnings", driverId)
                        .header("Authorization", bearer(driverToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tripCount").value(3))
                .andExpect(jsonPath("$.lines.length()").value(3))
                .andReturn().getResponse().getContentAsString();

        BigDecimal gross = new BigDecimal(asJson(body).get("totalGross").asText());
        BigDecimal commission = new BigDecimal(asJson(body).get("commission").asText());
        BigDecimal net = new BigDecimal(asJson(body).get("netPayout").asText());
        BigDecimal rate = new BigDecimal(asJson(body).get("commissionRate").asText());

        assertThat(gross).isEqualByComparingTo(expectedGross);
        assertThat(commission)
                .isEqualByComparingTo(gross.multiply(rate).setScale(2, RoundingMode.HALF_UP));
        assertThat(net).isEqualByComparingTo(gross.subtract(commission));
    }

    @Test
    @DisplayName("a driver with no completed trips sees zeros, not an error")
    void newDriverSeesZeros() throws Exception {
        String driverToken = registerAndGetToken(uniqueEmail("driver"), UserRole.DRIVER);
        long driverId = driverProfileId(driverToken);

        mockMvc.perform(get("/api/drivers/{id}/earnings", driverId)
                        .header("Authorization", bearer(driverToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tripCount").value(0))
                .andExpect(jsonPath("$.totalGross").value(0))
                .andExpect(jsonPath("$.netPayout").value(0));
    }

    @Test
    @DisplayName("a driver cannot read another driver's earnings")
    void foreignDriverIsDenied() throws Exception {
        String driverA = registerAndGetToken(uniqueEmail("driver"), UserRole.DRIVER);
        String driverB = registerAndGetToken(uniqueEmail("driver"), UserRole.DRIVER);
        long driverAId = driverProfileId(driverA);

        // Reaches the endpoint (the role gate passes) and is stopped by the
        // service-level ownership check.
        mockMvc.perform(get("/api/drivers/{id}/earnings", driverAId)
                        .header("Authorization", bearer(driverB)))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("an admin may read any driver's earnings")
    void adminMayReadAny() throws Exception {
        String driverToken = registerAndGetToken(uniqueEmail("driver"), UserRole.DRIVER);
        long driverId = driverProfileId(driverToken);
        String adminToken = registerAndGetToken(uniqueEmail("admin"), UserRole.ADMIN);

        mockMvc.perform(get("/api/drivers/{id}/earnings", driverId)
                        .header("Authorization", bearer(adminToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.driverId").value(driverId));
    }

    @Test
    @DisplayName("a rider cannot reach the earnings endpoint at all")
    void riderIsDenied() throws Exception {
        String driverToken = registerAndGetToken(uniqueEmail("driver"), UserRole.DRIVER);
        long driverId = driverProfileId(driverToken);
        String riderToken = registerAndGetToken(uniqueEmail("rider"), UserRole.RIDER);

        mockMvc.perform(get("/api/drivers/{id}/earnings", driverId)
                        .header("Authorization", bearer(riderToken)))
                .andExpect(status().isForbidden());
    }
}

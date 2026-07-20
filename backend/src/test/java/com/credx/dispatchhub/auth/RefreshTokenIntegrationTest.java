package com.credx.dispatchhub.auth;

import com.credx.dispatchhub.AbstractPostgresIntegrationTest;
import com.credx.dispatchhub.dto.request.LoginRequest;
import com.credx.dispatchhub.dto.request.RegisterRequest;
import com.credx.dispatchhub.enums.UserRole;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Contract for the refresh-token flow, including the security properties that
 * matter: rotation, single-use, reuse detection, and revocation on logout.
 */
class RefreshTokenIntegrationTest extends AbstractPostgresIntegrationTest {

    private record Session(String accessToken, String refreshToken) {
    }

    private Session register(String email) throws Exception {
        RegisterRequest request = new RegisterRequest(
                email, "Password123!", "Test Rider", "+14155550100", UserRole.RIDER);

        String body = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.refreshToken").value(notNullValue()))
                .andExpect(jsonPath("$.refreshExpiresInMs").value(notNullValue()))
                .andReturn().getResponse().getContentAsString();

        return new Session(asJson(body).get("token").asText(), asJson(body).get("refreshToken").asText());
    }

    private String refresh(String refreshToken, int expectedStatus) throws Exception {
        return mockMvc.perform(post("/api/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + refreshToken + "\"}"))
                .andExpect(status().is(expectedStatus))
                .andReturn().getResponse().getContentAsString();
    }

    @Test
    @DisplayName("login issues both an access token and a refresh token")
    void loginIssuesBothTokens() throws Exception {
        String email = uniqueEmail("refresh");
        register(email);

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new LoginRequest(email, "Password123!"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token").value(notNullValue()))
                .andExpect(jsonPath("$.refreshToken").value(notNullValue()));
    }

    @Test
    @DisplayName("refresh returns a new access token and rotates the refresh token")
    void refreshRotates() throws Exception {
        Session session = register(uniqueEmail("refresh"));

        String body = refresh(session.refreshToken(), 200);
        String rotated = asJson(body).get("refreshToken").asText();

        assertThat(rotated)
                .as("the refresh token must be rotated, not reissued unchanged")
                .isNotEqualTo(session.refreshToken());

        // The new access token works against a protected endpoint.
        mockMvc.perform(get("/api/trips/my")
                        .header("Authorization", bearer(asJson(body).get("token").asText())))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("replaying a rotated token is rejected and burns the whole family")
    void reuseDetectionRevokesFamily() throws Exception {
        Session session = register(uniqueEmail("refresh"));

        String firstRotation = asJson(refresh(session.refreshToken(), 200)).get("refreshToken").asText();

        // Replay the original, now-revoked token: rejected...
        refresh(session.refreshToken(), 401);

        // ...and the token it was rotated into is collateral damage, because we
        // cannot tell the attacker's copy from the legitimate client's.
        refresh(firstRotation, 401);
    }

    @Test
    @DisplayName("logout revokes the refresh token")
    void logoutRevokes() throws Exception {
        Session session = register(uniqueEmail("refresh"));

        mockMvc.perform(post("/api/auth/logout")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + session.refreshToken() + "\"}"))
                .andExpect(status().isNoContent());

        refresh(session.refreshToken(), 401);
    }

    @Test
    @DisplayName("logout is idempotent and does not leak whether a token existed")
    void logoutIsIdempotent() throws Exception {
        Session session = register(uniqueEmail("refresh"));

        mockMvc.perform(post("/api/auth/logout")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + session.refreshToken() + "\"}"))
                .andExpect(status().isNoContent());

        // Same response for an already-revoked token and for a token that never
        // existed - no oracle.
        mockMvc.perform(post("/api/auth/logout")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + session.refreshToken() + "\"}"))
                .andExpect(status().isNoContent());

        mockMvc.perform(post("/api/auth/logout")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"never-issued\"}"))
                .andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("an unknown refresh token is rejected with 401")
    void unknownTokenRejected() throws Exception {
        refresh("not-a-real-token", 401);
    }

    @Test
    @DisplayName("a blank refresh token fails validation with 400")
    void blankTokenRejected() throws Exception {
        mockMvc.perform(post("/api/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"\"}"))
                .andExpect(status().isBadRequest());
    }
}

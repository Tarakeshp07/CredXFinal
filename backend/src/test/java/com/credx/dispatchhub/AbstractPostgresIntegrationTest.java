package com.credx.dispatchhub;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.credx.dispatchhub.dto.request.LoginRequest;
import com.credx.dispatchhub.dto.request.RegisterRequest;
import com.credx.dispatchhub.enums.UserRole;
import org.junit.jupiter.api.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;

import java.util.concurrent.atomic.AtomicInteger;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Base class for suites that need a real Postgres.
 *
 * <p>Postgres specifically, not H2: the accept-trip path relies on
 * {@code SELECT ... FOR UPDATE} semantics that H2 does not reproduce
 * faithfully, and reproducing them is half the point of these tests.
 *
 * <p>Tagged {@code integration} so the default {@code mvn test} skips it -
 * these need a Docker daemon. Run with {@code mvn test -Pintegration}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Tag("integration")
public abstract class AbstractPostgresIntegrationTest {

    /**
     * Singleton container, started once for the whole JVM and deliberately
     * never stopped - Testcontainers' Ryuk sidecar reaps it at JVM exit.
     *
     * <p>Deliberately NOT the {@code @Container} + {@code @Testcontainers}
     * pattern. That extension manages a container per test class, so it stops
     * the container when the first suite finishes; the next suite starts a new
     * container on a new port while Spring reuses its cached context still
     * pointing at the dead one. Every request then hangs until the Hikari
     * connection timeout and returns 500. Pinned to the same image tag
     * docker-compose uses, so the layer is already cached locally.
     */
    @SuppressWarnings("resource")
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("dispatchhub")
            .withUsername("dispatchhub")
            .withPassword("dispatchhub");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void datasourceProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected ObjectMapper objectMapper;

    /** Makes emails unique per test so a shared container cannot cause collisions. */
    private static final AtomicInteger UNIQUE = new AtomicInteger();

    protected String uniqueEmail(String prefix) {
        return prefix + UNIQUE.incrementAndGet() + "@dispatchhub.test";
    }

    /**
     * Registers a user and returns their access token. Phone numbers must match
     * RegisterRequest's E.164 pattern (^\+[1-9]\d{9,14}$).
     */
    protected String registerAndGetToken(String email, UserRole role) throws Exception {
        RegisterRequest request = new RegisterRequest(
                email, "Password123!", "Test " + role.name(), "+14155550100", role);

        String body = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();

        return objectMapper.readTree(body).get("token").asText();
    }

    protected String loginAndGetToken(String email, String password) throws Exception {
        LoginRequest request = new LoginRequest(email, password);

        String body = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        return objectMapper.readTree(body).get("token").asText();
    }

    protected String bearer(String token) {
        return "Bearer " + token;
    }

    protected JsonNode asJson(String body) throws Exception {
        return objectMapper.readTree(body);
    }
}

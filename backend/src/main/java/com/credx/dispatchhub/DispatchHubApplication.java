package com.credx.dispatchhub;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Scheduling powers two background jobs: the expired-refresh-token purge
 * (RefreshTokenService) and the SSE heartbeat that keeps idle streams from
 * being dropped by intermediaries (SseEmitterRegistry).
 */
@SpringBootApplication
@EnableScheduling
public class DispatchHubApplication {

    public static void main(String[] args) {
        SpringApplication.run(DispatchHubApplication.class, args);
    }
}

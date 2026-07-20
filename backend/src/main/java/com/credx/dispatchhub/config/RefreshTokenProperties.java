package com.credx.dispatchhub.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Bound to {@code dispatchhub.refresh.*}.
 *
 * <p>Deliberately a separate prefix from {@code dispatchhub.jwt.*}: JwtService
 * already owns that prefix through @Value, and layering a
 * {@code @ConfigurationProperties} bean over the same keys invites two sources
 * of truth for one setting.
 */
@Component
@ConfigurationProperties(prefix = "dispatchhub.refresh")
@Getter
@Setter
public class RefreshTokenProperties {

    /** Refresh-token lifetime. Long-lived but revocable, unlike the access JWT. */
    private long expirationMs = 604_800_000L; // 7 days
}

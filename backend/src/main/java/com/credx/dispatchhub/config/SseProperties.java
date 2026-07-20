package com.credx.dispatchhub.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Bound to {@code dispatchhub.sse.*}. */
@Component
@ConfigurationProperties(prefix = "dispatchhub.sse")
@Getter
@Setter
public class SseProperties {

    /** Master switch. Off falls the client back to interval polling. */
    private boolean enabled = true;

    /**
     * How long a single stream stays open before the server completes it
     * cleanly and the client reconnects. Bounded rather than infinite so a
     * forgotten browser tab cannot pin an emitter forever.
     */
    private long timeoutMs = 300_000;

    /**
     * Comment-frame interval. Idle TCP connections get reaped by proxies and
     * load balancers; a periodic no-op frame keeps them alive and also reveals
     * clients that have gone away.
     */
    private long heartbeatMs = 20_000;

    /** Stream-ticket lifetime. Short: it only has to survive one redirect-free connect. */
    private long ticketTtlMs = 30_000;
}

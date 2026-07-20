package com.credx.dispatchhub.sse;

import com.credx.dispatchhub.config.SseProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Issues and redeems one-time tickets that authorize an SSE connection.
 *
 * <p>Tickets are minted by an ordinary authenticated request (which runs the
 * usual @PreAuthorize and ownership checks) and redeemed by the stream request,
 * which cannot carry an Authorization header.
 *
 * <p>Security properties, stated plainly: the ticket travels in a query string
 * and therefore does reach proxy logs. It is mitigated by being opaque,
 * single-use (redeemed atomically via {@code map.remove}), short-lived, and
 * bound to one (user, topic) pair. Residual risk: someone with live access to
 * the logs could race the legitimate client for the few seconds before it
 * connects.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class StreamTicketService {

    private static final int TICKET_BYTES = 32;

    private final SseProperties properties;
    private final SecureRandom secureRandom = new SecureRandom();
    private final Map<String, Ticket> tickets = new ConcurrentHashMap<>();

    /** @param topic the SSE topic this ticket authorizes, e.g. {@code trip:42}. */
    public record Ticket(Long userId, String topic, Instant expiresAt) {
        boolean isExpired() {
            return expiresAt.isBefore(Instant.now());
        }
    }

    public String issue(Long userId, String topic) {
        byte[] raw = new byte[TICKET_BYTES];
        secureRandom.nextBytes(raw);
        String ticket = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);

        tickets.put(ticket, new Ticket(
                userId, topic, Instant.now().plusMillis(properties.getTicketTtlMs())));
        return ticket;
    }

    /**
     * Redeems a ticket for the given topic. The remove() IS the single-use
     * guarantee - checking then deleting would leave a window where two
     * connections could both redeem the same ticket.
     */
    public Ticket consume(String ticket, String expectedTopic) {
        Ticket found = ticket == null ? null : tickets.remove(ticket);

        if (found == null || found.isExpired() || !found.topic().equals(expectedTopic)) {
            throw new AccessDeniedException("Invalid or expired stream ticket");
        }
        return found;
    }

    public long getTicketTtlMs() {
        return properties.getTicketTtlMs();
    }

    /** Tickets that are never redeemed would otherwise accumulate forever. */
    @Scheduled(fixedDelay = 60_000)
    public void sweepExpired() {
        tickets.entrySet().removeIf(entry -> entry.getValue().isExpired());
    }
}

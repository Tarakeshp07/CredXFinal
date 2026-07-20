package com.credx.dispatchhub.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * A one-time capability to open an SSE stream.
 *
 * <p>EventSource cannot send an Authorization header, so the stream URL carries
 * this ticket as a query parameter. It is deliberately not the access JWT:
 * query strings end up in proxy access logs and browser history, and a leaked
 * 15-minute bearer token would grant the whole API. This grants read access to
 * one trip's status stream, once, for 30 seconds.
 */
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StreamTicketResponse {
    private String ticket;
    private long expiresInMs;
}

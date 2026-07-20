import { Injectable, inject } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { Observable } from 'rxjs';
import { environment } from '../../../environments/environment';
import { Trip } from '../models/trip.model';

interface StreamTicketResponse {
  ticket: string;
  expiresInMs: number;
}

/** Reconnect backoff bounds. Jitter avoids a thundering herd after an outage. */
const INITIAL_RECONNECT_MS = 1000;
const MAX_RECONNECT_MS = 30000;

/**
 * Live trip updates over Server-Sent Events.
 *
 * <p>Kept separate from TripService so the streaming concern (tickets,
 * reconnection, EventSource lifecycle) does not leak into the plain REST
 * service - matching the one-concern-per-service layout of core/services.
 *
 * <p>Auth flow: EventSource cannot set an Authorization header, so we first
 * POST for a single-use ticket through HttpClient - which means that request
 * goes through the auth + refresh interceptors as normal - and then put the
 * ticket in the stream URL. A consequence worth stating: the stream itself
 * never sees the JWT, so an expired access token can never 401 an open stream.
 * Token renewal happens on the ticket request during reconnect instead.
 */
@Injectable({ providedIn: 'root' })
export class TripStreamService {
  private readonly http = inject(HttpClient);

  /** Live updates for one trip. */
  streamTrip(tripId: number): Observable<Trip> {
    return this.stream<Trip>(
      `${environment.apiBaseUrl}/trips/${tripId}/stream-ticket`,
      (ticket) => `${environment.apiBaseUrl}/trips/${tripId}/stream?ticket=${encodeURIComponent(ticket)}`,
      'trip-update'
    );
  }

  /** Live updates for the driver-facing open-request pool. */
  streamAvailableRequests(): Observable<Trip> {
    return this.stream<Trip>(
      `${environment.apiBaseUrl}/trips/stream-ticket`,
      (ticket) => `${environment.apiBaseUrl}/trips/stream?ticket=${encodeURIComponent(ticket)}`,
      'pool-update'
    );
  }

  private stream<T>(
    ticketUrl: string,
    streamUrl: (ticket: string) => string,
    eventName: string
  ): Observable<T> {
    return new Observable<T>((subscriber) => {
      let eventSource: EventSource | null = null;
      let reconnectTimer: ReturnType<typeof setTimeout> | null = null;
      let reconnectDelay = INITIAL_RECONNECT_MS;
      let closed = false;

      const connect = (): void => {
        if (closed) {
          return;
        }

        this.http.post<StreamTicketResponse>(ticketUrl, {}).subscribe({
          next: ({ ticket }) => {
            if (closed) {
              return;
            }

            const source = new EventSource(streamUrl(ticket));
            eventSource = source;

            source.addEventListener(eventName, (event) => {
              try {
                subscriber.next(JSON.parse((event as MessageEvent).data) as T);
                // A delivered event proves the connection is healthy, so the
                // next failure starts backing off from scratch.
                reconnectDelay = INITIAL_RECONNECT_MS;
              } catch {
                // A malformed frame is not worth tearing the stream down for.
              }
            });

            source.onerror = () => {
              // Native EventSource reconnect must not be allowed to run: it
              // would replay the same URL, and the ticket in it has already
              // been consumed, so every retry would 403 forever. Close and
              // re-ticket instead.
              source.close();
              if (eventSource === source) {
                eventSource = null;
              }
              scheduleReconnect();
            };
          },
          error: () => scheduleReconnect()
        });
      };

      const scheduleReconnect = (): void => {
        if (closed || reconnectTimer !== null) {
          return;
        }
        const jitter = Math.random() * 0.3 * reconnectDelay;
        reconnectTimer = setTimeout(() => {
          reconnectTimer = null;
          connect();
        }, reconnectDelay + jitter);

        reconnectDelay = Math.min(reconnectDelay * 2, MAX_RECONNECT_MS);
      };

      connect();

      return () => {
        closed = true;
        if (reconnectTimer !== null) {
          clearTimeout(reconnectTimer);
        }
        eventSource?.close();
      };
    });
  }
}

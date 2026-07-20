package com.credx.dispatchhub.controller;

import com.credx.dispatchhub.annotation.RateLimited;
import com.credx.dispatchhub.dto.request.CancelTripRequest;
import com.credx.dispatchhub.dto.request.CompleteTripRequest;
import com.credx.dispatchhub.dto.request.FareEstimateRequest;
import com.credx.dispatchhub.dto.request.ReviewRequest;
import com.credx.dispatchhub.dto.request.TripRequest;
import com.credx.dispatchhub.dto.response.FareEstimateResponse;
import com.credx.dispatchhub.dto.response.PageResponse;
import com.credx.dispatchhub.dto.response.ReviewResponse;
import com.credx.dispatchhub.dto.response.StreamTicketResponse;
import com.credx.dispatchhub.dto.response.TripResponse;
import com.credx.dispatchhub.enums.TripStatus;
import com.credx.dispatchhub.security.CurrentUser;
import com.credx.dispatchhub.service.ReviewService;
import com.credx.dispatchhub.service.TripService;
import com.credx.dispatchhub.sse.SseEmitterRegistry;
import com.credx.dispatchhub.sse.StreamTicketService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/trips")
@RequiredArgsConstructor
public class TripController {

    private final TripService tripService;
    private final ReviewService reviewService;
    private final CurrentUser currentUser;
    private final StreamTicketService streamTicketService;
    private final SseEmitterRegistry sseRegistry;

    @PostMapping
    @PreAuthorize("hasRole('RIDER')")
    @RateLimited(key = "trip-request")
    public ResponseEntity<TripResponse> requestTrip(@Valid @RequestBody TripRequest request) {
        TripResponse response = tripService.requestTrip(currentUser.id(), request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PostMapping("/estimate-fare")
    public ResponseEntity<FareEstimateResponse> estimateFare(@Valid @RequestBody FareEstimateRequest request) {
        return ResponseEntity.ok(tripService.estimateFare(
                request.pickupLat(), request.pickupLng(), request.dropoffLat(), request.dropoffLng()));
    }

    @GetMapping
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<PageResponse<TripResponse>> listTrips(
            @RequestParam(required = false) TripStatus status,
            @PageableDefault(size = 20, sort = "requestedAt") Pageable pageable) {
        return ResponseEntity.ok(PageResponse.of(tripService.listTrips(status, pageable)));
    }

    @GetMapping("/my")
    @PreAuthorize("hasRole('RIDER')")
    public ResponseEntity<PageResponse<TripResponse>> getMyTrips(
            @RequestParam(required = false) TripStatus status,
            @PageableDefault(size = 20, sort = "requestedAt") Pageable pageable) {
        return ResponseEntity.ok(PageResponse.of(tripService.listTripsForRider(currentUser.id(), status, pageable)));
    }

    // Open request pool for drivers: REQUESTED trips not yet assigned. The
    // incoming-requests page polls this. Literal /available is matched ahead
    // of the /{id} template by Spring MVC, so no ambiguity with getTrip.
    @GetMapping("/available")
    @PreAuthorize("hasAnyRole('DRIVER', 'ADMIN')")
    public ResponseEntity<PageResponse<TripResponse>> getAvailableRequests(
            @PageableDefault(size = 20, sort = "requestedAt") Pageable pageable) {
        return ResponseEntity.ok(PageResponse.of(tripService.listAvailableRequests(pageable)));
    }

    // --- real-time streaming -------------------------------------------------

    /**
     * Mints a one-time ticket for this trip's event stream.
     *
     * <p>Ordinary authenticated request, so it runs the same @PreAuthorize and
     * the same ownership check as getTrip. Authorization happens HERE, not on
     * the stream endpoint - the stream is never opened for a caller who was not
     * already entitled to read the trip.
     */
    @PostMapping("/{id}/stream-ticket")
    @PreAuthorize("hasAnyRole('RIDER', 'DRIVER', 'ADMIN')")
    public ResponseEntity<StreamTicketResponse> tripStreamTicket(@PathVariable Long id) {
        tripService.getTripById(id, currentUser.id(), currentUser.role());

        return ResponseEntity.ok(StreamTicketResponse.builder()
                .ticket(streamTicketService.issue(currentUser.id(), SseEmitterRegistry.tripTopic(id)))
                .expiresInMs(streamTicketService.getTicketTtlMs())
                .build());
    }

    /** Same, for the driver-facing open-request pool. */
    @PostMapping("/stream-ticket")
    @PreAuthorize("hasAnyRole('DRIVER', 'ADMIN')")
    public ResponseEntity<StreamTicketResponse> poolStreamTicket() {
        return ResponseEntity.ok(StreamTicketResponse.builder()
                .ticket(streamTicketService.issue(currentUser.id(), SseEmitterRegistry.POOL_TOPIC))
                .expiresInMs(streamTicketService.getTicketTtlMs())
                .build());
    }

    /**
     * Live trip status stream. Authorized by the ticket alone - EventSource
     * cannot set an Authorization header - which is why SecurityConfig permits
     * this path and why consume() throws before any emitter is created.
     */
    @GetMapping(value = "/{id}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> streamTrip(@PathVariable Long id,
                                                 @RequestParam String ticket) {
        String topic = SseEmitterRegistry.tripTopic(id);
        streamTicketService.consume(ticket, topic);

        return sseResponse(sseRegistry.subscribe(topic));
    }

    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> streamPool(@RequestParam String ticket) {
        streamTicketService.consume(ticket, SseEmitterRegistry.POOL_TOPIC);

        return sseResponse(sseRegistry.subscribe(SseEmitterRegistry.POOL_TOPIC));
    }

    private ResponseEntity<SseEmitter> sseResponse(SseEmitter emitter) {
        return ResponseEntity.ok()
                // X-Accel-Buffering tells nginx not to buffer this response.
                // Belt-and-braces alongside `proxy_buffering off` in nginx.conf:
                // with buffering on, events arrive in delayed bursts and the
                // feature looks broken for reasons that are not in this code.
                .header("X-Accel-Buffering", "no")
                .header(HttpHeaders.CACHE_CONTROL, "no-cache")
                .body(emitter);
    }

    @GetMapping("/driver/{driverProfileId}")
    @PreAuthorize("hasAnyRole('ADMIN', 'DRIVER')")
    public ResponseEntity<PageResponse<TripResponse>> getDriverTrips(
            @PathVariable Long driverProfileId,
            @PageableDefault(size = 20, sort = "requestedAt") Pageable pageable) {
        return ResponseEntity.ok(PageResponse.of(tripService.listTripsForDriver(driverProfileId, pageable)));
    }

    // Any authenticated rider/driver/admin may hit this endpoint, but the
    // service enforces that the caller is a party to the trip (its rider, its
    // assigned driver, or an ADMIN) - a rider cannot read another rider's trip.
    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('RIDER', 'DRIVER', 'ADMIN')")
    public ResponseEntity<TripResponse> getTrip(@PathVariable Long id) {
        return ResponseEntity.ok(tripService.getTripById(id, currentUser.id(), currentUser.role()));
    }

    @PostMapping("/{id}/accept")
    @PreAuthorize("hasRole('DRIVER')")
    public ResponseEntity<TripResponse> acceptTrip(@PathVariable Long id) {
        return ResponseEntity.ok(tripService.acceptTrip(id, currentUser.id()));
    }

    @PostMapping("/{id}/arrive")
    @PreAuthorize("hasRole('DRIVER')")
    public ResponseEntity<TripResponse> markArrived(@PathVariable Long id) {
        return ResponseEntity.ok(tripService.markArrived(id, currentUser.id()));
    }

    @PostMapping("/{id}/start")
    @PreAuthorize("hasRole('DRIVER')")
    public ResponseEntity<TripResponse> startTrip(@PathVariable Long id) {
        return ResponseEntity.ok(tripService.startTrip(id, currentUser.id()));
    }

    @PostMapping("/{id}/complete")
    @PreAuthorize("hasRole('DRIVER')")
    public ResponseEntity<TripResponse> completeTrip(@PathVariable Long id,
                                                       @RequestBody(required = false) CompleteTripRequest request) {
        return ResponseEntity.ok(tripService.completeTrip(id, currentUser.id(), request));
    }

    // Riders cancel their own trips, drivers cancel a trip assigned to them,
    // admins cancel any trip. The service verifies the caller is a party to
    // this trip (not just its state) before cancelling.
    @PostMapping("/{id}/cancel")
    @PreAuthorize("hasAnyRole('RIDER', 'DRIVER', 'ADMIN')")
    public ResponseEntity<TripResponse> cancelTrip(@PathVariable Long id,
                                                     @Valid @RequestBody(required = false) CancelTripRequest request) {
        return ResponseEntity.ok(tripService.cancelTrip(id, currentUser.id(), currentUser.role(), request));
    }

    @PostMapping("/{id}/review")
    @PreAuthorize("hasRole('RIDER')")
    public ResponseEntity<ReviewResponse> submitReview(@PathVariable Long id, @Valid @RequestBody ReviewRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(reviewService.submitReview(id, currentUser.id(), request));
    }
}

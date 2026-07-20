package com.credx.dispatchhub.controller;

import com.credx.dispatchhub.annotation.RateLimited;
import com.credx.dispatchhub.dto.response.GeocodeResponse;
import com.credx.dispatchhub.service.GeocodingService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Server-side geocoding.
 *
 * <p>Server-side rather than in the browser so a provider API key never reaches
 * the client and results can be cached across users.
 *
 * <p>Falls under {@code anyRequest().authenticated()} in SecurityConfig, so no
 * new matcher is needed - the @PreAuthorize below just makes the requirement
 * explicit at the endpoint.
 */
@RestController
@RequestMapping("/api/geocode")
@RequiredArgsConstructor
public class GeocodingController {

    private final GeocodingService geocodingService;

    /**
     * Rate limited because this is driven by a debounced keystroke handler: it
     * is both the highest-volume endpoint per user and the one most attractive
     * to script against a rate-limited upstream provider.
     */
    @GetMapping
    @PreAuthorize("isAuthenticated()")
    @RateLimited(key = "geocode")
    public ResponseEntity<GeocodeResponse> geocode(@RequestParam("q") String query) {
        return ResponseEntity.ok(geocodingService.geocode(query));
    }
}

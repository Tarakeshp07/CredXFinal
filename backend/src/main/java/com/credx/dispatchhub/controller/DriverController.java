package com.credx.dispatchhub.controller;

import com.credx.dispatchhub.dto.request.DriverAvailabilityRequest;
import com.credx.dispatchhub.dto.request.DriverLocationUpdateRequest;
import com.credx.dispatchhub.dto.request.DriverProfileUpdateRequest;
import com.credx.dispatchhub.dto.response.DriverEarningsResponse;
import com.credx.dispatchhub.dto.response.DriverProfileResponse;
import com.credx.dispatchhub.dto.response.PageResponse;
import com.credx.dispatchhub.enums.DriverStatus;
import com.credx.dispatchhub.security.CurrentUser;
import com.credx.dispatchhub.service.DriverService;
import com.credx.dispatchhub.service.EarningsService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;

@RestController
@RequestMapping("/api/drivers")
@RequiredArgsConstructor
public class DriverController {

    private final DriverService driverService;
    private final EarningsService earningsService;
    private final CurrentUser currentUser;

    @GetMapping
    public ResponseEntity<PageResponse<DriverProfileResponse>> listDrivers(
            @RequestParam(required = false) DriverStatus status,
            @PageableDefault(size = 20, sort = "id") Pageable pageable) {
        return ResponseEntity.ok(PageResponse.of(driverService.listDrivers(status, pageable)));
    }

    @GetMapping("/{id}")
    public ResponseEntity<DriverProfileResponse> getDriver(@PathVariable Long id) {
        return ResponseEntity.ok(driverService.getDriverById(id));
    }

    @GetMapping("/me")
    @PreAuthorize("hasRole('DRIVER')")
    public ResponseEntity<DriverProfileResponse> getMyDriverProfile() {
        return ResponseEntity.ok(driverService.getDriverByUserId(currentUser.id()));
    }

    /**
     * Earnings for a driver over a period, defaulting to the last 30 days.
     *
     * <p>The role gate here is coarse - a DRIVER may reach the endpoint, but
     * EarningsService enforces that they can only read their own profile id.
     * An ADMIN may read any.
     */
    @GetMapping("/{id}/earnings")
    @PreAuthorize("hasAnyRole('DRIVER', 'ADMIN')")
    public ResponseEntity<DriverEarningsResponse> getEarnings(
            @PathVariable Long id,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @PageableDefault(size = 20, sort = "completedAt") Pageable pageable) {

        return ResponseEntity.ok(earningsService.getDriverEarnings(
                id, from, to, currentUser.id(), currentUser.role(), pageable));
    }

    @PatchMapping("/me/availability")
    @PreAuthorize("hasRole('DRIVER')")
    public ResponseEntity<DriverProfileResponse> updateAvailability(@Valid @RequestBody DriverAvailabilityRequest request) {
        return ResponseEntity.ok(driverService.updateAvailability(currentUser.id(), request));
    }

    @PatchMapping("/me/location")
    @PreAuthorize("hasRole('DRIVER')")
    public ResponseEntity<DriverProfileResponse> updateLocation(@Valid @RequestBody DriverLocationUpdateRequest request) {
        return ResponseEntity.ok(driverService.updateLocation(currentUser.id(), request));
    }

    @PutMapping("/me/profile")
    @PreAuthorize("hasRole('DRIVER')")
    public ResponseEntity<DriverProfileResponse> updateProfile(@Valid @RequestBody DriverProfileUpdateRequest request) {
        return ResponseEntity.ok(driverService.updateProfile(currentUser.id(), request));
    }

    /**
     * Nearby AVAILABLE drivers for the rider-facing ride-request flow
     * (e.g. "3 drivers nearby" before requesting). Nearest first.
     */
    @GetMapping("/nearby")
    public ResponseEntity<List<DriverProfileResponse>> findNearbyDrivers(
            @RequestParam double lat,
            @RequestParam double lng,
            @RequestParam(defaultValue = "5") double radiusKm) {
        return ResponseEntity.ok(driverService.findNearbyAvailableDrivers(lat, lng, radiusKm));
    }
}

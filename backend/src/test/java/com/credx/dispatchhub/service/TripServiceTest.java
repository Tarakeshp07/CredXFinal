package com.credx.dispatchhub.service;

import com.credx.dispatchhub.dto.response.TripResponse;
import com.credx.dispatchhub.entity.DriverProfile;
import com.credx.dispatchhub.entity.Trip;
import com.credx.dispatchhub.entity.TripStatusHistory;
import com.credx.dispatchhub.entity.User;
import com.credx.dispatchhub.enums.DriverStatus;
import com.credx.dispatchhub.enums.TripStatus;
import com.credx.dispatchhub.enums.UserRole;
import com.credx.dispatchhub.exception.DriverUnavailableException;
import com.credx.dispatchhub.exception.InvalidTripStateException;
import com.credx.dispatchhub.exception.ResourceNotFoundException;
import com.credx.dispatchhub.repository.DriverProfileRepository;
import com.credx.dispatchhub.repository.TripRepository;
import com.credx.dispatchhub.repository.UserRepository;
import com.credx.dispatchhub.sse.SseEmitterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for the two behaviours changed in this branch:
 *
 *  - BUG-03  accept-trip race condition: the flow must load the trip and the
 *            driver through the pessimistic-lock finders (findByIdForUpdate /
 *            findByUserIdForUpdate) and reject a second concurrent accept that
 *            would double-book a driver or re-accept a non-REQUESTED trip.
 *  - FEATURE-03 admin force-cancel: an admin can force any non-terminal trip to
 *            CANCELLED, which releases an ON_TRIP driver back to AVAILABLE and
 *            records an audit-trail row; terminal trips are rejected.
 *
 * These are plain Mockito unit tests (no Spring context / DB) so they run fast
 * and deterministically. The true multi-threaded locking behaviour of BUG-03
 * can only be exercised against a real transactional datastore - see
 * WALKTHROUGH-BUG03-FEATURE03-FIXES.md for the integration-test outline.
 */
@ExtendWith(MockitoExtension.class)
class TripServiceTest {

    @Mock private TripRepository tripRepository;
    @Mock private DriverProfileRepository driverProfileRepository;
    @Mock private UserRepository userRepository;
    @Mock private FareEstimationService fareEstimationService;
    // Mocked rather than verified: these unit tests are about transition rules.
    // The real publish-after-commit behaviour needs a transaction, so it is
    // covered by the integration suite instead.
    @Mock private SseEmitterRegistry sseRegistry;

    @InjectMocks private TripService tripService;

    private static final long TRIP_ID = 1L;
    private static final long DRIVER_USER_ID = 10L;
    private static final long ADMIN_USER_ID = 5L;

    // --- test fixtures -----------------------------------------------------

    private User rider() {
        return User.builder()
                .id(2L).email("rider@dispatchhub.com").passwordHash("x")
                .fullName("Riya Sharma").phoneNumber("+14155550101")
                .role(UserRole.RIDER).build();
    }

    private User driverUser() {
        return User.builder()
                .id(DRIVER_USER_ID).email("driver@dispatchhub.com").passwordHash("x")
                .fullName("Devon Carter").phoneNumber("+14155550201")
                .role(UserRole.DRIVER).build();
    }

    private DriverProfile driver(DriverStatus status) {
        return DriverProfile.builder()
                .id(1L).user(driverUser())
                .vehicleMake("Toyota").vehicleModel("Camry").vehicleColor("Silver")
                .licensePlate("7ABC123").status(status)
                .rating(BigDecimal.valueOf(5.0)).totalTrips(0)
                .build();
    }

    private Trip trip(TripStatus status, DriverProfile driver) {
        return Trip.builder()
                .id(TRIP_ID).rider(rider()).driver(driver)
                .pickupLat(37.7749).pickupLng(-122.4194).pickupAddress("1 Market St")
                .dropoffLat(37.8044).dropoffLng(-122.2711).dropoffAddress("Jack London Sq")
                .status(status).requestedAt(Instant.now())
                .fareEstimate(BigDecimal.valueOf(18.40)).distanceKm(13.2)
                .build();
    }

    private void stubSaveReturnsArgument() {
        when(tripRepository.save(any(Trip.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    // --- BUG-03: accept-trip race condition --------------------------------

    @Nested
    @DisplayName("acceptTrip (BUG-03 race condition)")
    class AcceptTrip {

        @Test
        @DisplayName("uses the pessimistic-lock finders, never the unlocked ones")
        void usesLockingFinders() {
            Trip requested = trip(TripStatus.REQUESTED, null);
            when(tripRepository.findByIdForUpdate(TRIP_ID)).thenReturn(Optional.of(requested));
            when(driverProfileRepository.findByUserIdForUpdate(DRIVER_USER_ID))
                    .thenReturn(Optional.of(driver(DriverStatus.AVAILABLE)));
            stubSaveReturnsArgument();
            when(driverProfileRepository.save(any(DriverProfile.class))).thenAnswer(inv -> inv.getArgument(0));

            tripService.acceptTrip(TRIP_ID, DRIVER_USER_ID);

            verify(tripRepository).findByIdForUpdate(TRIP_ID);
            verify(driverProfileRepository).findByUserIdForUpdate(DRIVER_USER_ID);
            // The unlocked lookups must NOT be used on the accept path anymore.
            verify(tripRepository, never()).findById(anyLong());
            verify(driverProfileRepository, never()).findByUserId(anyLong());
        }

        @Test
        @DisplayName("happy path assigns the driver and moves the trip to ACCEPTED")
        void happyPath() {
            Trip requested = trip(TripStatus.REQUESTED, null);
            DriverProfile availableDriver = driver(DriverStatus.AVAILABLE);
            when(tripRepository.findByIdForUpdate(TRIP_ID)).thenReturn(Optional.of(requested));
            when(driverProfileRepository.findByUserIdForUpdate(DRIVER_USER_ID))
                    .thenReturn(Optional.of(availableDriver));
            stubSaveReturnsArgument();
            when(driverProfileRepository.save(any(DriverProfile.class))).thenAnswer(inv -> inv.getArgument(0));

            TripResponse response = tripService.acceptTrip(TRIP_ID, DRIVER_USER_ID);

            assertThat(response.getStatus()).isEqualTo(TripStatus.ACCEPTED);
            assertThat(response.getDriverId()).isEqualTo(1L);
            assertThat(availableDriver.getStatus()).isEqualTo(DriverStatus.ON_TRIP);
            assertThat(requested.getAcceptedAt()).isNotNull();
        }

        @Test
        @DisplayName("rejects when the trip is no longer REQUESTED (second accept of same trip)")
        void rejectsWhenTripNotRequested() {
            Trip alreadyAccepted = trip(TripStatus.ACCEPTED, driver(DriverStatus.ON_TRIP));
            when(tripRepository.findByIdForUpdate(TRIP_ID)).thenReturn(Optional.of(alreadyAccepted));

            assertThatThrownBy(() -> tripService.acceptTrip(TRIP_ID, DRIVER_USER_ID))
                    .isInstanceOf(InvalidTripStateException.class);

            // Driver was never touched because the trip guard failed first.
            verify(driverProfileRepository, never()).findByUserIdForUpdate(anyLong());
            verify(tripRepository, never()).save(any());
        }

        @Test
        @DisplayName("rejects when the driver is already ON_TRIP (double-booking guard)")
        void rejectsWhenDriverNotAvailable() {
            Trip requested = trip(TripStatus.REQUESTED, null);
            DriverProfile busyDriver = driver(DriverStatus.ON_TRIP);
            when(tripRepository.findByIdForUpdate(TRIP_ID)).thenReturn(Optional.of(requested));
            when(driverProfileRepository.findByUserIdForUpdate(DRIVER_USER_ID))
                    .thenReturn(Optional.of(busyDriver));

            assertThatThrownBy(() -> tripService.acceptTrip(TRIP_ID, DRIVER_USER_ID))
                    .isInstanceOf(DriverUnavailableException.class);

            verify(tripRepository, never()).save(any());
            verify(driverProfileRepository, never()).save(any());
        }

        @Test
        @DisplayName("404 when the trip does not exist")
        void tripNotFound() {
            when(tripRepository.findByIdForUpdate(TRIP_ID)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> tripService.acceptTrip(TRIP_ID, DRIVER_USER_ID))
                    .isInstanceOf(ResourceNotFoundException.class);
        }
    }

    // --- FEATURE-03: admin force-cancel ------------------------------------

    @Nested
    @DisplayName("forceCancelTrip (FEATURE-03 stuck-trip recovery)")
    class ForceCancelTrip {

        @Test
        @DisplayName("cancels an IN_PROGRESS trip and releases the driver to AVAILABLE")
        void cancelsInProgressAndReleasesDriver() {
            DriverProfile onTrip = driver(DriverStatus.ON_TRIP);
            Trip inProgress = trip(TripStatus.IN_PROGRESS, onTrip);
            when(tripRepository.findById(TRIP_ID)).thenReturn(Optional.of(inProgress));
            stubSaveReturnsArgument();
            when(driverProfileRepository.save(any(DriverProfile.class))).thenAnswer(inv -> inv.getArgument(0));

            TripResponse response = tripService.forceCancelTrip(TRIP_ID, ADMIN_USER_ID);

            assertThat(response.getStatus()).isEqualTo(TripStatus.CANCELLED);
            assertThat(onTrip.getStatus()).isEqualTo(DriverStatus.AVAILABLE);
            assertThat(inProgress.getCancelledAt()).isNotNull();
            assertThat(inProgress.getCancellationReason()).contains("Force-cancelled by admin");
            assertThat(inProgress.getStatusHistory())
                    .anyMatch(h -> h.getStatus() == TripStatus.CANCELLED);
            verify(driverProfileRepository).save(onTrip);
        }

        @Test
        @DisplayName("cancels a REQUESTED trip with no assigned driver (no driver save)")
        void cancelsRequestedWithNoDriver() {
            Trip requested = trip(TripStatus.REQUESTED, null);
            when(tripRepository.findById(TRIP_ID)).thenReturn(Optional.of(requested));
            stubSaveReturnsArgument();

            TripResponse response = tripService.forceCancelTrip(TRIP_ID, ADMIN_USER_ID);

            assertThat(response.getStatus()).isEqualTo(TripStatus.CANCELLED);
            verify(driverProfileRepository, never()).save(any());
        }

        @Test
        @DisplayName("rejects an already COMPLETED trip with 409")
        void rejectsCompleted() {
            Trip completed = trip(TripStatus.COMPLETED, driver(DriverStatus.AVAILABLE));
            when(tripRepository.findById(TRIP_ID)).thenReturn(Optional.of(completed));

            assertThatThrownBy(() -> tripService.forceCancelTrip(TRIP_ID, ADMIN_USER_ID))
                    .isInstanceOf(InvalidTripStateException.class);

            verify(tripRepository, never()).save(any());
        }

        @Test
        @DisplayName("rejects an already CANCELLED trip with 409")
        void rejectsCancelled() {
            Trip cancelled = trip(TripStatus.CANCELLED, null);
            when(tripRepository.findById(TRIP_ID)).thenReturn(Optional.of(cancelled));

            assertThatThrownBy(() -> tripService.forceCancelTrip(TRIP_ID, ADMIN_USER_ID))
                    .isInstanceOf(InvalidTripStateException.class);

            verify(tripRepository, never()).save(any());
        }

        @Test
        @DisplayName("404 when the trip does not exist")
        void tripNotFound() {
            when(tripRepository.findById(99L)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> tripService.forceCancelTrip(99L, ADMIN_USER_ID))
                    .isInstanceOf(ResourceNotFoundException.class);
        }
    }

    // --- state-machine guards ----------------------------------------------

    /**
     * Exhaustive sweep of the illegal (fromStatus, action) pairs. This is the
     * regression net for every later change that touches TripService: adding an
     * SSE publish or a surge stamp must not loosen a transition guard.
     *
     * <p>Legal pairs are covered by the integration suite, which drives them
     * over real HTTP; here we only assert what must be refused.
     */
    @Nested
    @DisplayName("state machine guards")
    class StateMachineGuards {

        /**
         * arrive/start/complete resolve the trip via the unlocked findById and
         * then assert driver ownership (getOwnedTripForDriver). The trip must
         * therefore already be assigned to DRIVER_USER_ID, or the ownership
         * check fires before the state guard we are trying to exercise.
         */
        private void stubOwnedTrip(TripStatus from) {
            when(tripRepository.findById(TRIP_ID))
                    .thenReturn(Optional.of(trip(from, driver(DriverStatus.ON_TRIP))));
        }

        /** accept is the one driver action that takes a pessimistic lock. */
        private void stubLockedTrip(TripStatus from) {
            when(tripRepository.findByIdForUpdate(TRIP_ID))
                    .thenReturn(Optional.of(trip(from, driver(DriverStatus.ON_TRIP))));
        }

        @ParameterizedTest(name = "arrive from {0} is rejected")
        @EnumSource(value = TripStatus.class,
                names = {"REQUESTED", "ARRIVED", "IN_PROGRESS", "COMPLETED", "CANCELLED"})
        @DisplayName("arrive is only legal from ACCEPTED")
        void arriveRejectedFromIllegalStates(TripStatus from) {
            stubOwnedTrip(from);

            assertThatThrownBy(() -> tripService.markArrived(TRIP_ID, DRIVER_USER_ID))
                    .isInstanceOf(InvalidTripStateException.class);

            verify(tripRepository, never()).save(any());
        }

        @ParameterizedTest(name = "start from {0} is rejected")
        @EnumSource(value = TripStatus.class,
                names = {"REQUESTED", "IN_PROGRESS", "COMPLETED", "CANCELLED"})
        @DisplayName("start is only legal from ACCEPTED or ARRIVED")
        void startRejectedFromIllegalStates(TripStatus from) {
            stubOwnedTrip(from);

            assertThatThrownBy(() -> tripService.startTrip(TRIP_ID, DRIVER_USER_ID))
                    .isInstanceOf(InvalidTripStateException.class);

            verify(tripRepository, never()).save(any());
        }

        @ParameterizedTest(name = "complete from {0} is rejected")
        @EnumSource(value = TripStatus.class,
                names = {"REQUESTED", "ACCEPTED", "ARRIVED", "COMPLETED", "CANCELLED"})
        @DisplayName("complete is only legal from IN_PROGRESS")
        void completeRejectedFromIllegalStates(TripStatus from) {
            stubOwnedTrip(from);

            assertThatThrownBy(() -> tripService.completeTrip(TRIP_ID, DRIVER_USER_ID, null))
                    .isInstanceOf(InvalidTripStateException.class);

            verify(tripRepository, never()).save(any());
        }

        @ParameterizedTest(name = "accept from {0} is rejected")
        @EnumSource(value = TripStatus.class,
                names = {"ACCEPTED", "ARRIVED", "IN_PROGRESS", "COMPLETED", "CANCELLED"})
        @DisplayName("accept is only legal from REQUESTED")
        void acceptRejectedFromIllegalStates(TripStatus from) {
            stubLockedTrip(from);

            assertThatThrownBy(() -> tripService.acceptTrip(TRIP_ID, DRIVER_USER_ID))
                    .isInstanceOf(InvalidTripStateException.class);

            verify(tripRepository, never()).save(any());
        }

        @ParameterizedTest(name = "cancel from terminal state {0} is rejected")
        @EnumSource(value = TripStatus.class, names = {"COMPLETED", "CANCELLED"})
        @DisplayName("cancel is rejected only from the terminal states")
        void cancelRejectedFromTerminalStates(TripStatus from) {
            when(tripRepository.findById(TRIP_ID))
                    .thenReturn(Optional.of(trip(from, driver(DriverStatus.AVAILABLE))));

            assertThatThrownBy(
                    () -> tripService.cancelTrip(TRIP_ID, rider().getId(), "RIDER", null))
                    .isInstanceOf(InvalidTripStateException.class);

            verify(tripRepository, never()).save(any());
        }

        @ParameterizedTest(name = "cancel from {0} is allowed")
        @EnumSource(value = TripStatus.class,
                names = {"REQUESTED", "ACCEPTED", "ARRIVED", "IN_PROGRESS"})
        @DisplayName("cancel is allowed from every non-terminal state")
        void cancelAllowedFromNonTerminalStates(TripStatus from) {
            when(tripRepository.findById(TRIP_ID))
                    .thenReturn(Optional.of(trip(from, driver(DriverStatus.ON_TRIP))));
            stubSaveReturnsArgument();
            when(driverProfileRepository.save(any(DriverProfile.class))).thenAnswer(inv -> inv.getArgument(0));

            TripResponse response = tripService.cancelTrip(TRIP_ID, rider().getId(), "RIDER", null);

            assertThat(response.getStatus()).isEqualTo(TripStatus.CANCELLED);
        }
    }
}

package com.credx.dispatchhub.service;

import com.credx.dispatchhub.config.FareProperties;
import com.credx.dispatchhub.enums.DriverStatus;
import com.credx.dispatchhub.enums.TripStatus;
import com.credx.dispatchhub.repository.DriverProfileRepository;
import com.credx.dispatchhub.repository.TripRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Band boundaries and clamping for the surge multiplier. These are the numbers
 * a rider is charged by, so the edges matter more than the middles.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SurgePricingServiceTest {

    @Mock private TripRepository tripRepository;
    @Mock private DriverProfileRepository driverProfileRepository;

    private FareProperties fareProperties;
    private SurgePricingService service;

    @BeforeEach
    void setUp() {
        fareProperties = new FareProperties();
        fareProperties.setSurgeMultiplier(new BigDecimal("1.0"));
        fareProperties.setSurgeDynamicEnabled(true);
        fareProperties.setSurgeMin(new BigDecimal("1.0"));
        fareProperties.setSurgeMax(new BigDecimal("2.0"));
        fareProperties.setSurgeRecomputeSeconds(30);

        service = new SurgePricingService(tripRepository, driverProfileRepository, fareProperties);
    }

    private void given(long demand, long supply) {
        lenient().when(tripRepository.countByStatus(TripStatus.REQUESTED)).thenReturn(demand);
        lenient().when(driverProfileRepository.countByStatus(DriverStatus.AVAILABLE)).thenReturn(supply);
        service.invalidate();
    }

    @Nested
    @DisplayName("banding")
    class Banding {

        @ParameterizedTest(name = "ratio {0} -> {1}x")
        @CsvSource({
                // Boundaries are inclusive upper bounds, so exactly 1.0 stays
                // at base price and anything above it steps up.
                "0.0, 1.0",
                "0.5, 1.0",
                "1.0, 1.0",
                "1.01, 1.3",
                "2.0, 1.3",
                "2.01, 1.6",
                "3.0, 1.6",
                "3.01, 2.0",
                "50.0, 2.0"
        })
        void mapsRatioToBand(double ratio, String expected) {
            assertThat(service.bandFor(ratio)).isEqualByComparingTo(new BigDecimal(expected));
        }
    }

    @Nested
    @DisplayName("clamping")
    class Clamping {

        @Test
        @DisplayName("caps a computed multiplier at surge-max")
        void capsAtMax() {
            fareProperties.setSurgeMax(new BigDecimal("1.5"));

            assertThat(service.clamp(new BigDecimal("2.0")))
                    .isEqualByComparingTo(new BigDecimal("1.5"));
        }

        @Test
        @DisplayName("raises a computed multiplier to surge-min")
        void raisesToMin() {
            fareProperties.setSurgeMin(new BigDecimal("1.2"));

            assertThat(service.clamp(new BigDecimal("1.0")))
                    .isEqualByComparingTo(new BigDecimal("1.2"));
        }

        @Test
        @DisplayName("leaves an in-range multiplier untouched")
        void passesThroughInRange() {
            assertThat(service.clamp(new BigDecimal("1.6")))
                    .isEqualByComparingTo(new BigDecimal("1.6"));
        }
    }

    @Nested
    @DisplayName("currentMultiplier")
    class CurrentMultiplier {

        @Test
        @DisplayName("balanced supply and demand means no surge")
        void balancedMarket() {
            given(3, 3);

            assertThat(service.currentMultiplier()).isEqualByComparingTo(new BigDecimal("1.0"));
        }

        @Test
        @DisplayName("demand outstripping supply raises the multiplier")
        void demandSpike() {
            given(9, 3);

            assertThat(service.currentMultiplier()).isEqualByComparingTo(new BigDecimal("1.6"));
        }

        @Test
        @DisplayName("zero available drivers does not divide by zero")
        void noSupply() {
            given(4, 0);

            // max(supply, 1) keeps the ratio finite; the clamp keeps it sane.
            assertThat(service.currentMultiplier()).isEqualByComparingTo(new BigDecimal("2.0"));
        }

        @Test
        @DisplayName("no demand means no surge even with no drivers")
        void noDemand() {
            given(0, 0);

            assertThat(service.currentMultiplier()).isEqualByComparingTo(new BigDecimal("1.0"));
        }

        @Test
        @DisplayName("disabling dynamic surge returns the static property and runs no queries")
        void dynamicDisabled() {
            fareProperties.setSurgeDynamicEnabled(false);
            fareProperties.setSurgeMultiplier(new BigDecimal("1.0"));
            given(99, 0);

            assertThat(service.currentMultiplier()).isEqualByComparingTo(new BigDecimal("1.0"));
            verify(tripRepository, never()).countByStatus(TripStatus.REQUESTED);
        }

        @Test
        @DisplayName("repeated reads inside the memo window hit the DB once")
        void memoisesWithinWindow() {
            when(tripRepository.countByStatus(TripStatus.REQUESTED)).thenReturn(9L);
            when(driverProfileRepository.countByStatus(DriverStatus.AVAILABLE)).thenReturn(3L);
            service.invalidate();

            service.currentMultiplier();
            service.currentMultiplier();
            service.currentMultiplier();

            // Otherwise every fare estimate on the page would run two COUNTs.
            verify(tripRepository).countByStatus(TripStatus.REQUESTED);
            verify(driverProfileRepository).countByStatus(DriverStatus.AVAILABLE);
        }
    }
}

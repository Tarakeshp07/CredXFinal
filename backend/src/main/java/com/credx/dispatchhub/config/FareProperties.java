package com.credx.dispatchhub.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

@Component
@ConfigurationProperties(prefix = "dispatchhub.fare")
@Getter
@Setter
public class FareProperties {

    private BigDecimal baseFare;
    private BigDecimal perKmRate;
    private BigDecimal perMinuteRate;

    /**
     * Static fallback multiplier. Used verbatim when dynamic surge is disabled,
     * so turning the feature off restores exactly the previous behaviour.
     */
    private BigDecimal surgeMultiplier;

    /** When false, SurgePricingService returns {@link #surgeMultiplier} unchanged. */
    private boolean surgeDynamicEnabled = true;

    /** Floor and ceiling for a computed multiplier - the guard against a runaway price. */
    private BigDecimal surgeMin = new BigDecimal("1.0");
    private BigDecimal surgeMax = new BigDecimal("2.0");

    /** Memo lifetime for the computed multiplier, in seconds. */
    private long surgeRecomputeSeconds = 30;
}

package com.credx.dispatchhub.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

/** Bound to {@code dispatchhub.payout.*}, mirroring {@link FareProperties}. */
@Component
@ConfigurationProperties(prefix = "dispatchhub.payout")
@Getter
@Setter
public class PayoutProperties {

    /** Platform's cut of gross fares, as a fraction. 0.20 = 20%. */
    private BigDecimal commissionRate = new BigDecimal("0.20");
}

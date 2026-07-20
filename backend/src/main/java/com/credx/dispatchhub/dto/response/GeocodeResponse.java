package com.credx.dispatchhub.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GeocodeResponse {
    private double lat;
    private double lng;
    /** Canonical address, shown back to the rider to confirm before submitting. */
    private String formattedAddress;
    /** Which provider answered - makes an offline fallback visible rather than silent. */
    private String provider;
}

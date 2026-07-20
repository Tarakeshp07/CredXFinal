package com.credx.dispatchhub.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AuthResponse {
    /** Short-lived access JWT, sent as a Bearer header on every API call. */
    private String token;
    private String tokenType;
    private long expiresInMs;

    /**
     * Long-lived, opaque, revocable. Exchanged at POST /api/auth/refresh for a
     * new access token; the exchange rotates this value, so each one is
     * single-use.
     */
    private String refreshToken;
    private long refreshExpiresInMs;

    private UserResponse user;
}

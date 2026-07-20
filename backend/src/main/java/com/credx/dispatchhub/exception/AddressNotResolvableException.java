package com.credx.dispatchhub.exception;

/**
 * The supplied address is unusable as a query (blank or too short).
 *
 * <p>Deliberately NOT thrown for "no provider could resolve this": the local
 * gazetteer always answers, so a plausible address always produces a pin.
 */
public class AddressNotResolvableException extends RuntimeException {

    public AddressNotResolvableException(String message) {
        super(message);
    }
}

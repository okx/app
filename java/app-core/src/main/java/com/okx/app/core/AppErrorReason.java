package com.okx.app.core;

import java.util.Optional;

/**
 * Shared APP/1 error reasons. {@link PaymentExceptionReasons} maps Java-specific
 * exception codes to the corresponding values for Buyer responses.
 */
public enum AppErrorReason {
    UNSUPPORTED_PROTOCOL("unsupported_protocol"),
    UNSUPPORTED_INTENT("unsupported_intent"),
    UNSUPPORTED_TYPE("unsupported_type"),
    UNSUPPORTED_CHAIN("unsupported_chain"),
    INVALID_PARAMS("invalid_params"),
    SIGNATURE_INVALID("signature_invalid"),
    EXPIRED("expired"),
    NONCE_USED("nonce_used"),
    DUPLICATE_CHALLENGE("duplicate_challenge"),
    DUPLICATE_OFFER("duplicate_offer"),
    PAYER_BLOCKED("payer_blocked"),
    RISK_ADDRESS("risk_address"),
    INSUFFICIENT_BALANCE("insufficient_balance", true),
    TX_NOT_CONFIRMED("tx_not_confirmed", true),
    TRANSFER_MISMATCH("transfer_mismatch"),
    OFFER_NOT_FOUND("offer_not_found"),
    OFFER_NOT_REFUNDABLE("offer_not_refundable"),
    REFUND_EXCEEDS_SETTLED("refund_exceeds_settled"),
    TIMEOUT("timeout"),
    INTERNAL_ERROR("internal_error", true);

    private final String wireValue;
    private final boolean retriable;

    AppErrorReason(String wireValue) {
        this(wireValue, false);
    }

    AppErrorReason(String wireValue, boolean retriable) {
        this.wireValue = wireValue;
        this.retriable = retriable;
    }

    /** Lowercase snake_case value used on the wire. */
    public String wireValue() {
        return wireValue;
    }

    /** Mirrors TS's {@code RETRIABLE_REASONS} — whether a client may safely retry. */
    public boolean retriable() {
        return retriable;
    }

    /** Accept only protocol reasons from an upstream response. */
    public static Optional<AppErrorReason> fromWireValue(String value) {
        for (AppErrorReason reason : values()) {
            if (reason.wireValue.equals(value)) return Optional.of(reason);
        }
        return Optional.empty();
    }

    /** Preserve registered SDK codes without reflecting arbitrary input in an HTTP response. */
    public static String publicCode(String code) {
        if (PaymentExceptionReasons.isRegistered(code)) return code;
        return fromWireValue(code).orElse(INTERNAL_ERROR).wireValue();
    }

    /** Classifies a Java-internal error code (e.g. {@code PaymentException.code()}). */
    public static AppErrorReason forCode(String javaCode) {
        return PaymentExceptionReasons.forCode(javaCode);
    }
}

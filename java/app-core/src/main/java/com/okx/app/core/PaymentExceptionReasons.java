package com.okx.app.core;

import java.util.Map;

/**
 * Maps every Java-internal {@code PaymentException}/error code string to its closest
 * {@link AppErrorReason}. This is deliberately a classification layer, not a rename: Java's
 * codes stay as-is (existing Buyer clients that read {@code code} verbatim are unaffected), and
 * a new {@code reason} field derived from this table is what carries the cross-implementation
 * vocabulary. A code with no clear TS/Facilitator equivalent (mostly the channel/voucher
 * mechanics that only exist as Java-internal validation detail) falls back to
 * {@link AppErrorReason#INVALID_PARAMS} rather than failing — this table's job is best-effort
 * classification for observability/interop, not strict validation.
 */
final class PaymentExceptionReasons {
    private static final Map<String, AppErrorReason> REASONS = Map.ofEntries(
            // Thrown via `new PaymentException(...)` across app-core / app-intent-* / app-facilitator-okx.
            Map.entry("APP_ACTION_MISMATCH", AppErrorReason.INVALID_PARAMS),
            Map.entry("APP_ACCESS_DENIED", AppErrorReason.INVALID_PARAMS),
            Map.entry("APP_ACCESS_UNAVAILABLE", AppErrorReason.INTERNAL_ERROR),
            Map.entry("APP_ACTUAL_AMOUNT_REQUIRED", AppErrorReason.INVALID_PARAMS),
            Map.entry("APP_AMOUNT_EXCEEDS_CEILING", AppErrorReason.INVALID_PARAMS),
            Map.entry("APP_AMOUNT_EXCEEDS_DEPOSIT", AppErrorReason.INSUFFICIENT_BALANCE),
            Map.entry("APP_CHANNEL_AUTHORIZATION_EXPIRED", AppErrorReason.EXPIRED),
            Map.entry("APP_CHANNEL_AUTHORIZATION_MISMATCH", AppErrorReason.SIGNATURE_INVALID),
            Map.entry("APP_CHANNEL_BALANCE_LOW", AppErrorReason.INSUFFICIENT_BALANCE),
            Map.entry("APP_CHANNEL_CLOSED", AppErrorReason.INVALID_PARAMS),
            Map.entry("APP_CHANNEL_CONCURRENT_UPDATE", AppErrorReason.INVALID_PARAMS),
            Map.entry("APP_CHANNEL_DEPOSIT_MISSING", AppErrorReason.INVALID_PARAMS),
            Map.entry("APP_CHANNEL_DOMAIN_MISMATCH", AppErrorReason.SIGNATURE_INVALID),
            Map.entry("APP_CHANNEL_DOMAIN_REQUIRED", AppErrorReason.INVALID_PARAMS),
            Map.entry("APP_CHANNEL_FIELDS_REQUIRED", AppErrorReason.INVALID_PARAMS),
            Map.entry("APP_CHANNEL_FUNDING_REQUIRED", AppErrorReason.INVALID_PARAMS),
            Map.entry("APP_CHANNEL_ID_MISMATCH", AppErrorReason.INVALID_PARAMS),
            Map.entry("APP_CHANNEL_NOT_FOUND", AppErrorReason.OFFER_NOT_FOUND),
            Map.entry("APP_CHANNEL_NOT_OPEN", AppErrorReason.INVALID_PARAMS),
            Map.entry("APP_CHANNEL_OFFER_MISMATCH", AppErrorReason.INVALID_PARAMS),
            Map.entry("APP_CHANNEL_PAYEE_SIGNER_MISMATCH", AppErrorReason.SIGNATURE_INVALID),
            Map.entry("APP_CHANNEL_PAYER_MISMATCH", AppErrorReason.TRANSFER_MISMATCH),
            Map.entry("APP_CHANNEL_SIGNATURE_INVALID", AppErrorReason.SIGNATURE_INVALID),
            Map.entry("APP_CHANNEL_TERMS_MISMATCH", AppErrorReason.INVALID_PARAMS),
            Map.entry("APP_CHANNEL_VOUCHER_REQUIRED", AppErrorReason.INVALID_PARAMS),
            Map.entry("APP_CREDENTIAL_MISMATCH", AppErrorReason.INVALID_PARAMS),
            Map.entry("APP_INVALID_AMOUNT", AppErrorReason.INVALID_PARAMS),
            Map.entry("APP_INVALID_CREDENTIAL", AppErrorReason.INVALID_PARAMS),
            Map.entry("APP_INVALID_INTENT", AppErrorReason.UNSUPPORTED_INTENT),
            Map.entry("APP_INVALID_NETWORK", AppErrorReason.UNSUPPORTED_CHAIN),
            Map.entry("APP_INVALID_OPERATION", AppErrorReason.INVALID_PARAMS),
            Map.entry("APP_OFFER_EXPIRED", AppErrorReason.EXPIRED),
            Map.entry("APP_OFFER_MISMATCH", AppErrorReason.INVALID_PARAMS),
            Map.entry("APP_OFFER_TAMPERED", AppErrorReason.INVALID_PARAMS),
            Map.entry("APP_PAYMENT_ATTEMPT_NOT_FOUND", AppErrorReason.OFFER_NOT_FOUND),
            Map.entry("APP_PAYMENT_RESUME_UNSUPPORTED", AppErrorReason.UNSUPPORTED_TYPE),
            Map.entry("APP_PROTOCOL_MISMATCH", AppErrorReason.UNSUPPORTED_PROTOCOL),
            Map.entry("APP_RECEIPT_MISMATCH", AppErrorReason.INVALID_PARAMS),
            Map.entry("APP_VERIFY_UNSUPPORTED", AppErrorReason.UNSUPPORTED_TYPE),
            Map.entry("APP_REFERENCE_REQUIRED", AppErrorReason.INVALID_PARAMS),
            Map.entry("APP_ROUTE_MISMATCH", AppErrorReason.INVALID_PARAMS),
            Map.entry("APP_VOUCHER_DELTA_TOO_SMALL", AppErrorReason.INVALID_PARAMS),
            Map.entry("APP_VOUCHER_NOT_MONOTONIC", AppErrorReason.INVALID_PARAMS),
            Map.entry("APP_VOUCHER_SIGNATURE_MISMATCH", AppErrorReason.SIGNATURE_INVALID),
            Map.entry("APP_WIRE_ENCODING_FAILED", AppErrorReason.INTERNAL_ERROR),
            // Written directly by AppPaymentFilter (transport-layer catches, never wrapped in a
            // PaymentException) and OkxFacilitatorGateway (fallback defaults when the Facilitator's
            // own errorReason is missing) — registered here too so the same lookup covers every
            // Java-internal code that can reach a wire response, not only PaymentException's.
            Map.entry("APP_FACILITATOR_UNAVAILABLE", AppErrorReason.INTERNAL_ERROR),
            Map.entry("APP_INVALID_HEADER", AppErrorReason.INVALID_PARAMS),
            Map.entry("APP_PAYMENT_INTERRUPTED", AppErrorReason.INTERNAL_ERROR),
            Map.entry("APP_VERIFY_FAILED", AppErrorReason.INTERNAL_ERROR),
            Map.entry("APP_SETTLE_FAILED", AppErrorReason.INTERNAL_ERROR),
            Map.entry("APP_OFFER_FAILED", AppErrorReason.INTERNAL_ERROR),
            Map.entry("APP_OPERATION_FAILED", AppErrorReason.INTERNAL_ERROR),
            // refund (see FacilitatorGateway.refund()) — no offer/credential validation path,
            // so these have no PaymentException call site yet outside the refund flow.
            Map.entry("APP_REFUND_NOT_ALLOWED", AppErrorReason.OFFER_NOT_REFUNDABLE),
            Map.entry("APP_REFUND_EXCEEDS_SETTLED", AppErrorReason.REFUND_EXCEEDS_SETTLED));

    private PaymentExceptionReasons() {}

    static AppErrorReason forCode(String code) {
        return AppErrorReason.fromWireValue(code).orElseGet(() ->
                isRegistered(code) ? REASONS.get(code) : AppErrorReason.INVALID_PARAMS);
    }

    static boolean isRegistered(String code) {
        return code != null && REASONS.containsKey(code);
    }

    /** Test-only: lets {@code PaymentExceptionReasonsTest} assert every known code is registered. */
    static Map<String, AppErrorReason> forTesting() {
        return REASONS;
    }
}

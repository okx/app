package com.okx.app.core;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every Java-internal code below was current at the time this test was written (grep for
 * {@code new PaymentException(} across app-core, the app-intent-* modules, and
 * app-facilitator-okx, plus the codes AppPaymentFilter and OkxFacilitatorGateway write directly
 * without going through
 * PaymentException). If a new code is added without registering it in
 * {@link PaymentExceptionReasons}, it silently falls back to INVALID_PARAMS instead of failing a
 * build — this test only guards the codes known at authoring time, not future additions.
 */
class PaymentExceptionReasonsTest {
    private static final Set<String> KNOWN_CODES = Set.of(
            "APP_ACTION_MISMATCH", "APP_ACTUAL_AMOUNT_REQUIRED", "APP_AMOUNT_EXCEEDS_CEILING",
            "APP_AMOUNT_EXCEEDS_DEPOSIT", "APP_CHANNEL_AUTHORIZATION_EXPIRED",
            "APP_CHANNEL_AUTHORIZATION_MISMATCH", "APP_CHANNEL_BALANCE_LOW", "APP_CHANNEL_CLOSED",
            "APP_CHANNEL_CONCURRENT_UPDATE", "APP_CHANNEL_DEPOSIT_MISSING",
            "APP_CHANNEL_DOMAIN_MISMATCH", "APP_CHANNEL_DOMAIN_REQUIRED",
            "APP_CHANNEL_FIELDS_REQUIRED", "APP_CHANNEL_FUNDING_REQUIRED",
            "APP_CHANNEL_ID_MISMATCH", "APP_CHANNEL_NOT_FOUND", "APP_CHANNEL_NOT_OPEN",
            "APP_CHANNEL_OFFER_MISMATCH", "APP_CHANNEL_PAYEE_SIGNER_MISMATCH",
            "APP_CHANNEL_PAYER_MISMATCH", "APP_CHANNEL_SIGNATURE_INVALID",
            "APP_CHANNEL_TERMS_MISMATCH", "APP_CHANNEL_VOUCHER_REQUIRED",
            "APP_CREDENTIAL_MISMATCH", "APP_INVALID_AMOUNT", "APP_INVALID_CREDENTIAL",
            "APP_INVALID_INTENT", "APP_INVALID_NETWORK", "APP_INVALID_OPERATION",
            "APP_OFFER_EXPIRED", "APP_OFFER_MISMATCH", "APP_OFFER_TAMPERED",
            "APP_PAYMENT_ATTEMPT_NOT_FOUND", "APP_PAYMENT_RESUME_UNSUPPORTED",
            "APP_PROTOCOL_MISMATCH", "APP_REFERENCE_REQUIRED",
            "APP_ROUTE_MISMATCH", "APP_VOUCHER_DELTA_TOO_SMALL", "APP_VOUCHER_NOT_MONOTONIC",
            "APP_VOUCHER_SIGNATURE_MISMATCH", "APP_WIRE_ENCODING_FAILED",
            "APP_FACILITATOR_UNAVAILABLE", "APP_INVALID_HEADER", "APP_PAYMENT_INTERRUPTED",
            "APP_VERIFY_FAILED", "APP_SETTLE_FAILED", "APP_OFFER_FAILED", "APP_OPERATION_FAILED",
            "APP_REFUND_NOT_ALLOWED", "APP_REFUND_EXCEEDS_SETTLED");

    @Test
    void everyKnownJavaCodeIsExplicitlyRegistered() {
        for (String code : KNOWN_CODES) {
            assertThat(AppErrorReason.publicCode(code)).isEqualTo(code);
            assertThat(PaymentExceptionReasons.forTesting()).as("mapping for " + code)
                    .containsKey(code);
        }
    }

    @Test
    void unknownCodeFallsBackToInvalidParamsRatherThanThrowing() {
        assertThat(AppErrorReason.forCode("APP_SOME_FUTURE_CODE_NOBODY_REGISTERED_YET"))
                .isEqualTo(AppErrorReason.INVALID_PARAMS);
    }

    @Test
    void facilitatorWireReasonsRetainTheirClassification() {
        for (AppErrorReason reason : AppErrorReason.values()) {
            assertThat(new PaymentException(reason.wireValue(), "business error").reason())
                    .isEqualTo(reason);
        }
    }

    @Test
    void retriableFlagMatchesTsRetriableReasons() {
        assertThat(AppErrorReason.INSUFFICIENT_BALANCE.retriable()).isTrue();
        assertThat(AppErrorReason.TX_NOT_CONFIRMED.retriable()).isTrue();
        assertThat(AppErrorReason.INTERNAL_ERROR.retriable()).isTrue();
        assertThat(AppErrorReason.INVALID_PARAMS.retriable()).isFalse();
        assertThat(AppErrorReason.EXPIRED.retriable()).isFalse();
    }

    @Test
    void paymentExceptionReasonDelegatesToTheSameMapping() {
        PaymentException e = new PaymentException("APP_CHANNEL_BALANCE_LOW", "low balance");
        assertThat(e.reason()).isEqualTo(AppErrorReason.INSUFFICIENT_BALANCE);
        assertThat(e.reason().wireValue()).isEqualTo("insufficient_balance");
    }
}

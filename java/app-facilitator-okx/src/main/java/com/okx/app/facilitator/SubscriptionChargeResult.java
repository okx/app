package com.okx.app.facilitator;

import com.okx.app.protocol.PaymentReceipt;

/** APP subscription charge receipt plus plan-change transition metadata. */
public record SubscriptionChargeResult(
        PaymentReceipt receipt,
        Integer period,
        boolean planChangeTriggered,
        String newSubId) {
}

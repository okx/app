package com.okx.app.core;

import com.okx.app.protocol.PaymentOffer;

public record PaymentContext(
        PaymentOffer offer,
        PaymentOperation operation,
        String actualAmount,
        String reference,
        boolean syncSettle) {

    public PaymentContext {
        if (offer == null) throw new IllegalArgumentException("offer must not be null");
        if (operation == null) operation = PaymentOperation.PAY;
    }

    public static PaymentContext pay(PaymentOffer offer) {
        return new PaymentContext(offer, PaymentOperation.PAY, null, null, false);
    }
}

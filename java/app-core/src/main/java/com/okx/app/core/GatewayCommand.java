package com.okx.app.core;

import com.okx.app.protocol.PaymentMandate;
import com.okx.app.protocol.PaymentOffer;

public record GatewayCommand(
        PaymentOffer offer,
        PaymentMandate mandate,
        PaymentOperation operation,
        String actualAmount,
        String reference,
        boolean syncSettle) {
}

package com.okx.app.protocol.intent;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.okx.app.protocol.Protocol;

public record ExactIntent(String amount, String memo) implements PaymentIntent {
    public static final String KIND = "exact";

    public ExactIntent {
        Protocol.amount(amount, "intent.amount");
    }

    @Override
    @com.fasterxml.jackson.annotation.JsonIgnore
    public String kind() {
        return KIND;
    }
}

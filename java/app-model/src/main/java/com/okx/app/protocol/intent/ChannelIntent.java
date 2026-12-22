package com.okx.app.protocol.intent;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.okx.app.protocol.Protocol;

public record ChannelIntent(
        String contract,
        String deposit,
        String minVoucherDelta,
        MeteredIntent.Meter meter,
        long lifetime,
        Long disputePeriod,
        Boolean topUpAllowed,
        String memo) implements PaymentIntent {

    public static final String KIND = "channel";

    public ChannelIntent {
        Protocol.required(contract, "intent.contract");
        Protocol.amount(deposit, "intent.deposit");
        Protocol.amount(minVoucherDelta, "intent.minVoucherDelta");
        if (lifetime < 1) throw new IllegalArgumentException("intent.lifetime must be positive");
        if (disputePeriod != null && disputePeriod < 0) {
            throw new IllegalArgumentException("intent.disputePeriod must not be negative");
        }
    }

    @Override
    @com.fasterxml.jackson.annotation.JsonIgnore
    public String kind() {
        return KIND;
    }
}

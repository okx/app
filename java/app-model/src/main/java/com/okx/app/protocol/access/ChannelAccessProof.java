package com.okx.app.protocol.access;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.okx.app.protocol.Protocol;

public record ChannelAccessProof(
        String offerId, String channelId, long seq,
        String cumulativeAmount, String signature) implements AccessProof {
    public static final String KIND = "channel-id";

    public ChannelAccessProof {
        Protocol.required(offerId, "offerId");
        Protocol.required(channelId, "channelId");
        Protocol.amount(cumulativeAmount, "cumulativeAmount");
        Protocol.required(signature, "signature");
        if (seq < 0) throw new IllegalArgumentException("seq must not be negative");
    }

    @Override @com.fasterxml.jackson.annotation.JsonIgnore public String kind() { return KIND; }
}

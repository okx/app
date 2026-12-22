package com.okx.app.protocol.access;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.okx.app.protocol.Protocol;

public record SubscriptionAccessProof(
        String offerId, String subId, String payer, long timestamp, String signature)
        implements AccessProof {
    public static final String KIND = "subscription-id";

    public SubscriptionAccessProof {
        Protocol.required(offerId, "offerId");
        Protocol.required(subId, "subId");
        Protocol.required(payer, "payer");
        Protocol.required(signature, "signature");
    }

    @Override @com.fasterxml.jackson.annotation.JsonIgnore public String kind() { return KIND; }
}

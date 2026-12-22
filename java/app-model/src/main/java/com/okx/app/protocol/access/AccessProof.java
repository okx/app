package com.okx.app.protocol.access;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
@JsonSubTypes({
    @JsonSubTypes.Type(value = SubscriptionAccessProof.class, name = SubscriptionAccessProof.KIND),
    @JsonSubTypes.Type(value = ChannelAccessProof.class, name = ChannelAccessProof.KIND)
})
public sealed interface AccessProof permits SubscriptionAccessProof, ChannelAccessProof {
    String kind();
    String offerId();
}

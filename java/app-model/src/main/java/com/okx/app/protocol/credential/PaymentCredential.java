package com.okx.app.protocol.credential;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
@JsonSubTypes({
    @JsonSubTypes.Type(value = Eip3009Credential.class, name = Eip3009Credential.KIND),
    @JsonSubTypes.Type(value = Permit2Credential.class, name = Permit2Credential.KIND),
    @JsonSubTypes.Type(value = SubscriptionCredential.class, name = SubscriptionCredential.KIND),
    @JsonSubTypes.Type(value = ChannelVoucherCredential.class, name = ChannelVoucherCredential.KIND)
})
public sealed interface PaymentCredential
        permits Eip3009Credential, Permit2Credential,
                SubscriptionCredential, ChannelVoucherCredential {
    String kind();
}

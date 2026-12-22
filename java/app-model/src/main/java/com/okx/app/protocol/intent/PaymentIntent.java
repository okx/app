package com.okx.app.protocol.intent;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
@JsonSubTypes({
    @JsonSubTypes.Type(value = ExactIntent.class, name = ExactIntent.KIND),
    @JsonSubTypes.Type(value = MeteredIntent.class, name = MeteredIntent.KIND),
    @JsonSubTypes.Type(value = SubscriptionIntent.class, name = SubscriptionIntent.KIND),
    @JsonSubTypes.Type(value = ChannelIntent.class, name = ChannelIntent.KIND)
})
public sealed interface PaymentIntent
        permits ExactIntent, MeteredIntent, SubscriptionIntent, ChannelIntent {
    String kind();
}

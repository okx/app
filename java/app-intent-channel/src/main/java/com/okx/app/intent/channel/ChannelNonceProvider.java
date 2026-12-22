package com.okx.app.intent.channel;

import java.math.BigInteger;

/** Allocates a single-use Seller nonce scoped by payee and channel. */
@FunctionalInterface
public interface ChannelNonceProvider {
    BigInteger allocate(String payee, String channelId);
}

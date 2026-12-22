package com.okx.app.intent.channel;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.util.UUID;

/** UUID-v4 nonce source, interpreted as an unsigned 128-bit integer. */
public final class UuidChannelNonceProvider implements ChannelNonceProvider {
    @Override
    public BigInteger allocate(String payee, String channelId) {
        UUID uuid = UUID.randomUUID();
        byte[] bytes = ByteBuffer.allocate(16)
                .putLong(uuid.getMostSignificantBits())
                .putLong(uuid.getLeastSignificantBits())
                .array();
        return new BigInteger(1, bytes);
    }
}

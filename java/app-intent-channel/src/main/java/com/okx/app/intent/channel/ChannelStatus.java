package com.okx.app.intent.channel;

import com.okx.app.protocol.PaymentReceipt;

import java.math.BigInteger;

/** Seller view combining Facilitator status with local voucher and billing state. */
public record ChannelStatus(
        String offerId,
        String channelId,
        String payer,
        String payee,
        BigInteger deposit,
        BigInteger lastAccepted,
        BigInteger settledOnChain,
        BigInteger spent,
        long units,
        ChannelStateStore.ChannelState.State state,
        PaymentReceipt receipt,
        String upstreamState,
        BigInteger upstreamSettledOnChain,
        String upstreamReference,
        boolean upstreamAvailable,
        boolean projectionLagging) {

    public ChannelStatus(String offerId, String channelId, String payer, String payee,
                         BigInteger deposit, BigInteger lastAccepted, BigInteger settledOnChain,
                         BigInteger spent, long units, ChannelStateStore.ChannelState.State state,
                         PaymentReceipt receipt) {
        this(offerId, channelId, payer, payee, deposit, lastAccepted, settledOnChain, spent,
                units, state, receipt, null, null, null, false, false);
    }
}

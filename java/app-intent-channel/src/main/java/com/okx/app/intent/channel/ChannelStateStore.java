package com.okx.app.intent.channel;

import com.okx.app.protocol.PaymentOffer;
import com.okx.app.protocol.PaymentReceipt;

import java.math.BigInteger;
import java.util.Optional;

/** Seller-side channel state required for voucher monotonicity and local billing. */
public interface ChannelStateStore {
    Optional<ChannelState> find(String channelId);
    boolean saveIfAbsent(ChannelState state);
    boolean replace(String channelId, long expectedVersion, ChannelState next);

    record ChannelState(String channelId, String offerId, String payer, String payee,
                        String token, String escrow, long chainId, String authorizedSigner,
                        BigInteger deposit, BigInteger lastAccepted, String lastSignature,
                        BigInteger settledOnChain, BigInteger spent, long units,
                        State state, long version, CloseAttempt closeAttempt) {
        public enum State { OPEN, CLOSING, CLOSED }

        /** Source compatibility for existing stores; absent evidence never authorizes a close. */
        public ChannelState(String channelId, String offerId, String payer, String payee,
                            String token, String escrow, long chainId, String authorizedSigner,
                            BigInteger deposit, BigInteger lastAccepted, String lastSignature,
                            BigInteger settledOnChain, BigInteger spent, long units,
                            State state, long version) {
            this(channelId, offerId, payer, payee, token, escrow, chainId, authorizedSigner,
                    deposit, lastAccepted, lastSignature, settledOnChain, spent, units,
                    state, version, null);
        }

        public ChannelState withCloseAttempt(CloseAttempt attempt) {
            return new ChannelState(channelId, offerId, payer, payee, token, escrow, chainId,
                    authorizedSigner, deposit, lastAccepted, lastSignature, settledOnChain,
                    spent, units, state, version, attempt);
        }
    }

    /** Persist with ChannelState. No private key or Seller signature is needed for recovery. */
    record CloseAttempt(PaymentOffer offer, String cumulativeAmount, PaymentReceipt receipt) {}
}

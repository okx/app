package com.okx.app.intent.channel;

import com.okx.app.crypto.ChannelCrypto;
import com.okx.app.crypto.EvmPrivateKeySigner;
import com.okx.app.protocol.PaymentOffer;

import java.util.Objects;

/** Development signer backed by a caller-supplied secp256k1 key. */
public final class PrivateKeyChannelPayeeSigner implements ChannelPayeeSigner {
    private final EvmPrivateKeySigner signer;

    public PrivateKeyChannelPayeeSigner(String privateKeyHex) {
        this(new EvmPrivateKeySigner(privateKeyHex));
    }

    private PrivateKeyChannelPayeeSigner(EvmPrivateKeySigner signer) {
        this.signer = Objects.requireNonNull(signer);
    }

    public static PrivateKeyChannelPayeeSigner ephemeral() {
        return new PrivateKeyChannelPayeeSigner(EvmPrivateKeySigner.ephemeral());
    }

    public PrivateKeyChannelPayeeSigner verifyAddress(String expected) {
        if (expected != null && !expected.isBlank()
                && !address().equalsIgnoreCase(expected)) {
            throw new IllegalStateException("channel payee key does not match PAY_TO_ADDRESS");
        }
        return this;
    }

    @Override public String address() { return signer.address(); }

    @Override
    public String signSettleAuthorization(String channelId, String cumulativeAmount,
                                          String nonce, String deadline,
                                          PaymentOffer.Eip712Domain domain) {
        return signer.signDigest(ChannelCrypto.settleAuthorizationDigest(
                channelId, cumulativeAmount, nonce, deadline, domain));
    }

    @Override
    public String signCloseAuthorization(String channelId, String cumulativeAmount,
                                         String nonce, String deadline,
                                         PaymentOffer.Eip712Domain domain) {
        return signer.signDigest(ChannelCrypto.closeAuthorizationDigest(
                channelId, cumulativeAmount, nonce, deadline, domain));
    }
}

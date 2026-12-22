package com.okx.app.intent.channel;

import com.okx.app.crypto.ChannelCrypto;
import com.okx.app.crypto.EvmSignatureVerifier;
import com.okx.app.protocol.PaymentOffer;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ChannelPayeeSignerTest {
    private static final String CHANNEL_ID = "0x" + "ab".repeat(32);
    private static final String ESCROW = "0x5E550002e64FaF79B41D89fE8439eEb1be66CE3b";
    private static final PaymentOffer.Eip712Domain DOMAIN =
            new PaymentOffer.Eip712Domain(
                    "EVM Payment Channel", "1", 196, ESCROW, null);

    @Test
    void ephemeralSignerProducesRecoverableSettleAndCloseAuthorizations() {
        PrivateKeyChannelPayeeSigner signer = PrivateKeyChannelPayeeSigner.ephemeral();
        String settle = signer.signSettleAuthorization(
                CHANNEL_ID, "5", "42", "1900000000", DOMAIN);
        String close = signer.signCloseAuthorization(
                CHANNEL_ID, "5", "43", "1900000001", DOMAIN);

        EvmSignatureVerifier.verify(ChannelCrypto.settleAuthorizationDigest(
                CHANNEL_ID, "5", "42", "1900000000", DOMAIN), settle, signer.address());
        EvmSignatureVerifier.verify(ChannelCrypto.closeAuthorizationDigest(
                CHANNEL_ID, "5", "43", "1900000001", DOMAIN), close, signer.address());
        assertThat(settle).hasSize(132);
        assertThat(close).hasSize(132);
    }
}

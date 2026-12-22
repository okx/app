package com.okx.app.crypto;

import com.okx.app.protocol.PaymentOffer;
import com.okx.app.protocol.credential.SubscriptionCredential;
import org.junit.jupiter.api.Test;
import org.web3j.crypto.Hash;
import org.web3j.utils.Numeric;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class CryptoParityTest {
    @Test
    void subscriptionTermsTypeHashMatchesExistingContractVector() {
        assertThat(SubscriptionCrypto.TERMS_TYPE).doesNotContain("planId");
        assertThat(Numeric.toHexString(Hash.sha3(
                SubscriptionCrypto.TERMS_TYPE.getBytes(StandardCharsets.UTF_8))))
                .isEqualTo("0xa5223de56e7694cf776c7d4f74c0323f42bf9e65655fe49affefbdfd40ec97ae");
    }

    @Test
    void subscriptionPlanIdUsesCanonicalBackendBytes32() {
        assertThat(SubscriptionPlanId.canonical("demo-basic"))
                .isEqualTo("0x7343d8463f25dc0d052faf02bea9b87532d9042bf086d8db8e78aff244a56b76");
        assertThat(SubscriptionPlanId.canonical("0x" + "AB".repeat(32)))
                .isEqualTo("0x" + "ab".repeat(32));
    }

    @Test
    void subscriptionDigestIsDeterministic() {
        SubscriptionCredential.SubscriptionTerms terms = new SubscriptionCredential.SubscriptionTerms(
                address(1), address(2), address(3), address(4), "5000000", 2592000,
                12, 1700000000, 1, "5000000", 1700086400,
                bytes32(10), bytes32(11), 2, bytes32(0), 0, 0, "basic");
        assertThat(SubscriptionCrypto.termsDigest(terms, 196, address(9)))
                .isEqualTo(SubscriptionCrypto.termsDigest(terms, 196, address(9)))
                .hasSize(32);
    }

    @Test
    void channelIdAndVoucherDigestAreDeterministic() {
        String channelId = ChannelCrypto.channelId(address(1), address(2), address(3),
                bytes32(4), address(5), address(6), 196);
        assertThat(channelId).hasSize(66);
        assertThat(ChannelCrypto.openAuthorizationNonce(address(1), address(2), address(3),
                bytes32(4), address(5))).hasSize(66);
        assertThat(ChannelCrypto.voucherDigest(channelId, "100", "EVM Payment Channel", "1",
                196, address(6))).hasSize(32);
    }

    @Test
    void usdgReceiveAuthorizationDomainMatchesOnChainVector() {
        ChannelCrypto.OpenAuthorizationDiagnostics diagnostics =
                ChannelCrypto.openAuthorizationDiagnostics(
                        address(1), address(2), "20", 0, 1_800_000_000L, bytes32(3),
                        new PaymentOffer.Eip712Domain("Global Dollar", "1", 196,
                                "0x4ae46a509f6b1d9056937ba4500cb143933d2dc8", null));

        assertThat(diagnostics.domainSeparator())
                .isEqualTo("0x415f0706e345fcaf25d5be24c4fd7830d0054fc5742c51a0db9319c759bd3743");
        assertThat(diagnostics.authorizationTypeHash())
                .isEqualTo("0xd099cc98ef71107a616c4f0f941f04c322d8e254fe26b3c6668db87aae413de8");
        assertThat(diagnostics.authorizationStructHash()).hasSize(66);
        assertThat(diagnostics.eip712Digest()).hasSize(66);
    }

    private static String address(int value) { return "0x" + String.format("%040x", value); }

    @Test void subscriptionCreateImmediateAndPeriodEndMatchTypescriptGoldenDigests() {
        String[] digests = { "0x338e25dc629d3745b5bd9132cd998efe46249382588791073d421a033a319c82",
                "0xf43b4e7b3492e8a755582369a17fee30e02181293fa902813652d3d9bb499839",
                "0xf952f287722b356642a1db7fb3493b3dd1656c96b19d3aac188799240fdd9003" };
        var signer = EvmPrivateKeySigner.ephemeral();
        for (int code = 0; code <= 2; code++) {
            var terms = new SubscriptionCredential.SubscriptionTerms(address(1), address(2), address(3), address(4),
                    "5000000", 2592000, 12, 1700000000, 1, "5000000", 1700086400,
                    bytes32(10), bytes32(11), 2, bytes32(code == 0 ? 0 : 12), code, 0, "basic");
            byte[] digest = SubscriptionCrypto.termsDigest(terms, 196, address(9));
            assertThat(Numeric.toHexString(digest)).isEqualTo(digests[code]);
            EvmSignatureVerifier.verify(digest, signer.signDigest(digest), signer.address());
        }
    }
    private static String bytes32(int value) { return "0x" + String.format("%064x", value); }
}

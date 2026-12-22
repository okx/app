package com.okx.app.core;

import com.okx.app.protocol.PaymentChallenge;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AppChallengeSignerTest {
    @Test
    void matchesTheTypeScriptAndRustHmacTuple() {
        PaymentChallenge challenge = new PaymentChallenge("pending", "api.merchant.com", "app/1",
                "evm", "charge", Instant.parse("2026-07-10T12:05:00Z"),
                "eyJvZmZlcklkIjoibzEifQ", "eyJhbW91bnQiOiIxMDAwMDAwIn0");

        assertThat(AppChallengeSigner.utf8("seller-secret").sign(challenge))
                .isEqualTo("HJNfZhIRzugbL2nl8Vkvvi0CNlurg9fKm_VYjlFY_Mk");
    }

    @Test
    void bindsEveryChallengeFieldAndAcceptsPreviousRotationKey() {
        AppChallengeSigner oldSigner = AppChallengeSigner.utf8("old-secret");
        PaymentChallenge unsigned = new PaymentChallenge("pending", "merchant.test", "app/1",
                "evm", "charge", Instant.parse("2026-01-01T00:05:00Z"),
                "opaque", "request");
        PaymentChallenge signed = withId(unsigned, oldSigner.sign(unsigned));

        assertThat(AppChallengeSigner.utf8("new-secret", "old-secret").verify(signed)).isTrue();
        assertThat(AppChallengeSigner.utf8("new-secret").verify(signed)).isFalse();
        assertThat(AppChallengeSigner.utf8("old-secret").verify(new PaymentChallenge(
                signed.id(), signed.realm(), signed.protocol(), signed.method(), signed.intent(),
                signed.expires(), signed.opaque(), "tampered"))).isFalse();
    }

    @Test
    void byteArrayKeysAreDefensivelyCopied() {
        byte[] key = "stable-secret".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        AppChallengeSigner signer = new AppChallengeSigner(List.of(key));
        PaymentChallenge unsigned = new PaymentChallenge("pending", "merchant.test", "app/1",
                "evm", "charge", Instant.parse("2026-01-01T00:05:00Z"),
                "opaque", "request");
        PaymentChallenge signed = withId(unsigned, signer.sign(unsigned));
        key[0] ^= 1;

        assertThat(signer.verify(signed)).isTrue();
    }

    private static PaymentChallenge withId(PaymentChallenge challenge, String id) {
        return new PaymentChallenge(id, challenge.realm(), challenge.protocol(), challenge.method(),
                challenge.intent(), challenge.expires(), challenge.opaque(), challenge.request());
    }
}

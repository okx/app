package com.okx.app.protocol;

import com.okx.app.protocol.credential.PaymentCredential;

import java.time.Instant;

public record PaymentMandate(
        String protocol,
        OfferRef offerRef,
        String payer,
        PaymentCredential credential,
        Instant signedAt,
        PaymentChallenge challenge,
        String source) {

    public PaymentMandate(String protocol, OfferRef offerRef, String payer,
                          PaymentCredential credential, Instant signedAt, PaymentChallenge challenge) {
        this(protocol, offerRef, payer, credential, signedAt, challenge, null);
    }

    /** Backward-compatible constructor for legacy/internal mandates without a canonical challenge. */
    public PaymentMandate(String protocol, OfferRef offerRef, String payer,
                          PaymentCredential credential, Instant signedAt) {
        this(protocol, offerRef, payer, credential, signedAt, null, null);
    }

    public PaymentMandate {
        if (protocol == null) protocol = Protocol.VERSION;
        if (!Protocol.VERSION.equals(protocol)) {
            throw new IllegalArgumentException("protocol must be " + Protocol.VERSION);
        }
        Protocol.required(offerRef, "offerRef");
        Protocol.required(payer, "payer");
        Protocol.required(credential, "credential");
        Protocol.required(signedAt, "signedAt");
    }

    public record OfferRef(String offerId, String offerHash) {
        public OfferRef {
            Protocol.required(offerId, "offerRef.offerId");
            Protocol.required(offerHash, "offerRef.offerHash");
        }
    }
}

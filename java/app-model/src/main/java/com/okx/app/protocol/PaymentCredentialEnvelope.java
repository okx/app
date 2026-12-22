package com.okx.app.protocol;

import com.fasterxml.jackson.databind.JsonNode;

/** Decoded current APP/1 {@code Authorization: Payment <base64url-json>} value. */
public record PaymentCredentialEnvelope(
        PaymentChallenge challenge,
        String source,
        JsonNode payload) {

    public PaymentCredentialEnvelope {
        Protocol.required(challenge, "credential.challenge");
        Protocol.required(payload, "credential.payload");
    }
}

package com.okx.app.protocol.credential;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.okx.app.protocol.Protocol;

public record Eip3009Credential(
        String from,
        String to,
        String value,
        long validAfter,
        long validBefore,
        String nonce,
        int v,
        String r,
        String s) implements PaymentCredential {

    public static final String KIND = "eip3009";

    public Eip3009Credential {
        Protocol.required(from, "credential.from");
        Protocol.required(to, "credential.to");
        Protocol.amount(value, "credential.value");
        Protocol.required(nonce, "credential.nonce");
        Protocol.required(r, "credential.r");
        Protocol.required(s, "credential.s");
        if (validAfter < 0 || validBefore <= validAfter) {
            throw new IllegalArgumentException("invalid EIP-3009 validity window");
        }
    }

    @Override
    @com.fasterxml.jackson.annotation.JsonIgnore
    public String kind() {
        return KIND;
    }

    public String signature() {
        return r + s.substring(2) + String.format("%02x", v);
    }
}

package com.okx.app.protocol.credential;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.okx.app.protocol.Protocol;

public record Permit2Credential(
        String permit2Address,
        Permitted permitted,
        String spender,
        String nonce,
        long deadline,
        String signature,
        Witness witness) implements PaymentCredential {

    public static final String KIND = "permit2";

    public Permit2Credential {
        Protocol.required(permit2Address, "credential.permit2Address");
        Protocol.required(permitted, "credential.permitted");
        Protocol.required(spender, "credential.spender");
        Protocol.amount(nonce, "credential.nonce");
        Protocol.required(signature, "credential.signature");
        if (deadline < 1) throw new IllegalArgumentException("credential.deadline must be positive");
    }

    @Override
    @com.fasterxml.jackson.annotation.JsonIgnore
    public String kind() {
        return KIND;
    }

    public record Permitted(String token, String amount) {
        public Permitted {
            Protocol.required(token, "permitted.token");
            Protocol.amount(amount, "permitted.amount");
        }
    }

    public record Witness(String to, String facilitator, long validAfter) {
        public Witness {
            Protocol.required(to, "witness.to");
            if (validAfter < 0) throw new IllegalArgumentException("witness.validAfter must not be negative");
        }
    }
}

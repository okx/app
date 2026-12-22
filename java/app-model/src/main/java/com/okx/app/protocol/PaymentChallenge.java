package com.okx.app.protocol;

import java.time.Instant;

/** Current APP/1 {@code WWW-Authenticate: Payment} challenge fields. */
public record PaymentChallenge(
        String id,
        String realm,
        String protocol,
        String method,
        String intent,
        Instant expires,
        String opaque,
        String request) {

    public PaymentChallenge {
        Protocol.required(id, "challenge.id");
        Protocol.required(realm, "challenge.realm");
        if (protocol == null) protocol = Protocol.VERSION;
        if (!Protocol.VERSION.equals(protocol)) throw new IllegalArgumentException("unsupported challenge protocol");
        if (method == null) method = "evm";
        if (!"evm".equals(method)) throw new IllegalArgumentException("unsupported challenge method");
        Protocol.required(intent, "challenge.intent");
        Protocol.required(expires, "challenge.expires");
        Protocol.required(opaque, "challenge.opaque");
        Protocol.required(request, "challenge.request");
    }
}

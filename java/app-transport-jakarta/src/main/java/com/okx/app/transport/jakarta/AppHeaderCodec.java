package com.okx.app.transport.jakarta;

import com.okx.app.protocol.JsonSupport;
import com.okx.app.protocol.PaymentChallenge;
import com.okx.app.protocol.PaymentCredentialEnvelope;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** Base64url JSON codec used by the APP HTTP binding. */
public final class AppHeaderCodec {
    private final CanonicalAppCodec canonical = new CanonicalAppCodec();

    public String encode(Object value) {
        try {
            byte[] json = JsonSupport.MAPPER.writeValueAsBytes(value);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(json);
        } catch (IOException e) {
            throw new IllegalArgumentException("unable to encode APP header", e);
        }
    }

    public <T> T decode(String value, Class<T> type) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("APP header is blank");
        try {
            byte[] json = Base64.getUrlDecoder().decode(value.getBytes(StandardCharsets.US_ASCII));
            return JsonSupport.MAPPER.readValue(json, type);
        } catch (IllegalArgumentException | IOException e) {
            throw new IllegalArgumentException("invalid APP header", e);
        }
    }

    /** Parse the current {@code WWW-Authenticate: Payment ...} binding. */
    public PaymentChallenge decodeChallenge(String value) {
        return canonical.parseChallengeHeader(value);
    }

    /** Parse the current {@code Authorization: Payment <base64url-json>} binding. */
    public PaymentCredentialEnvelope decodeAuthorization(String value) {
        return canonical.credential(value);
    }
}

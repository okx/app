package com.okx.app.facilitator;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.Map;

/** Generates the existing OKX HMAC-SHA256 API authentication headers. */
public final class OkxAuth {
    private static final DateTimeFormatter TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'")
                    .withZone(ZoneOffset.UTC);

    private final String apiKey;
    private final byte[] secretKey;
    private final String passphrase;
    private final Clock clock;

    public OkxAuth(String apiKey, String secretKey, String passphrase) {
        this(apiKey, secretKey, passphrase, Clock.systemUTC());
    }

    OkxAuth(String apiKey, String secretKey, String passphrase, Clock clock) {
        this.apiKey = required(apiKey, "apiKey");
        this.secretKey = required(secretKey, "secretKey").getBytes(StandardCharsets.UTF_8);
        this.passphrase = required(passphrase, "passphrase");
        this.clock = clock;
    }

    public Map<String, String> headers(String method, String path, String body) {
        String timestamp = TIMESTAMP.format(clock.instant());
        String content = body == null ? "" : body;
        String prehash = timestamp + method + path + content;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secretKey, "HmacSHA256"));
            String signature = Base64.getEncoder().encodeToString(
                    mac.doFinal(prehash.getBytes(StandardCharsets.UTF_8)));
            return Map.of(
                    "OK-ACCESS-KEY", apiKey,
                    "OK-ACCESS-SIGN", signature,
                    "OK-ACCESS-TIMESTAMP", timestamp,
                    "OK-ACCESS-PASSPHRASE", passphrase,
                    "Content-Type", "application/json");
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 is unavailable", e);
        }
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}

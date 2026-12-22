package com.okx.app.core;

import com.okx.app.protocol.PaymentChallenge;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;

/** HMAC-SHA256 binding for canonical APP/1 challenges, with verification-key rotation. */
public final class AppChallengeSigner {
    private static final String HMAC = "HmacSHA256";
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();
    private final List<byte[]> keys;

    public AppChallengeSigner(byte[] key) {
        this(List.of(key));
    }

    public AppChallengeSigner(List<byte[]> keys) {
        if (keys == null || keys.isEmpty() || keys.stream().anyMatch(key -> key == null || key.length == 0)) {
            throw new IllegalArgumentException("at least one non-empty challenge key is required");
        }
        this.keys = keys.stream().map(byte[]::clone).toList();
    }

    public static AppChallengeSigner utf8(String activeKey, String... previousKeys) {
        java.util.ArrayList<byte[]> values = new java.util.ArrayList<>();
        values.add(required(activeKey).getBytes(StandardCharsets.UTF_8));
        if (previousKeys != null) {
            for (String key : previousKeys) {
                if (key != null && !key.isBlank()) values.add(key.getBytes(StandardCharsets.UTF_8));
            }
        }
        return new AppChallengeSigner(values);
    }

    /** Secure process-local default; callers needing restart continuity must inject stable keys. */
    public static AppChallengeSigner ephemeral() {
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        return new AppChallengeSigner(key);
    }

    public String sign(PaymentChallenge challenge) {
        return ENCODER.encodeToString(hmac(keys.get(0), input(challenge)));
    }

    public boolean verify(PaymentChallenge challenge) {
        final byte[] supplied;
        try {
            supplied = DECODER.decode(challenge.id());
        } catch (IllegalArgumentException error) {
            return false;
        }
        byte[] input = input(challenge);
        for (byte[] key : keys) {
            if (MessageDigest.isEqual(supplied, hmac(key, input))) return true;
        }
        return false;
    }

    private static byte[] input(PaymentChallenge challenge) {
        return String.join("|", challenge.protocol(), challenge.realm(), challenge.method(),
                challenge.intent(), challenge.request(), challenge.expires().toString(), challenge.opaque())
                .getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] hmac(byte[] key, byte[] input) {
        try {
            Mac mac = Mac.getInstance(HMAC);
            mac.init(new SecretKeySpec(key, HMAC));
            return mac.doFinal(input);
        } catch (Exception error) {
            throw new IllegalStateException("unable to bind APP challenge", error);
        }
    }

    private static String required(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("challenge key is required");
        return value;
    }
}

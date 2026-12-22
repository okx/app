package com.okx.app.core;

import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.okx.app.protocol.JsonSupport;
import com.okx.app.protocol.PaymentMandate;
import com.okx.app.protocol.PaymentReceipt;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Receipt and the original authorization identity, persisted under the stable business key. */
public record PaymentAttempt(PaymentReceipt receipt, String credentialDigest, String payer) {
    private static final ObjectMapper MAPPER = JsonSupport.MAPPER.copy()
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);

    public PaymentAttempt {
        Objects.requireNonNull(receipt, "receipt");
    }

    /** Seller-generated signedAt is metadata, not part of the Buyer's signed authorization. */
    public static String digest(PaymentContext context, PaymentMandate mandate) throws IOException {
        Map<String, Object> identity = new LinkedHashMap<>();
        identity.put("offer", context.offer());
        identity.put("offerRef", mandate.offerRef());
        identity.put("protocol", mandate.protocol());
        identity.put("payer", mandate.payer());
        identity.put("source", mandate.source());
        identity.put("credentialKind", mandate.credential().kind());
        identity.put("credential", mandate.credential());
        identity.put("challenge", mandate.challenge());
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(MAPPER.writeValueAsBytes(identity)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    public void requireIdentity(String digest, String currentPayer) {
        if (credentialDigest == null || payer == null) {
            throw new PaymentException("APP_PAYMENT_ATTEMPT_UNBOUND",
                    "recorded payment has no credential identity; trusted read-only reconciliation is required");
        }
        if (!credentialDigest.equals(digest) || !payer.equals(currentPayer)) {
            throw new PaymentException("APP_PAYMENT_CREDENTIAL_MISMATCH",
                    "credential does not match the original payment attempt");
        }
    }

    public PaymentAttempt withReceipt(PaymentReceipt current) {
        return new PaymentAttempt(current, credentialDigest, payer);
    }
}

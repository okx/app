package com.okx.app.protocol;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record PaymentReceipt(
        String protocol,
        String offerId,
        Status status,
        String settledAmount,
        OnchainInfo onchain,
        AccessToken accessToken,
        Failure failure,
        String signature,
        Instant issuedAt) {

    public PaymentReceipt {
        if (protocol == null) protocol = Protocol.VERSION;
        if (!Protocol.VERSION.equals(protocol)) {
            throw new IllegalArgumentException("protocol must be " + Protocol.VERSION);
        }
        Protocol.required(offerId, "offerId");
        Protocol.required(status, "status");
        Protocol.required(issuedAt, "issuedAt");
    }

    public enum Status { success, pending, failed, timeout }
    public record OnchainInfo(String txHash, Long blockNumber, Long confirmations) {}
    public record AccessToken(String id, String kind, Instant expiresAt) {}
    public record Failure(String code, String message) {}
}

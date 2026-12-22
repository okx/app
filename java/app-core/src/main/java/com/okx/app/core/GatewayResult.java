package com.okx.app.core;

import com.okx.app.protocol.PaymentReceipt;

import java.time.Instant;
import java.util.Map;

public record GatewayResult(
        PaymentReceipt.Status status,
        String payer,
        String amount,
        String transactionHash,
        Long blockNumber,
        Long confirmations,
        String reference,
        String accessKind,
        String errorCode,
        String errorMessage,
        Map<String, String> metadata) {

    public GatewayResult(PaymentReceipt.Status status, String payer, String amount,
                         String transactionHash, Long blockNumber, Long confirmations,
                         String reference, String accessKind, String errorCode,
                         String errorMessage) {
        this(status, payer, amount, transactionHash, blockNumber, confirmations,
                reference, accessKind, errorCode, errorMessage, Map.of());
    }

    public GatewayResult {
        metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
    }

    public PaymentReceipt toReceipt(String offerId) {
        return toReceipt(offerId, amount);
    }

    /** Builds a receipt with an operation-aware amount while preserving the Gateway result. */
    public PaymentReceipt toReceipt(String offerId, String receiptAmount) {
        PaymentReceipt.OnchainInfo onchain = transactionHash == null ? null
                : new PaymentReceipt.OnchainInfo(transactionHash, blockNumber, confirmations);
        PaymentReceipt.AccessToken access = reference == null || accessKind == null ? null
                : new PaymentReceipt.AccessToken(reference, accessKind, null);
        PaymentReceipt.Failure failure = errorCode == null ? null
                : new PaymentReceipt.Failure(errorCode, errorMessage == null ? errorCode : errorMessage);
        return new PaymentReceipt(null, offerId, status, receiptAmount, onchain,
                access, failure, null, Instant.now());
    }
}

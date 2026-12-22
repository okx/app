package com.okx.app.protocol;

import com.okx.app.protocol.credential.Eip3009Credential;

/**
 * The Seller signs the EIP-3009 authorization and sends it with the original
 * payment ID, refund ID and amount. The Buyer does not sign a new mandate.
 */
public record RefundRequest(
        String originOfferId,
        String refundOfferId,
        String amount,
        String reason,
        Eip3009Credential payload,
        Boolean syncSettle) {

    public RefundRequest {
        Protocol.required(originOfferId, "refund.originOfferId");
        Protocol.required(refundOfferId, "refund.refundOfferId");
        Protocol.amount(amount, "refund.amount");
        Protocol.required(payload, "refund.payload");
    }
}

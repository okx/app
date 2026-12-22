package com.okx.app.protocol.credential;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.okx.app.protocol.Protocol;

public record ChannelVoucherCredential(
        String action,
        String channelId,
        String cumulativeAmount,
        long seq,
        String signature,
        String transactionHash,
        Eip3009Credential authorization,
        String salt,
        String authorizedSigner,
        String additionalDeposit,
        String topUpSalt,
        String payeeSignature,
        String nonce,
        String deadline) implements PaymentCredential {

    public static final String KIND = "channel-voucher";

    public ChannelVoucherCredential {
        Protocol.required(action, "credential.action");
        if (seq < 0) throw new IllegalArgumentException("credential.seq must not be negative");
    }

    /** Backward-compatible constructor for open and locally accepted voucher credentials. */
    public ChannelVoucherCredential(String action, String channelId, String cumulativeAmount,
                                    long seq, String signature, String transactionHash,
                                    Eip3009Credential authorization, String salt,
                                    String authorizedSigner) {
        this(action, channelId, cumulativeAmount, seq, signature, transactionHash,
                authorization, salt, authorizedSigner, null, null, null, null, null);
    }

    @Override
    @com.fasterxml.jackson.annotation.JsonIgnore
    public String kind() {
        return KIND;
    }
}

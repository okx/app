package com.okx.app.protocol.credential;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.okx.app.protocol.Protocol;

public record SubscriptionCredential(
        long chainIndex,
        SubscriptionTerms terms,
        PermitSingle permit,
        String termsSignature,
        String permitSignature,
        boolean syncSettle) implements PaymentCredential {

    public static final String KIND = "subscription";

    public SubscriptionCredential {
        if (chainIndex < 1) throw new IllegalArgumentException("credential.chainIndex must be positive");
        Protocol.required(terms, "credential.terms");
        Protocol.required(permit, "credential.permit");
        Protocol.required(termsSignature, "credential.termsSignature");
        Protocol.required(permitSignature, "credential.permitSignature");
    }

    @Override
    @com.fasterxml.jackson.annotation.JsonIgnore
    public String kind() {
        return KIND;
    }

    public record PermitDetails(String token, String amount, long expiration, long nonce) {
        public PermitDetails {
            Protocol.required(token, "permit.details.token");
            Protocol.amount(amount, "permit.details.amount");
        }
    }

    public record PermitSingle(PermitDetails details, String spender, String sigDeadline) {
        public PermitSingle {
            Protocol.required(details, "permit.details");
            Protocol.required(spender, "permit.spender");
            Protocol.amount(sigDeadline, "permit.sigDeadline");
        }
    }

    public record SubscriptionTerms(
            String payer,
            String merchant,
            String facilitator,
            String token,
            String amountPerPeriod,
            long periodSec,
            int maxPeriods,
            long startAt,
            int initialChargePeriods,
            String initialChargeAmount,
            long termsDeadline,
            String permitHash,
            String salt,
            int planTier,
            String changeFromSubId,
            int changeEffectiveAt,
            int periodMode,
            String planId) {
        public SubscriptionTerms {
            Protocol.required(payer, "terms.payer");
            Protocol.required(merchant, "terms.merchant");
            Protocol.required(facilitator, "terms.facilitator");
            Protocol.required(token, "terms.token");
            Protocol.amount(amountPerPeriod, "terms.amountPerPeriod");
            Protocol.amount(initialChargeAmount, "terms.initialChargeAmount");
            Protocol.required(permitHash, "terms.permitHash");
            Protocol.required(salt, "terms.salt");
        }
    }
}

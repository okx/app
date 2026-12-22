package com.okx.app.protocol.intent;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.okx.app.protocol.Protocol;

import java.time.Instant;
import java.util.List;

public record SubscriptionIntent(
        String amountPerPeriod,
        AmountMode amountMode,
        long periodSec,
        PeriodMode periodMode,
        int maxPeriods,
        Instant startAt,
        String contract,
        Plan plan,
        InitialCharge initialCharge,
        RefundPolicy refundPolicy,
        String memo,
        ChangeFrom changeFrom) implements PaymentIntent {

    public SubscriptionIntent(String amountPerPeriod, AmountMode amountMode, long periodSec,
                              PeriodMode periodMode, int maxPeriods, Instant startAt, String contract,
                              Plan plan, InitialCharge initialCharge, RefundPolicy refundPolicy, String memo) {
        this(amountPerPeriod, amountMode, periodSec, periodMode, maxPeriods, startAt, contract,
                plan, initialCharge, refundPolicy, memo, null);
    }

    public static final String KIND = "subscription";

    public SubscriptionIntent {
        Protocol.amount(amountPerPeriod, "intent.amountPerPeriod");
        Protocol.required(amountMode, "intent.amountMode");
        Protocol.required(periodMode, "intent.periodMode");
        // Calendar months vary in length. Their wire representation requires periodSec = 0.
        if (periodMode == PeriodMode.calendar_month) {
            if (periodSec != 0) {
                throw new IllegalArgumentException(
                        "intent.periodSec must be 0 when periodMode is calendar_month");
            }
        } else if (periodSec < 1) {
            throw new IllegalArgumentException(
                    "intent.periodSec must be positive when periodMode is fixed_seconds");
        }
        if (maxPeriods < 1) throw new IllegalArgumentException("intent.maxPeriods must be positive");
        Protocol.required(startAt, "intent.startAt");
        Protocol.required(contract, "intent.contract");
        Protocol.required(refundPolicy, "intent.refundPolicy");
        Protocol.required(plan, "intent.plan");
    }

    @Override
    @com.fasterxml.jackson.annotation.JsonIgnore
    public String kind() {
        return KIND;
    }

    public enum AmountMode { fixed, max }
    public enum RefundPolicy { no_prorate, pro_rated }
    public enum PeriodMode { fixed_seconds, calendar_month }

    public enum ChangeEffectiveAt {
        immediate(1), period_end(2);
        private final int code;
        ChangeEffectiveAt(int code) { this.code = code; }
        public int code() { return code; }
    }

    public record ChangeFrom(String fromSubId, ChangeEffectiveAt effectiveAt) {
        public ChangeFrom {
            if (fromSubId == null || !fromSubId.matches("(?i)^0x[0-9a-f]{64}$") || fromSubId.matches("(?i)^0x0{64}$")) {
                throw new IllegalArgumentException("changeFrom.fromSubId must be a non-zero bytes32");
            }
            Protocol.required(effectiveAt, "changeFrom.effectiveAt");
        }
    }

    public record Plan(String planId, String name, String description,
                       Integer tier, List<String> features) {
        public Plan {
            if (planId == null || !planId.matches("(?i)^0x[0-9a-f]{64}$")) {
                throw new IllegalArgumentException("plan.planId must be a bytes32 hex value");
            }
            if (tier == null || tier < 0 || tier > 255) {
                throw new IllegalArgumentException("plan.tier must be between 0 and 255");
            }
            features = features == null ? List.of() : List.copyOf(features);
        }
    }

    public record InitialCharge(int periodCount, String totalAmount,
                                boolean coversFirstPeriods) {
        public InitialCharge {
            if (periodCount < 1) throw new IllegalArgumentException("periodCount must be positive");
            Protocol.amount(totalAmount, "initialCharge.totalAmount");
            if (!coversFirstPeriods) {
                throw new IllegalArgumentException("coversFirstPeriods must be true");
            }
        }
    }
}

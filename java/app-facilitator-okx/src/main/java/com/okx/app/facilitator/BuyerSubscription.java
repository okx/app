package com.okx.app.facilitator;

import com.fasterxml.jackson.databind.JsonNode;

/** Authoritative buyer subscription row returned by APP/1 {@code /subscription/list}. */
public record BuyerSubscription(
        String offerId,
        String subId,
        long chainIndex,
        int state,
        String payer,
        String token,
        String amountPerPeriod,
        long periodSec,
        int periodMode,
        int maxPeriods,
        long startAt,
        long billingAnchorAt,
        int initialChargePeriods,
        String initialChargeAmount,
        int lastChargedPeriod,
        String totalPulled,
        String planId,
        int planTier,
        String changedToSubId,
        boolean isActive,
        boolean serviceEnded,
        int currentPeriod,
        int elapsedPeriods,
        Long nextChargeableAt,
        /** Optional upstream change metadata; this view does not execute or infer a plan change. */
        JsonNode pendingChange) {

    /** Preserve the original constructor for integrations that build subscription snapshots. */
    public BuyerSubscription(String offerId, String subId, long chainIndex, int state,
                             String payer, String token, String amountPerPeriod, long periodSec,
                             int periodMode, int maxPeriods, long startAt, long billingAnchorAt,
                             int initialChargePeriods, String initialChargeAmount,
                             int lastChargedPeriod, String totalPulled, String planId, int planTier,
                             String changedToSubId, boolean isActive, boolean serviceEnded,
                             int currentPeriod, int elapsedPeriods, Long nextChargeableAt) {
        this(offerId, subId, chainIndex, state, payer, token, amountPerPeriod, periodSec,
                periodMode, maxPeriods, startAt, billingAnchorAt, initialChargePeriods,
                initialChargeAmount, lastChargedPeriod, totalPulled, planId, planTier,
                changedToSubId, isActive, serviceEnded, currentPeriod, elapsedPeriods,
                nextChargeableAt, null);
    }
}

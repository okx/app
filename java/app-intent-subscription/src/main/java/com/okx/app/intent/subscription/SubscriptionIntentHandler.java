package com.okx.app.intent.subscription;

import com.okx.app.core.FacilitatorGateway;
import com.okx.app.core.GatewayCommand;
import com.okx.app.core.IntentHandler;
import com.okx.app.core.PaymentContext;
import com.okx.app.core.PaymentException;
import com.okx.app.core.PaymentOperation;
import com.okx.app.crypto.SubscriptionCrypto;
import com.okx.app.crypto.EvmSignatureVerifier;
import com.okx.app.crypto.SubscriptionPlanId;
import com.okx.app.protocol.PaymentMandate;
import com.okx.app.protocol.PaymentReceipt;
import com.okx.app.protocol.credential.SubscriptionCredential;
import com.okx.app.protocol.intent.SubscriptionIntent;

import java.io.IOException;
import java.math.BigInteger;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.web3j.utils.Numeric;

/** Subscription creation and facilitator-backed lifecycle operations already supported upstream. */
public final class SubscriptionIntentHandler implements IntentHandler {
    private static final Set<PaymentOperation> OPERATIONS = Set.of(
            PaymentOperation.PAY, PaymentOperation.CREATE, PaymentOperation.CHARGE,
            PaymentOperation.CHANGE, PaymentOperation.STATUS);
    private final FacilitatorGateway gateway;

    public SubscriptionIntentHandler(FacilitatorGateway gateway) {
        this.gateway = Objects.requireNonNull(gateway, "gateway");
    }

    @Override public String intentKind() { return SubscriptionIntent.KIND; }
    @Override public Set<String> credentialKinds() { return Set.of(SubscriptionCredential.KIND); }
    @Override public Set<PaymentOperation> operations() { return OPERATIONS; }

    @Override
    public Optional<String> attemptId(PaymentContext context, PaymentMandate mandate) {
        if (context.operation() == PaymentOperation.PAY
                || context.operation() == PaymentOperation.CREATE) {
            // PAY and CREATE are aliases for the same initial subscription mutation.
            return Optional.of(context.offer().offerId() + "::SUBSCRIPTION_CREATE");
        }
        if (context.operation() == PaymentOperation.CHANGE) {
            SubscriptionCredential credential = (SubscriptionCredential) mandate.credential();
            String fromSubId = credential.terms().changeFromSubId();
            String salt = credential.terms().salt();
            if (fromSubId != null && salt != null) {
                // One subscription can have multiple sequential changes while
                // retaining its original offerId. The signed salt separates them.
                return Optional.of(context.offer().offerId() + "::CHANGE::"
                        + fromSubId.toLowerCase(Locale.ROOT) + "::"
                        + salt.toLowerCase(Locale.ROOT));
            }
        }
        return IntentHandler.super.attemptId(context, mandate);
    }

    @Override
    public PaymentReceipt handle(PaymentContext context, PaymentMandate mandate)
            throws IOException, InterruptedException {
        SubscriptionIntent intent = (SubscriptionIntent) context.offer().intent();
        SubscriptionCredential credential = (SubscriptionCredential) mandate.credential();
        if (!credential.terms().payer().equalsIgnoreCase(mandate.payer())
                || !credential.terms().merchant().equalsIgnoreCase(context.offer().payee())
                || !credential.terms().token().equalsIgnoreCase(context.offer().asset())
                || !credential.terms().amountPerPeriod().equals(intent.amountPerPeriod())
                || credential.terms().periodSec() != intent.periodSec()
                || credential.terms().periodMode() != periodModeCode(intent.periodMode())
                || credential.terms().maxPeriods() != intent.maxPeriods()) {
            throw new PaymentException("APP_CREDENTIAL_MISMATCH",
                    "subscription terms do not match the offer");
        }
        if (context.offer().facilitator() != null
                && !credential.terms().facilitator().equalsIgnoreCase(
                        context.offer().facilitator().address())) {
            throw new PaymentException("APP_CREDENTIAL_MISMATCH",
                    "subscription terms are not bound to the offered facilitator");
        }
        boolean creationAuthorizationMustBeCurrent = context.operation() != PaymentOperation.STATUS
                && context.operation() != PaymentOperation.CHARGE;
        validateOfferTerms(context, intent, credential, creationAuthorizationMustBeCurrent);
        validatePermit(context, intent, credential, creationAuthorizationMustBeCurrent);
        return gateway.execute(new GatewayCommand(context.offer(), mandate, context.operation(),
                null, context.reference(), context.syncSettle())).toReceipt(context.offer().offerId());
    }

    @Override
    public PaymentReceipt resume(PaymentContext context, PaymentMandate mandate)
            throws IOException, InterruptedException {
        return gateway.execute(new GatewayCommand(context.offer(), mandate, PaymentOperation.STATUS,
                null, context.offer().offerId(), false)).toReceipt(context.offer().offerId());
    }

    @Override
    public PaymentReceipt resume(PaymentContext context, PaymentMandate mandate, PaymentReceipt previous)
            throws IOException, InterruptedException {
        return gateway.resume(new GatewayCommand(context.offer(), mandate, context.operation(),
                null, context.offer().offerId(), false), previous).toReceipt(context.offer().offerId());
    }

    private static void validateOfferTerms(PaymentContext context, SubscriptionIntent intent,
                                           SubscriptionCredential credential,
                                           boolean enforceCurrentDeadline) {
        SubscriptionCredential.SubscriptionTerms terms = credential.terms();
        SubscriptionIntent.Plan plan = intent.plan();
        if (plan != null) {
            // The signed tier is a required uint8. An omitted offer tier binds to zero.
            int expectedTier = plan.tier() == null ? 0 : plan.tier();
            if (!Objects.equals(SubscriptionPlanId.canonical(plan.planId()), terms.planId())
                    || expectedTier != terms.planTier()) {
                mismatch("subscription plan does not match the offer");
            }
        }
        SubscriptionIntent.InitialCharge initial = intent.initialCharge();
        int expectedPeriods = initial == null ? 0 : initial.periodCount();
        String expectedAmount = initial == null ? "0" : initial.totalAmount();
        if (terms.initialChargePeriods() != expectedPeriods
                || !expectedAmount.equals(terms.initialChargeAmount())) {
            mismatch("subscription initial charge does not match the offer");
        }
        BigInteger initialAmount = decimal(terms.initialChargeAmount(), "initialChargeAmount");
        BigInteger initialCap = decimal(terms.amountPerPeriod(), "amountPerPeriod")
                .multiply(BigInteger.valueOf(terms.initialChargePeriods()));
        if (terms.initialChargePeriods() > terms.maxPeriods()
                || initialAmount.compareTo(initialCap) > 0) {
            mismatch("subscription initial charge exceeds the signed plan cap");
        }
        long now = Instant.now().getEpochSecond();
        // Quote expiry gates NEW mutations in PaymentService. The independently
        // signed terms deadline need not end at the quote expiry (Buyer helpers
        // use expires + a signing buffer). Match Facilitator/Permit2 semantics.
        // Keep direct handler integrations fail-closed as well; a later signed
        // deadline must not make an already-expired quote usable for CREATE/CHANGE.
        if (enforceCurrentDeadline && context.offer().validBefore().isBefore(Instant.now())) {
            mismatch("subscription quote has expired");
        }
        if (terms.termsDeadline() <= 0 || (enforceCurrentDeadline && terms.termsDeadline() < now)) {
            mismatch("subscription terms authorization is expired or invalid");
        }
        boolean zeroChange = terms.changeFromSubId() != null
                && terms.changeFromSubId().matches("(?i)0x0{64}");
        if (context.operation() == PaymentOperation.CHANGE || intent.changeFrom() != null &&
                (context.operation() == PaymentOperation.CHARGE || context.operation() == PaymentOperation.STATUS)) {
            if (zeroChange || intent.changeFrom() == null ||
                    !intent.changeFrom().fromSubId().equalsIgnoreCase(terms.changeFromSubId()) ||
                    intent.changeFrom().effectiveAt().code() != terms.changeEffectiveAt()) {
                mismatch("subscription change reference/effectiveAt differs from Seller terms");
            }
        } else if (!zeroChange || terms.changeEffectiveAt() != 0 || intent.changeFrom() != null) {
            mismatch("subscription create must use NONE and a zero change reference");
        }
    }

    private static void validatePermit(PaymentContext context, SubscriptionIntent intent,
                                       SubscriptionCredential credential,
                                       boolean enforceCurrentDeadline) {
        SubscriptionCredential.PermitSingle permit = credential.permit();
        SubscriptionCredential.PermitDetails details = permit.details();
        if (!details.token().equalsIgnoreCase(context.offer().asset())
                || !permit.spender().equalsIgnoreCase(intent.contract())) {
            mismatch("subscription Permit2 authorization does not match the offer");
        }
        if (context.offer().signingHint() == null
                || context.offer().signingHint().permit2Address() == null
                || context.offer().signingHint().permit2Spender() == null
                || !context.offer().signingHint().permit2Spender()
                        .equalsIgnoreCase(intent.contract())
                || context.offer().signingHint().eip712Domain() == null
                || !context.offer().signingHint().eip712Domain().verifyingContract()
                        .equalsIgnoreCase(intent.contract())) {
            mismatch("subscription signing hints are not bound to the offered contract");
        }
        long chainId = chainId(context.offer().network());
        if (credential.chainIndex() != chainId) {
            mismatch("subscription credential chain does not match the offer network");
        }
        long now = Instant.now().getEpochSecond();
        BigInteger sigDeadline = decimal(permit.sigDeadline(), "sigDeadline");
        if (details.nonce() < 0
                || (enforceCurrentDeadline && (details.expiration() < now
                || sigDeadline.compareTo(BigInteger.valueOf(now)) < 0))) {
            mismatch("subscription Permit2 authorization is expired or invalid");
        }
        try {
            String expectedHash = Numeric.toHexString(SubscriptionCrypto.permitHash(permit));
            if (!expectedHash.equalsIgnoreCase(credential.terms().permitHash())) {
                mismatch("subscription permitHash does not match PermitSingle");
            }
            EvmSignatureVerifier.verify(SubscriptionCrypto.termsDigest(
                            credential.terms(), chainId, intent.contract()),
                    credential.termsSignature(), credential.terms().payer());
            EvmSignatureVerifier.verify(SubscriptionCrypto.permitDigest(
                            permit, chainId, context.offer().signingHint().permit2Address()),
                    credential.permitSignature(), credential.terms().payer());
        } catch (RuntimeException e) {
            throw new PaymentException("APP_CREDENTIAL_MISMATCH",
                    "subscription signatures or Permit2 authorization are invalid");
        }
    }

    private static BigInteger decimal(String value, String field) {
        if (value == null || !value.matches("[0-9]+")) {
            mismatch("subscription " + field + " must be an unsigned decimal");
        }
        return new BigInteger(value);
    }

    private static void mismatch(String message) {
        throw new PaymentException("APP_CREDENTIAL_MISMATCH", message);
    }

    private static int periodModeCode(SubscriptionIntent.PeriodMode periodMode) {
        return periodMode == SubscriptionIntent.PeriodMode.calendar_month ? 1 : 0;
    }

    private static long chainId(String network) {
        if (network == null || !network.startsWith("eip155:")) {
            mismatch("subscription requires an EVM network");
        }
        try {
            return Long.parseLong(network.substring("eip155:".length()));
        } catch (NumberFormatException e) {
            throw new PaymentException("APP_CREDENTIAL_MISMATCH",
                    "subscription network chain id is invalid");
        }
    }
}

package com.okx.app.intent.subscription;

import com.okx.app.core.PaymentContext;
import com.okx.app.core.GatewayResult;
import com.okx.app.core.IntentHandlerRegistry;
import com.okx.app.core.PaymentOperation;
import com.okx.app.core.PaymentService;
import com.okx.app.crypto.EvmPrivateKeySigner;
import com.okx.app.crypto.SubscriptionCrypto;
import com.okx.app.protocol.PaymentMandate;
import com.okx.app.protocol.PaymentOffer;
import com.okx.app.protocol.PaymentReceipt;
import com.okx.app.protocol.credential.SubscriptionCredential;
import com.okx.app.protocol.intent.SubscriptionIntent;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.web3j.utils.Numeric;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SubscriptionIntentHandlerAttemptTest {
    private static final String ASSET = "0x" + "33".repeat(20);
    private static final String MERCHANT = "0x" + "44".repeat(20);
    private static final String PAYER = "0x" + "55".repeat(20);
    private static final String FACILITATOR = "0x" + "66".repeat(20);
    private static final String CONTRACT = "0x" + "77".repeat(20);
    private static final String HASH = "0x" + "88".repeat(32);
    private static final String FROM_SUB_ID = "0x" + "99".repeat(32);

    @Test
    void createAliasesShareOneAttemptButDistinctSignedChangesDoNot() {
        SubscriptionIntentHandler handler = new SubscriptionIntentHandler(command -> {
            throw new AssertionError("attempt identity must not call the Facilitator");
        });
        PaymentOffer offer = offer();
        PaymentMandate firstChange = mandate(offer, "0x" + "aa".repeat(32));
        PaymentMandate sameChangeReplay = mandate(offer, "0x" + "aa".repeat(32));
        PaymentMandate secondChange = mandate(offer, "0x" + "bb".repeat(32));

        String payId = handler.attemptId(new PaymentContext(offer, PaymentOperation.PAY,
                null, null, false), firstChange).orElseThrow();
        String createId = handler.attemptId(new PaymentContext(offer, PaymentOperation.CREATE,
                null, null, false), firstChange).orElseThrow();
        String firstChangeId = handler.attemptId(new PaymentContext(offer,
                PaymentOperation.CHANGE, null, null, false), firstChange).orElseThrow();
        String replayId = handler.attemptId(new PaymentContext(offer,
                PaymentOperation.CHANGE, null, null, false), sameChangeReplay).orElseThrow();
        String secondChangeId = handler.attemptId(new PaymentContext(offer,
                PaymentOperation.CHANGE, null, null, false), secondChange).orElseThrow();

        assertThat(createId).isEqualTo(payId);
        assertThat(replayId).isEqualTo(firstChangeId);
        assertThat(secondChangeId).isNotEqualTo(firstChangeId);
    }

    @Test
    void statusAndRecurringChargeAreReadThroughOperations() {
        SubscriptionIntentHandler handler = new SubscriptionIntentHandler(command -> {
            throw new AssertionError("attempt identity must not call the Facilitator");
        });
        PaymentOffer offer = offer();
        PaymentMandate mandate = mandate(offer, "0x" + "aa".repeat(32));

        assertThat(handler.attemptId(new PaymentContext(offer, PaymentOperation.STATUS,
                null, offer.offerId(), false), mandate)).isEmpty();
        assertThat(handler.attemptId(new PaymentContext(offer, PaymentOperation.CHARGE,
                null, offer.offerId(), true), mandate)).isEmpty();
        assertThat(handler.enforceOfferExpiry(new PaymentContext(offer, PaymentOperation.STATUS,
                null, offer.offerId(), false), mandate)).isFalse();
        assertThat(handler.enforceOfferExpiry(new PaymentContext(offer, PaymentOperation.CHARGE,
                null, offer.offerId(), true), mandate)).isFalse();
    }

    @Test
    void statusAndRecurringChargeRemainUsableAfterCreationAuthorizationExpires() throws Exception {
        EvmPrivateKeySigner payerSigner = EvmPrivateKeySigner.ephemeral();
        Instant now = Instant.now();
        PaymentOffer expiredOffer = offer(now.minusSeconds(10));
        PaymentMandate originalCreationMandate = signedMandate(expiredOffer, payerSigner,
                now.minusSeconds(20));
        AtomicInteger calls = new AtomicInteger();
        SubscriptionIntentHandler handler = new SubscriptionIntentHandler(command -> {
            calls.incrementAndGet();
            return new GatewayResult(PaymentReceipt.Status.success, payerSigner.address(),
                    "1", null, null, null, null, "subscription",
                    null, null, Map.of());
        });
        PaymentService service = new PaymentService(new IntentHandlerRegistry(List.of(handler)),
                ignored -> HASH);

        PaymentReceipt status = service.execute(new PaymentContext(expiredOffer,
                PaymentOperation.STATUS, null, expiredOffer.offerId(), false),
                originalCreationMandate);
        PaymentReceipt charge = service.execute(new PaymentContext(expiredOffer,
                PaymentOperation.CHARGE, null, expiredOffer.offerId(), true),
                originalCreationMandate);

        assertThat(status.status()).isEqualTo(PaymentReceipt.Status.success);
        assertThat(charge.status()).isEqualTo(PaymentReceipt.Status.success);
        assertThat(calls).hasValue(2);
    }

    private static PaymentOffer offer() {
        return offer(Instant.now().plusSeconds(300));
    }

    @Test
    void futureSignedDeadlineBeyondQuoteExpiryIsAcceptedButExpiredTermsAndExpiredQuoteAreNot() throws Exception {
        var signer = EvmPrivateKeySigner.ephemeral();
        var current = offer();
        var calls = new AtomicInteger();
        var handler = new SubscriptionIntentHandler(command -> {
            calls.incrementAndGet();
            return new GatewayResult(PaymentReceipt.Status.success, signer.address(), "1",
                    null, null, null, null, "subscription", null, null);
        });
        var service = new PaymentService(new IntentHandlerRegistry(List.of(handler)), ignored -> HASH);
        // Same expires + 300 buffer as the shared TS prepare helper, with genuine dual signatures.
        var valid = signedMandate(current, signer, current.validBefore().plusSeconds(300));
        assertThat(service.execute(new PaymentContext(current, PaymentOperation.CREATE, null, null, false), valid).status())
                .isEqualTo(PaymentReceipt.Status.success);
        var staleTerms = signedMandate(current, signer, Instant.now().minusSeconds(30));
        assertThatThrownBy(() -> handler.handle(new PaymentContext(current, PaymentOperation.CREATE, null, null, false), staleTerms))
                .isInstanceOf(com.okx.app.core.PaymentException.class).hasMessageContaining("expired");
        var expired = offer(Instant.now().minusSeconds(10));
        var freshSignature = signedMandate(expired, signer, Instant.now().plusSeconds(300));
        assertThatThrownBy(() -> handler.handle(new PaymentContext(expired, PaymentOperation.CREATE, null, null, false), freshSignature))
                .isInstanceOf(com.okx.app.core.PaymentException.class).hasMessageContaining("quote has expired");
        var freshService = new PaymentService(new IntentHandlerRegistry(List.of(handler)), ignored -> HASH);
        assertThatThrownBy(() -> freshService.execute(new PaymentContext(expired, PaymentOperation.CREATE, null, null, false), freshSignature))
                .isInstanceOf(com.okx.app.core.PaymentException.class).hasMessageContaining("offer has expired");
        assertThat(calls).hasValue(1);
    }

    @Test void signedImmediateAndPeriodEndChangesRemainUsableForStatusAndCharge() throws Exception {
        for (var effective : SubscriptionIntent.ChangeEffectiveAt.values()) {
            var signer = EvmPrivateKeySigner.ephemeral(); var create = offer(); var old = (SubscriptionIntent) create.intent();
            var replacement = new SubscriptionIntent(old.amountPerPeriod(), old.amountMode(), old.periodSec(), old.periodMode(),
                    old.maxPeriods(), old.startAt(), old.contract(), old.plan(), old.initialCharge(), old.refundPolicy(), old.memo(),
                    new SubscriptionIntent.ChangeFrom(FROM_SUB_ID, effective));
            var changed = new PaymentOffer(null, create.offerId(), create.network(), create.asset(), create.payee(), replacement,
                    create.mode(), create.access(), create.facilitator(), create.validBefore(), create.resource(), create.signingHint());
            var signed = signedMandate(changed, signer, Instant.now().plusSeconds(240));
            var calls = new AtomicInteger();
            var handler = new SubscriptionIntentHandler(command -> { calls.incrementAndGet();
                return new GatewayResult(PaymentReceipt.Status.success, signer.address(), "1", null, null, null, null, null, null, null); });
            var service = new PaymentService(new IntentHandlerRegistry(List.of(handler)), ignored -> HASH);
            for (var operation : List.of(PaymentOperation.CHANGE, PaymentOperation.STATUS, PaymentOperation.CHARGE)) {
                assertThat(service.execute(new PaymentContext(changed, operation, null, changed.offerId(), false), signed).status()).isEqualTo(PaymentReceipt.Status.success);
            }
            assertThat(calls).hasValue(3);
            assertThatThrownBy(() -> handler.handle(new PaymentContext(create, PaymentOperation.CHANGE, null, create.offerId(), false), signed))
                    .isInstanceOf(com.okx.app.core.PaymentException.class).hasMessageContaining("Seller terms");
        }
    }

    private static PaymentOffer offer(Instant validBefore) {
        SubscriptionIntent intent = new SubscriptionIntent("1",
                SubscriptionIntent.AmountMode.fixed, 300,
                SubscriptionIntent.PeriodMode.fixed_seconds, 3, Instant.EPOCH, CONTRACT,
                new SubscriptionIntent.Plan("0x" + "12".repeat(32), "Demo", null, 1,
                        List.of()), null, SubscriptionIntent.RefundPolicy.no_prorate, null);
        return new PaymentOffer(null, "subscription-offer", "eip155:196", ASSET, MERCHANT,
                intent, PaymentOffer.Mode.persistent, null,
                new PaymentOffer.FacilitatorRef(FACILITATOR, null, null,
                        List.of(SubscriptionCredential.KIND)),
                validBefore, null,
                new PaymentOffer.SigningHint(List.of(SubscriptionCredential.KIND),
                        new PaymentOffer.Eip712Domain("A2APaySubscription", "1", 196,
                                CONTRACT, null), null, "0x" + "13".repeat(20), CONTRACT));
    }

    private static PaymentMandate mandate(PaymentOffer offer, String salt) {
        long deadline = Instant.now().plusSeconds(240).getEpochSecond();
        SubscriptionCredential.SubscriptionTerms terms =
                new SubscriptionCredential.SubscriptionTerms(PAYER, MERCHANT, FACILITATOR,
                        ASSET, "1", 300, 3, 0, 0, "0", deadline,
                        "0x" + "14".repeat(32), salt, 1, FROM_SUB_ID, 1, 0,
                        "0x" + "12".repeat(32));
        SubscriptionCredential.PermitSingle permit = new SubscriptionCredential.PermitSingle(
                new SubscriptionCredential.PermitDetails(ASSET, "3", deadline, 1),
                CONTRACT, Long.toString(deadline));
        SubscriptionCredential credential = new SubscriptionCredential(196, terms, permit,
                "0x" + "15".repeat(65), "0x" + "16".repeat(65), true);
        return new PaymentMandate(null,
                new PaymentMandate.OfferRef(offer.offerId(), HASH), PAYER, credential,
                Instant.now());
    }

    private static PaymentMandate signedMandate(PaymentOffer offer,
                                                 EvmPrivateKeySigner payerSigner,
                                                 Instant authorizationDeadline) {
        long deadline = authorizationDeadline.getEpochSecond();
        SubscriptionCredential.PermitSingle permit = new SubscriptionCredential.PermitSingle(
                new SubscriptionCredential.PermitDetails(ASSET, "3", deadline, 1),
                CONTRACT, Long.toString(deadline));
        String permitHash = Numeric.toHexString(SubscriptionCrypto.permitHash(permit));
        var change = ((SubscriptionIntent) offer.intent()).changeFrom();
        SubscriptionCredential.SubscriptionTerms terms =
                new SubscriptionCredential.SubscriptionTerms(payerSigner.address(), MERCHANT,
                        FACILITATOR, ASSET, "1", 300, 3, 0, 0, "0", deadline,
                        permitHash, "0x" + "aa".repeat(32), 1,
                        change == null ? "0x" + "00".repeat(32) : change.fromSubId(),
                        change == null ? 0 : change.effectiveAt().code(), 0, "0x" + "12".repeat(32));
        SubscriptionCredential credential = new SubscriptionCredential(196, terms, permit,
                payerSigner.signDigest(SubscriptionCrypto.termsDigest(terms, 196, CONTRACT)),
                payerSigner.signDigest(SubscriptionCrypto.permitDigest(
                        permit, 196, "0x" + "13".repeat(20))), true);
        return new PaymentMandate(null,
                new PaymentMandate.OfferRef(offer.offerId(), HASH), payerSigner.address(),
                credential, authorizationDeadline.minusSeconds(1));
    }
}

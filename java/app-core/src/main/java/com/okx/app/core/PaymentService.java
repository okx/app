package com.okx.app.core;

import com.okx.app.protocol.PaymentMandate;
import com.okx.app.protocol.PaymentOffer;
import com.okx.app.protocol.PaymentReceipt;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/** Transport-independent APP/1 mandate validation and intent dispatch. */
public final class PaymentService {
    private final IntentHandlerRegistry registry;
    private final OfferHasher offerHasher;
    private final PaymentAttemptStore attempts;
    private final Clock clock;

    public PaymentService(IntentHandlerRegistry registry, OfferHasher offerHasher) {
        this(registry, offerHasher, new InMemoryPaymentAttemptStore(), Clock.systemUTC());
    }

    public PaymentService(IntentHandlerRegistry registry, OfferHasher offerHasher,
                          PaymentAttemptStore attempts) {
        this(registry, offerHasher, attempts, Clock.systemUTC());
    }

    public PaymentService(IntentHandlerRegistry registry, OfferHasher offerHasher,
                          PaymentAttemptStore attempts, Clock clock) {
        this.registry = Objects.requireNonNull(registry);
        this.offerHasher = Objects.requireNonNull(offerHasher);
        this.attempts = Objects.requireNonNull(attempts);
        this.clock = Objects.requireNonNull(clock);
    }

    public PaymentReceipt execute(PaymentContext context, PaymentMandate mandate)
            throws IOException, InterruptedException {
        return execute(context, mandate, null);
    }

    public PaymentReceipt execute(PaymentContext context, PaymentMandate mandate,
                                  Supplier<String> amount)
            throws IOException, InterruptedException {
        IntentHandler handler = validate(context, mandate);
        PaymentOffer offer = context.offer();
        Optional<String> attemptId = handler.attemptId(context, mandate);
        if (attemptId.isEmpty()) {
            rejectExpiredFirstExecution(handler, context, mandate, offer);
            return amount == null ? handler.handle(context, mandate) : handler.handleDeferred(context, mandate, amount);
        }
        String digest = PaymentAttempt.digest(context, mandate);
        return attempts.executeBoundAtomically(attemptId.orElseThrow(), currentAttempt -> {
            PaymentAttempt accepted = currentAttempt.orElse(null);
            if (accepted != null) {
                accepted.requireIdentity(digest, mandate.payer());
                PaymentReceipt previous = accepted.receipt();
                if (previous.status() != PaymentReceipt.Status.pending
                        && previous.status() != PaymentReceipt.Status.timeout) return accepted;
                return accepted.withReceipt(preserveAttemptEvidence(previous, handler.resume(context, mandate, previous)));
            }
            rejectExpiredFirstExecution(handler, context, mandate, offer);
            // The store persists every first result. Success/failure are terminal;
            // pending/timeout are subsequently resumed through authoritative status.
            PaymentReceipt receipt = amount == null ? handler.handle(context, mandate)
                    : handler.handleDeferred(context, mandate, amount);
            return new PaymentAttempt(receipt, digest, mandate.payer());
        }).receipt();
    }

    /**
     * Performs a read-only recovery query for an already recorded pending mutation.
     *
     * <p>This method never calls {@link IntentHandler#handle}; callers can therefore poll an
     * accepted APP/1 mutation without replaying its credential or creating another transaction.
     */
    public PaymentReceipt resume(PaymentContext context, PaymentMandate mandate)
            throws IOException, InterruptedException {
        IntentHandler handler = validate(context, mandate);
        String attemptId = handler.attemptId(context, mandate).orElseThrow(() ->
                new PaymentException("APP_PAYMENT_RESUME_UNSUPPORTED",
                        "operation does not have a recoverable payment attempt"));
        String digest = PaymentAttempt.digest(context, mandate);
        return attempts.executeBoundAtomically(attemptId, currentAttempt -> {
            PaymentAttempt accepted = currentAttempt.orElseThrow(() ->
                    new PaymentException("APP_PAYMENT_ATTEMPT_NOT_FOUND",
                            "no submitted payment attempt exists for this operation"));
            accepted.requireIdentity(digest, mandate.payer());
            PaymentReceipt previous = accepted.receipt();
            if (previous.status() != PaymentReceipt.Status.pending
                    && previous.status() != PaymentReceipt.Status.timeout) return accepted;
            return accepted.withReceipt(preserveAttemptEvidence(previous, handler.resume(context, mandate, previous)));
        }).receipt();
    }

    private IntentHandler validate(PaymentContext context, PaymentMandate mandate) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(mandate, "mandate");
        PaymentOffer offer = context.offer();
        if (!offer.offerId().equals(mandate.offerRef().offerId())) {
            throw new PaymentException("APP_OFFER_MISMATCH", "offerId does not match");
        }
        String suppliedHash = mandate.offerRef().offerHash();
        if (!suppliedHash.equalsIgnoreCase(offerHasher.hash(offer))) {
            throw new PaymentException("APP_OFFER_TAMPERED", "offerHash does not match the echoed offer");
        }

        IntentHandler handler = registry.require(offer.intent().kind());
        if (!handler.credentialKinds().contains(mandate.credential().kind())) {
            throw new PaymentException("APP_INVALID_CREDENTIAL",
                    "credential " + mandate.credential().kind()
                            + " is not valid for " + offer.intent().kind());
        }
        if (!handler.operations().contains(context.operation())) {
            throw new PaymentException("APP_INVALID_OPERATION",
                    "operation " + context.operation() + " is not valid for " + offer.intent().kind());
        }
        return handler;
    }

    private static PaymentReceipt preserveAttemptEvidence(PaymentReceipt previous,
                                                          PaymentReceipt current) {
        if (!previous.offerId().equals(current.offerId())) {
            throw new PaymentException("APP_RECEIPT_MISMATCH", "payment recovery returned another offer");
        }
        PaymentReceipt.OnchainInfo onchain = current.onchain() == null
                ? previous.onchain() : current.onchain();
        PaymentReceipt.AccessToken access = current.accessToken() == null
                ? previous.accessToken() : current.accessToken();
        // Match the TypeScript pending reconciliation contract: the receipt returned by the
        // accepted mutation owns the operation amount. A later GET /offer supplies terminal
        // status, but its session projection may still expose the pre-close settledOnChain value.
        // Only fall back to the status response when the original receipt had no amount.
        String settledAmount = previous.settledAmount() == null
                ? current.settledAmount() : previous.settledAmount();
        String signature = current.signature() == null ? previous.signature() : current.signature();
        if (onchain == current.onchain() && access == current.accessToken()
                && Objects.equals(settledAmount, current.settledAmount())
                && Objects.equals(signature, current.signature())) return current;
        return new PaymentReceipt(current.protocol(), current.offerId(), current.status(),
                settledAmount, onchain, access, current.failure(), signature, current.issuedAt());
    }

    private void rejectExpiredFirstExecution(IntentHandler handler, PaymentContext context,
                                             PaymentMandate mandate, PaymentOffer offer) {
        if (handler.enforceOfferExpiry(context, mandate)
                && offer.validBefore().isBefore(Instant.now(clock))) {
            throw new PaymentException("APP_OFFER_EXPIRED", "payment offer has expired");
        }
    }

}

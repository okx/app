package com.okx.app.core;

import com.okx.app.protocol.PaymentMandate;
import com.okx.app.protocol.PaymentReceipt;

import java.io.IOException;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

public interface IntentHandler {
    String intentKind();
    Set<String> credentialKinds();
    Set<PaymentOperation> operations();

    /**
     * Stable identity for one mutation attempt.
     *
     * <p>The default protects one-shot operations by {@code offerId + operation}. Read-through
     * status and recurring charge calls intentionally return empty because each invocation is a
     * new authoritative operation. Stateful handlers must override this when the protocol has a
     * finer business identity (for example channel top-up salt or subscription change salt), or
     * when local atomic state already provides the required concurrency control (channel voucher).
     */
    default Optional<String> attemptId(PaymentContext context, PaymentMandate mandate) {
        if (context.operation() == PaymentOperation.STATUS
                || context.operation() == PaymentOperation.CHARGE) {
            return Optional.empty();
        }
        return Optional.of(context.offer().offerId() + "::" + context.operation().name());
    }

    /**
     * Whether a first execution must still be inside the original offer validity window.
     * Lifecycle status and recurring subscription charge continue after creation expires.
     */
    default boolean enforceOfferExpiry(PaymentContext context, PaymentMandate mandate) {
        return context.operation() != PaymentOperation.STATUS
                && context.operation() != PaymentOperation.CHARGE;
    }

    PaymentReceipt handle(PaymentContext context, PaymentMandate mandate)
            throws IOException, InterruptedException;

    /** Called only for a new, validated attempt, never for a cached/resuming payment. */
    default PaymentReceipt handleDeferred(PaymentContext context, PaymentMandate mandate,
                                         Supplier<String> amount)
            throws IOException, InterruptedException {
        return handle(new PaymentContext(context.offer(), context.operation(), amount.get(),
                context.reference(), context.syncSettle()), mandate);
    }

    /**
     * Queries a previously submitted pending payment without resubmitting its credential.
     *
     * <p>This method is invoked only after {@link PaymentService} has matched the exact execution
     * identity to an attempt recorded by this process.
     */
    default PaymentReceipt resume(PaymentContext context, PaymentMandate mandate)
            throws IOException, InterruptedException {
        throw new PaymentException("APP_PAYMENT_RESUME_UNSUPPORTED",
                "pending payment recovery is not supported for " + intentKind());
    }

    default PaymentReceipt resume(PaymentContext context, PaymentMandate mandate, PaymentReceipt previous)
            throws IOException, InterruptedException {
        return resume(context, mandate);
    }
}

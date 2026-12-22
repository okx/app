package com.okx.app.core;

import com.okx.app.protocol.PaymentReceipt;

import java.io.IOException;
import java.util.Optional;

/**
 * Stores an accepted receipt and its credential identity under a stable business-operation key.
 *
 * <p>A pending payment must remain recoverable after the Offer validity window closes. Production
 * deployments should provide a durable implementation with an expiry policy longer than the
 * Facilitator's maximum settlement time.
 */
public interface PaymentAttemptStore {
    Optional<PaymentReceipt> find(String attemptId);

    void save(String attemptId, PaymentReceipt receipt);

    /**
     * Atomically read and replace one attempt. Production implementations must hold a
     * cross-process lock/transaction for the full callback so two SDK instances cannot settle twice.
     */
    PaymentReceipt executeAtomically(String attemptId, AttemptExecution execution)
            throws IOException, InterruptedException;

    /**
     * Atomically retain BOTH receipt and original credential digest/payer for the entire callback.
     * PaymentService uses only this API. Legacy receipt-only stores fail before mutation until
     * their implementation is upgraded; never synthesize an identity for an old receipt.
     */
    default PaymentAttempt executeBoundAtomically(String attemptId, BoundAttemptExecution execution)
            throws IOException, InterruptedException {
        throw new PaymentException("APP_PAYMENT_ATTEMPT_STORE_UNSUPPORTED",
                "payment attempt store must persist the original credential identity atomically");
    }

    @FunctionalInterface
    interface BoundAttemptExecution {
        PaymentAttempt execute(Optional<PaymentAttempt> current)
                throws IOException, InterruptedException;
    }

    @FunctionalInterface
    interface AttemptExecution {
        PaymentReceipt execute(Optional<PaymentReceipt> current)
                throws IOException, InterruptedException;
    }
}

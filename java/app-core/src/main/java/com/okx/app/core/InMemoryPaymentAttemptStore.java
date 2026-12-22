package com.okx.app.core;

import com.okx.app.protocol.PaymentReceipt;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.io.IOException;

/** Process-local attempt store for demos and tests. */
public final class InMemoryPaymentAttemptStore implements PaymentAttemptStore {
    private final ConcurrentHashMap<String, PaymentAttempt> attempts = new ConcurrentHashMap<>();
    private final Object[] locks = new Object[256];

    public InMemoryPaymentAttemptStore() {
        java.util.Arrays.setAll(locks, ignored -> new Object());
    }

    @Override
    public Optional<PaymentReceipt> find(String attemptId) {
        return Optional.ofNullable(attempts.get(attemptId)).map(PaymentAttempt::receipt);
    }

    @Override
    public void save(String attemptId, PaymentReceipt receipt) {
        // A receipt-only write has no Buyer identity and cannot authorize a cached replay.
        attempts.put(attemptId, new PaymentAttempt(receipt, null, null));
    }

    @Override
    public PaymentReceipt executeAtomically(String attemptId, AttemptExecution execution)
            throws IOException, InterruptedException {
        Object lock = locks[(attemptId.hashCode() & Integer.MAX_VALUE) % locks.length];
        synchronized (lock) {
            PaymentReceipt result = execution.execute(find(attemptId));
            save(attemptId, result);
            return result;
        }
    }

    @Override
    public PaymentAttempt executeBoundAtomically(String attemptId, BoundAttemptExecution execution)
            throws IOException, InterruptedException {
        Object lock = locks[(attemptId.hashCode() & Integer.MAX_VALUE) % locks.length];
        synchronized (lock) {
            PaymentAttempt result = execution.execute(Optional.ofNullable(attempts.get(attemptId)));
            attempts.put(attemptId, result);
            return result;
        }
    }
}

package com.okx.app.core;

import java.io.IOException;

/** Server-side execution port for the existing OKX facilitator behavior. */
public interface FacilitatorGateway {
    GatewayResult execute(GatewayCommand command) throws IOException, InterruptedException;

    /** Side-effect-free verification required before invoking a deferred metering hook. */
    default void verify(GatewayCommand command) throws IOException, InterruptedException {
        throw new PaymentException("APP_VERIFY_UNSUPPORTED", "gateway does not support verified deferred metering");
    }

    default GatewayResult settleVerified(GatewayCommand command) throws IOException, InterruptedException {
        throw new PaymentException("APP_VERIFY_UNSUPPORTED", "gateway does not support verified deferred metering");
    }

    /** Recover exactly the accepted transaction, not an unrelated latest lifecycle transaction. */
    default GatewayResult resume(GatewayCommand original, com.okx.app.protocol.PaymentReceipt previous)
            throws IOException, InterruptedException {
        GatewayResult current = execute(new GatewayCommand(original.offer(), original.mandate(),
                PaymentOperation.STATUS, null, original.offer().offerId(), false));
        String hash = previous.onchain() == null ? null : previous.onchain().txHash();
        if (hash == null || current.transactionHash() == null || !hash.equalsIgnoreCase(current.transactionHash())) {
            return new GatewayResult(previous.status(), original.mandate().payer(), previous.settledAmount(),
                    hash, null, null, current.reference(), current.accessKind(), null, null, current.metadata());
        }
        return current;
    }
}

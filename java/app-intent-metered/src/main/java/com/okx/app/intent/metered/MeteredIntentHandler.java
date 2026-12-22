package com.okx.app.intent.metered;

import com.okx.app.core.FacilitatorGateway;
import com.okx.app.core.GatewayCommand;
import com.okx.app.core.IntentHandler;
import com.okx.app.core.PaymentContext;
import com.okx.app.core.PaymentException;
import com.okx.app.core.PaymentOperation;
import com.okx.app.protocol.PaymentMandate;
import com.okx.app.protocol.PaymentReceipt;
import com.okx.app.protocol.credential.Permit2Credential;
import com.okx.app.protocol.intent.MeteredIntent;

import java.io.IOException;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/** Existing capped usage settlement behavior behind the APP metered model. */
public final class MeteredIntentHandler implements IntentHandler {
    private final FacilitatorGateway gateway;

    public MeteredIntentHandler(FacilitatorGateway gateway) {
        this.gateway = Objects.requireNonNull(gateway, "gateway");
    }

    @Override public String intentKind() { return MeteredIntent.KIND; }
    @Override public Set<String> credentialKinds() { return Set.of(Permit2Credential.KIND); }
    @Override public Set<PaymentOperation> operations() { return Set.of(PaymentOperation.PAY); }

    @Override
    public PaymentReceipt handle(PaymentContext context, PaymentMandate mandate)
            throws IOException, InterruptedException {
        MeteredIntent intent = (MeteredIntent) context.offer().intent();
        validateCredential(context, mandate, intent);
        String actualAmount = requireActualAmount(context.actualAmount());
        return gateway.execute(new GatewayCommand(context.offer(), mandate, context.operation(),
                actualAmount, context.reference(), context.syncSettle())).toReceipt(context.offer().offerId());
    }

    @Override
    public PaymentReceipt handleDeferred(PaymentContext context, PaymentMandate mandate, Supplier<String> amount)
            throws IOException, InterruptedException {
        MeteredIntent intent = (MeteredIntent) context.offer().intent();
        validateCredential(context, mandate, intent);
        gateway.verify(new GatewayCommand(context.offer(), mandate, context.operation(),
                null, context.reference(), context.syncSettle()));
        String actual = requireActualAmount(amount.get());
        return gateway.settleVerified(new GatewayCommand(context.offer(), mandate, context.operation(),
                actual, context.reference(), context.syncSettle())).toReceipt(context.offer().offerId());
    }

    private static String requireActualAmount(String actualAmount) {
        if (actualAmount == null || actualAmount.isBlank()) {
            throw new PaymentException("APP_ACTUAL_AMOUNT_REQUIRED", "metered settlement requires actualAmount");
        }
        // Match TypeScript: send the measured amount unchanged. The Facilitator
        // rejects non-positive amounts and caps settlement at the signed ceiling.
        return actualAmount;
    }

    private static void validateCredential(PaymentContext context, PaymentMandate mandate, MeteredIntent intent) {
        Permit2Credential credential = (Permit2Credential) mandate.credential();
        if (!credential.permitted().token().equalsIgnoreCase(context.offer().asset())
                || !credential.permitted().amount().equals(intent.ceiling())
                || !credential.witness().to().equalsIgnoreCase(context.offer().payee())) {
            throw new PaymentException("APP_CREDENTIAL_MISMATCH",
                    "Permit2 authorization does not match the metered offer");
        }
        String expectedFacilitator = context.offer().facilitator() == null ? null
                : context.offer().facilitator().address();
        if (expectedFacilitator == null || credential.witness().facilitator() == null
                || !expectedFacilitator.equalsIgnoreCase(credential.witness().facilitator())) {
            throw new PaymentException("APP_CREDENTIAL_MISMATCH",
                    "metered witness is not bound to the offered facilitator");
        }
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
}

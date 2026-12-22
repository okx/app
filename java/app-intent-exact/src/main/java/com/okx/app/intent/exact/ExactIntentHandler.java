package com.okx.app.intent.exact;

import com.okx.app.core.FacilitatorGateway;
import com.okx.app.core.GatewayCommand;
import com.okx.app.core.IntentHandler;
import com.okx.app.core.PaymentContext;
import com.okx.app.core.PaymentException;
import com.okx.app.core.PaymentOperation;
import com.okx.app.protocol.PaymentMandate;
import com.okx.app.protocol.PaymentReceipt;
import com.okx.app.protocol.credential.Eip3009Credential;
import com.okx.app.protocol.credential.Permit2Credential;
import com.okx.app.protocol.intent.ExactIntent;

import java.io.IOException;
import java.util.Objects;
import java.util.Set;

/** Existing one-time exact payment behavior behind the APP exact model. */
public final class ExactIntentHandler implements IntentHandler {
    private final FacilitatorGateway gateway;

    public ExactIntentHandler(FacilitatorGateway gateway) {
        this.gateway = Objects.requireNonNull(gateway, "gateway");
    }

    @Override public String intentKind() { return ExactIntent.KIND; }
    @Override public Set<String> credentialKinds() {
        return Set.of(Eip3009Credential.KIND, Permit2Credential.KIND);
    }
    @Override public Set<PaymentOperation> operations() { return Set.of(PaymentOperation.PAY); }

    @Override
    public PaymentReceipt handle(PaymentContext context, PaymentMandate mandate)
            throws IOException, InterruptedException {
        ExactIntent intent = (ExactIntent) context.offer().intent();
        if (mandate.credential() instanceof Eip3009Credential c) {
            if (!c.from().equalsIgnoreCase(mandate.payer())
                    || !c.to().equalsIgnoreCase(context.offer().payee())
                    || !c.value().equals(intent.amount())) {
                throw new PaymentException("APP_CREDENTIAL_MISMATCH",
                        "EIP-3009 authorization does not match the offer");
            }
        } else if (mandate.credential() instanceof Permit2Credential c) {
            if (!c.permitted().token().equalsIgnoreCase(context.offer().asset())
                    || !c.permitted().amount().equals(intent.amount())
                    || !c.witness().to().equalsIgnoreCase(context.offer().payee())) {
                throw new PaymentException("APP_CREDENTIAL_MISMATCH",
                        "Permit2 authorization does not match the offer");
            }
        }
        return gateway.execute(new GatewayCommand(context.offer(), mandate, context.operation(),
                intent.amount(), context.reference(), context.syncSettle())).toReceipt(context.offer().offerId());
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

package com.okx.app.testkit;

import com.okx.app.core.FacilitatorGateway;
import com.okx.app.core.GatewayCommand;
import com.okx.app.core.GatewayResult;
import com.okx.app.protocol.PaymentReceipt;
import com.okx.app.protocol.credential.ChannelVoucherCredential;
import com.okx.app.protocol.intent.ExactIntent;
import com.okx.app.protocol.intent.MeteredIntent;
import com.okx.app.protocol.intent.SubscriptionIntent;

import java.math.BigInteger;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Deterministic no-network facilitator for local demos and transport tests. */
public final class InMemoryFacilitatorGateway implements FacilitatorGateway {
    private final Map<String, String> subscriptions = new ConcurrentHashMap<>();
    private final Map<String, ChannelState> channels = new ConcurrentHashMap<>();

    @Override
    public GatewayResult execute(GatewayCommand command) {
        String kind = command.offer().intent().kind();
        return switch (kind) {
            case "exact" -> success(command, ((ExactIntent) command.offer().intent()).amount(), null, null);
            case "metered" -> success(command, command.actualAmount(), null, null);
            case "subscription" -> subscription(command);
            case "channel" -> channel(command);
            default -> throw new IllegalArgumentException("unknown intent: " + kind);
        };
    }

    /** Explicit no-network mock capability, never the default production verifier. */
    @Override public void verify(GatewayCommand command) {
        if (!(command.offer().intent() instanceof MeteredIntent)) throw new IllegalArgumentException("mock deferred verifier requires metered");
    }

    @Override public GatewayResult settleVerified(GatewayCommand command) { return execute(command); }

    private GatewayResult subscription(GatewayCommand command) {
        String id = command.reference();
        if (id == null) id = "sub_" + UUID.randomUUID().toString().replace("-", "");
        subscriptions.putIfAbsent(id, command.mandate().payer());
        SubscriptionIntent intent = (SubscriptionIntent) command.offer().intent();
        String amount = intent.initialCharge() == null ? intent.amountPerPeriod()
                : intent.initialCharge().totalAmount();
        return success(command, amount, id, "subscription");
    }

    private GatewayResult channel(GatewayCommand command) {
        ChannelVoucherCredential credential = (ChannelVoucherCredential) command.mandate().credential();
        String id = credential.channelId();
        return switch (command.operation()) {
            case OPEN -> {
                String deposit = ((com.okx.app.protocol.intent.ChannelIntent)
                        command.offer().intent()).deposit();
                channels.putIfAbsent(id, new ChannelState(command.mandate().payer(), deposit,
                        "0", "OPEN"));
                yield success(command, deposit, id, "channel");
            }
            case TOP_UP -> {
                ChannelState current = requireChannel(id);
                String deposit = new BigInteger(current.deposit())
                        .add(new BigInteger(credential.additionalDeposit())).toString();
                channels.put(id, new ChannelState(current.payer(), deposit,
                        current.settledOnChain(), current.status()));
                yield success(command, deposit, id, "channel");
            }
            case SETTLE -> {
                ChannelState current = requireChannel(id);
                channels.put(id, new ChannelState(current.payer(), current.deposit(),
                        credential.cumulativeAmount(), current.status()));
                yield success(command, credential.cumulativeAmount(), id, "channel");
            }
            case CLOSE -> {
                ChannelState current = requireChannel(id);
                channels.put(id, new ChannelState(current.payer(), current.deposit(),
                        credential.cumulativeAmount(), "CLOSING"));
                yield success(command, credential.cumulativeAmount(), id, "channel");
            }
            case STATUS -> {
                ChannelState current = requireChannel(id);
                GatewayResult result = success(command, current.settledOnChain(), id, "channel");
                yield new GatewayResult(result.status(), result.payer(), result.amount(),
                        result.transactionHash(), result.blockNumber(), result.confirmations(),
                        result.reference(), result.accessKind(), null, null,
                        Map.of("channelId", id, "deposit", current.deposit(),
                                "settledOnChain", current.settledOnChain(),
                                "sessionStatus", current.status()));
            }
            default -> throw new IllegalArgumentException(
                    "unsupported in-memory channel operation: " + command.operation());
        };
    }

    private static GatewayResult success(GatewayCommand command, String amount,
                                         String reference, String accessKind) {
        String txHash = "0x" + String.format("%064x",
                Integer.toUnsignedLong(command.offer().offerId().hashCode()));
        return new GatewayResult(PaymentReceipt.Status.success, command.mandate().payer(), amount,
                txHash, 1L, 1L, reference, accessKind, null, null);
    }

    public boolean hasSubscription(String id) { return subscriptions.containsKey(id); }
    public boolean hasChannel(String id) { return channels.containsKey(id); }

    private ChannelState requireChannel(String id) {
        ChannelState state = channels.get(id);
        if (state == null) throw new IllegalArgumentException("channel not found: " + id);
        return state;
    }

    private record ChannelState(String payer, String deposit, String settledOnChain, String status) {}
}

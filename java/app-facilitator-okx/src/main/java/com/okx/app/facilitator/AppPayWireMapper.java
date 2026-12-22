package com.okx.app.facilitator;

import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.okx.app.core.GatewayCommand;
import com.okx.app.core.PaymentException;
import com.okx.app.core.PaymentOperation;
import com.okx.app.crypto.SubscriptionPlanId;
import com.okx.app.protocol.JsonSupport;
import com.okx.app.protocol.PaymentOffer;
import com.okx.app.protocol.Protocol;
import com.okx.app.protocol.RefundRequest;
import com.okx.app.protocol.credential.ChannelVoucherCredential;
import com.okx.app.protocol.credential.Eip3009Credential;
import com.okx.app.protocol.credential.PaymentCredential;
import com.okx.app.protocol.credential.Permit2Credential;
import com.okx.app.protocol.credential.SubscriptionCredential;
import com.okx.app.protocol.intent.ChannelIntent;
import com.okx.app.protocol.intent.ExactIntent;
import com.okx.app.protocol.intent.MeteredIntent;
import com.okx.app.protocol.intent.SubscriptionIntent;

import java.net.URI;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Maps the public tagged APP model to the Facilitator's private APP/1 wire envelope. */
final class AppPayWireMapper {
    private static final String METHOD = "evm";
    private static final ObjectMapper CANONICAL_JSON = JsonSupport.MAPPER.copy()
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);

    Map<String, Object> verifyRequest(GatewayCommand command) {
        return map("challenge", challenge(command),
                "source", source(command),
                "payload", payload(command));
    }

    Map<String, Object> settleRequest(GatewayCommand command) {
        Map<String, Object> body = new LinkedHashMap<>(verifyRequest(command));
        if (command.offer().intent() instanceof MeteredIntent && command.actualAmount() != null) {
            body.put("actualAmount", command.actualAmount());
        }
        if (command.syncSettle()) body.put("syncSettle", true);
        return body;
    }

    // Refunds carry the Seller's signed authorization directly.
    Map<String, Object> refundRequest(RefundRequest request) {
        return map("originOfferId", request.originOfferId(),
                "refundOfferId", request.refundOfferId(),
                "amount", request.amount(),
                "reason", request.reason(),
                "payload", refundPayload(request.payload()),
                "syncSettle", request.syncSettle());
    }

    private Map<String, Object> refundPayload(Eip3009Credential credential) {
        return map("type", "seller-eip3009",
                "from", lc(credential.from()),
                "to", lc(credential.to()),
                "value", credential.value(),
                "validAfter", Long.toString(credential.validAfter()),
                "validBefore", Long.toString(credential.validBefore()),
                "nonce", credential.nonce(),
                "signature", credential.signature());
    }

    Map<String, Object> channelCloseRequest(GatewayCommand command) {
        ChannelVoucherCredential credential =
                (ChannelVoucherCredential) command.mandate().credential();
        return map("offerId", command.offer().offerId(),
                "channelId", credential.channelId(),
                "cumulativeAmount", credential.cumulativeAmount(),
                "voucherSignature", credential.signature(),
                "payeeSignature", credential.payeeSignature(),
                "nonce", credential.nonce(),
                "deadline", credential.deadline(),
                "syncSettle", command.syncSettle());
    }

    private Map<String, Object> challenge(GatewayCommand command) {
        if (command.mandate().challenge() != null) {
            var challenge = command.mandate().challenge();
            return map("id", challenge.id(),
                    "realm", challenge.realm(),
                    "protocol", challenge.protocol(),
                    "method", challenge.method(),
                    "intent", challenge.intent(),
                    "expires", challenge.expires().toString(),
                    "opaque", challenge.opaque(),
                    "request", challenge.request());
        }
        PaymentOffer offer = command.offer();
        return map("id", offer.offerId(),
                "realm", realm(offer),
                "protocol", Protocol.VERSION,
                "method", METHOD,
                "intent", wireIntent(offer),
                "expires", offer.validBefore().toString(),
                "opaque", encoded(map("offerId", offer.offerId())),
                "request", encoded(decodedRequest(command)));
    }

    private Map<String, Object> decodedRequest(GatewayCommand command) {
        PaymentOffer offer = command.offer();
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("amount", offeredAmount(offer));
        request.put("currency", offer.asset());
        request.put("recipient", lc(offer.payee()));
        request.put("description", description(offer));
        request.put("externalId", offer.offerId());
        if (offer.resource() != null) {
            request.put("resource", map("url", offer.resource().url(),
                    "description", offer.resource().description()));
        }
        if (offer.intent() instanceof MeteredIntent metered) {
            request.put("meter", meter(metered.meter()));
        } else if (offer.intent() instanceof ChannelIntent channel && channel.meter() != null) {
            request.put("meter", meter(channel.meter()));
        }
        request.put("methodDetails", methodDetails(command));
        if (offer.intent() instanceof SubscriptionIntent subscription) {
            addSubscriptionRequest(request, subscription,
                    (SubscriptionCredential) command.mandate().credential());
        }
        return request;
    }

    private Map<String, Object> methodDetails(GatewayCommand command) {
        PaymentOffer offer = command.offer();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("chainId", chainId(offer.network()));
        details.put("feePayer", true);
        details.put("acceptedTypes", List.of(wireType(command)));
        if (offer.intent() instanceof ChannelIntent channel) {
            details.put("escrowContract", lc(channel.contract()));
        }
        Map<String, Object> permit2 = permit2Details(command);
        if (!permit2.isEmpty()) details.put("permit2", permit2);
        return details;
    }

    private Map<String, Object> permit2Details(GatewayCommand command) {
        PaymentCredential credential = command.mandate().credential();
        if (credential instanceof Permit2Credential permit) {
            Map<String, Object> details = map("permit2Address", lc(permit.permit2Address()),
                    "spender", lc(permit.spender()));
            if (command.offer().intent() instanceof MeteredIntent) {
                details.put("facilitator", lc(permit.witness().facilitator()));
            }
            return details;
        }
        if (credential instanceof SubscriptionCredential subscription) {
            return map("permit2Address", lc(command.offer().signingHint().permit2Address()),
                    "spender", lc(subscription.permit().spender()),
                    "mode", "allowance",
                    "eip712Domain", eip712Domain(command.offer().signingHint().eip712Domain()));
        }
        return Map.of();
    }

    private Map<String, Object> payload(GatewayCommand command) {
        PaymentCredential credential = command.mandate().credential();
        if (credential instanceof Eip3009Credential authorization) {
            return eip3009Payload(authorization);
        }
        if (credential instanceof Permit2Credential permit) {
            return permit2Payload(command, permit);
        }
        if (credential instanceof SubscriptionCredential subscription) {
            return subscriptionPayload(command, subscription);
        }
        if (credential instanceof ChannelVoucherCredential channel) {
            return channelPayload(command, channel);
        }
        throw new PaymentException("APP_INVALID_CREDENTIAL", "unsupported APP credential");
    }

    private Map<String, Object> eip3009Payload(Eip3009Credential credential) {
        return map("type", "authorization",
                "from", lc(credential.from()),
                "to", lc(credential.to()),
                "value", credential.value(),
                "validAfter", Long.toString(credential.validAfter()),
                "validBefore", Long.toString(credential.validBefore()),
                "nonce", credential.nonce(),
                "signature", credential.signature());
    }

    private Map<String, Object> permit2Payload(GatewayCommand command,
                                                Permit2Credential credential) {
        Map<String, Object> witness = map("to", lc(credential.witness().to()),
                "validAfter", Long.toString(credential.witness().validAfter()));
        if (command.offer().intent() instanceof MeteredIntent) {
            witness.put("facilitator", lc(credential.witness().facilitator()));
        }
        return map("type", "permit2",
                "from", lc(command.mandate().payer()),
                "token", lc(credential.permitted().token()),
                "amount", credential.permitted().amount(),
                "spender", lc(credential.spender()),
                "nonce", credential.nonce(),
                "deadline", Long.toString(credential.deadline()),
                "witness", witness,
                "signature", credential.signature());
    }

    private Map<String, Object> subscriptionPayload(GatewayCommand command,
                                                     SubscriptionCredential credential) {
        SubscriptionCredential.PermitDetails details = credential.permit().details();
        return map("type", "permit2",
                "from", lc(command.mandate().payer()),
                "token", lc(details.token()),
                "allowance", details.amount(),
                "spender", lc(credential.permit().spender()),
                "nonce", details.nonce(),
                "expiration", details.expiration(),
                "sigDeadline", Long.parseLong(credential.permit().sigDeadline()),
                "signature", credential.permitSignature(),
                "termsSignature", credential.termsSignature());
    }

    private Map<String, Object> channelPayload(GatewayCommand command,
                                                ChannelVoucherCredential credential) {
        if (command.operation() == PaymentOperation.TOP_UP) {
            return channelTopUpPayload(credential);
        }
        if (command.operation() == PaymentOperation.SETTLE) {
            return map("action", "voucher",
                    "channelId", credential.channelId(),
                    "cumulativeAmount", credential.cumulativeAmount(),
                    "voucherSignature", credential.signature(),
                    "payeeSignature", credential.payeeSignature(),
                    "nonce", credential.nonce(),
                    "deadline", credential.deadline());
        }
        if (command.operation() != PaymentOperation.OPEN) {
            throw new PaymentException("APP_INVALID_OPERATION",
                    "channel operation is not mapped to the unified settle endpoint");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("action", "open");
        body.put("channelId", credential.channelId());
        body.put("salt", credential.salt());
        body.put("authorizedSigner", lc(credential.authorizedSigner()));
        if (credential.authorization() != null) {
            Eip3009Credential authorization = credential.authorization();
            body.put("type", "authorization");
            body.put("authorization", map("from", lc(authorization.from()),
                    "to", lc(authorization.to()),
                    "value", authorization.value(),
                    "validAfter", Long.toString(authorization.validAfter()),
                    "validBefore", Long.toString(authorization.validBefore()),
                    "nonce", authorization.nonce()));
            body.put("signature", authorization.signature());
        } else if (credential.transactionHash() != null) {
            body.put("type", "hash");
            body.put("hash", credential.transactionHash());
        } else {
            throw new PaymentException("APP_INVALID_CREDENTIAL",
                    "channel open requires an authorization or transaction hash");
        }
        return body;
    }

    private Map<String, Object> channelTopUpPayload(ChannelVoucherCredential credential) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("action", "topup");
        body.put("channelId", credential.channelId());
        body.put("additionalDeposit", credential.additionalDeposit());
        body.put("topUpSalt", credential.topUpSalt());
        if (credential.authorization() != null) {
            Eip3009Credential authorization = credential.authorization();
            body.put("type", "authorization");
            body.put("authorization", map("from", lc(authorization.from()),
                    "to", lc(authorization.to()),
                    "value", authorization.value(),
                    "validAfter", Long.toString(authorization.validAfter()),
                    "validBefore", Long.toString(authorization.validBefore()),
                    "nonce", authorization.nonce()));
            body.put("signature", authorization.signature());
        } else if (credential.transactionHash() != null) {
            body.put("type", "hash");
            body.put("hash", credential.transactionHash());
        } else {
            throw new PaymentException("APP_INVALID_CREDENTIAL",
                    "channel topUp requires an authorization or transaction hash");
        }
        return body;
    }

    private void addSubscriptionRequest(Map<String, Object> request,
                                        SubscriptionIntent intent,
                                        SubscriptionCredential credential) {
        SubscriptionCredential.SubscriptionTerms terms = credential.terms();
        request.put("periodMode", terms.periodMode() == 0 ? "fixed_seconds" : "calendar_month");
        request.put("periodSec", intent.periodSec());
        request.put("maxPeriods", intent.maxPeriods());
        request.put("startAt", intent.startAt().getEpochSecond());
        if (intent.plan() != null) {
            request.put("plan", map("id", SubscriptionPlanId.canonical(intent.plan().planId()),
                    "tier", intent.plan().tier()));
        }
        if (intent.initialCharge() != null) {
            request.put("initialCharge", map("periods", intent.initialCharge().periodCount(),
                    "amount", intent.initialCharge().totalAmount()));
        }
        if (terms.changeFromSubId() != null && !terms.changeFromSubId().isBlank()
                && !terms.changeFromSubId().matches("0x0{64}")) {
            request.put("changeFrom", map("fromSubId", terms.changeFromSubId(),
                    "effectiveAt", switch (terms.changeEffectiveAt()) {
                        case 1 -> "immediate";
                        case 2 -> "period_end";
                        default -> throw new IllegalArgumentException("invalid changeEffectiveAt for changeFrom");
                    }));
        }
        request.put("termsDeadline", terms.termsDeadline());
        request.put("salt", terms.salt());
        request.put("permitHash", terms.permitHash());
        request.put("subscriptionContract", lc(intent.contract()));
        request.put("facilitator", lc(terms.facilitator()));
    }

    private static String offeredAmount(PaymentOffer offer) {
        if (offer.intent() instanceof ExactIntent exact) return exact.amount();
        if (offer.intent() instanceof MeteredIntent metered) return metered.ceiling();
        if (offer.intent() instanceof ChannelIntent channel) return channel.deposit();
        if (offer.intent() instanceof SubscriptionIntent subscription) {
            return subscription.amountPerPeriod();
        }
        throw new PaymentException("APP_INVALID_INTENT", "unsupported APP intent");
    }

    private static String wireIntent(PaymentOffer offer) {
        return switch (offer.intent().kind()) {
            case "exact" -> "charge";
            case "metered" -> "upto";
            case "channel" -> "session";
            case "subscription" -> "subscription";
            default -> throw new PaymentException("APP_INVALID_INTENT",
                    "unsupported APP intent: " + offer.intent().kind());
        };
    }

    private static String wireType(GatewayCommand command) {
        PaymentCredential credential = command.mandate().credential();
        if (credential instanceof Eip3009Credential) return "authorization";
        if (credential instanceof Permit2Credential || credential instanceof SubscriptionCredential) {
            return "permit2";
        }
        if (credential instanceof ChannelVoucherCredential channel) {
            // A voucher omits the credential type. Restore the authorization mode for settlement.
            if (command.operation() == PaymentOperation.SETTLE) return "authorization";
            return channel.authorization() != null ? "authorization" : "hash";
        }
        throw new PaymentException("APP_INVALID_CREDENTIAL", "unsupported APP credential");
    }

    private static Map<String, Object> meter(MeteredIntent.Meter meter) {
        return map("unit", meter.unit(), "unitPrice", meter.unitPrice(),
                "description", meter.description());
    }

    private static Map<String, Object> eip712Domain(PaymentOffer.Eip712Domain domain) {
        if (domain == null) return Map.of();
        return map("name", domain.name(), "version", domain.version(),
                "chainId", domain.chainId(), "verifyingContract", lc(domain.verifyingContract()));
    }

    private static String source(GatewayCommand command) {
        return "did:pkh:" + command.offer().network() + ":" + lc(command.mandate().payer());
    }

    private static String lc(String address) {
        return address == null ? null : address.toLowerCase(Locale.ROOT);
    }

    private static long chainId(String network) {
        if (network == null || !network.startsWith("eip155:")) {
            throw new PaymentException("APP_INVALID_NETWORK", "Facilitator requires eip155:<chainId>");
        }
        return Long.parseLong(network.substring("eip155:".length()));
    }

    private static String realm(PaymentOffer offer) {
        if (offer.resource() != null && offer.resource().url() != null) {
            try {
                String host = URI.create(offer.resource().url()).getHost();
                if (host != null && !host.isBlank()) return host;
            } catch (IllegalArgumentException ignored) {
                // The APP offer validator owns resource URL policy; use the payee as a stable realm here.
            }
        }
        return offer.payee();
    }

    private static String description(PaymentOffer offer) {
        if (offer.resource() != null && offer.resource().description() != null) {
            return offer.resource().description();
        }
        if (offer.intent() instanceof ExactIntent exact) return exact.memo();
        if (offer.intent() instanceof MeteredIntent metered) return metered.memo();
        if (offer.intent() instanceof ChannelIntent channel) return channel.memo();
        if (offer.intent() instanceof SubscriptionIntent subscription) return subscription.memo();
        return null;
    }

    private static String encoded(Object value) {
        try {
            byte[] json = CANONICAL_JSON.writeValueAsBytes(value);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(json);
        } catch (Exception e) {
            throw new PaymentException("APP_WIRE_ENCODING_FAILED",
                    "could not encode Facilitator challenge: " + e.getMessage());
        }
    }

    private static Map<String, Object> map(Object... entries) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int i = 0; i < entries.length; i += 2) {
            Object value = entries[i + 1];
            if (value != null) result.put((String) entries[i], value);
        }
        return result;
    }
}

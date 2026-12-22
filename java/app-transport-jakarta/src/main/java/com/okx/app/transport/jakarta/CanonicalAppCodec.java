package com.okx.app.transport.jakarta;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.okx.app.core.OfferHasher;
import com.okx.app.core.AppChallengeSigner;
import com.okx.app.core.PaymentException;
import com.okx.app.protocol.JsonSupport;
import com.okx.app.protocol.PaymentChallenge;
import com.okx.app.protocol.PaymentCredentialEnvelope;
import com.okx.app.protocol.PaymentMandate;
import com.okx.app.protocol.PaymentOffer;
import com.okx.app.protocol.PaymentReceipt;
import com.okx.app.protocol.Protocol;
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
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Current Challenge/Credential/Receipt APP/1 HTTP binding. */
final class CanonicalAppCodec {
    private static final ObjectMapper JSON = JsonSupport.MAPPER.copy()
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    // Consume unescaped spans and escape pairs possessively. One recursive
    // regex iteration per base64 character overflowed on larger change offers.
    private static final Pattern AUTH_PARAM = Pattern.compile("(\\w+)=\"((?:[^\"\\\\]++|\\\\.)*+)\"");
    private static final List<String> CHALLENGE_FIELDS = List.of(
            "id", "realm", "protocol", "method", "intent", "expires", "opaque", "request");
    private final AppChallengeSigner challengeSigner;

    CanonicalAppCodec() {
        this(AppChallengeSigner.ephemeral());
    }

    CanonicalAppCodec(AppChallengeSigner challengeSigner) {
        this.challengeSigner = Objects.requireNonNull(challengeSigner, "challengeSigner");
    }

    PaymentChallenge issue(PaymentOffer offer, OfferHasher hasher) {
        String encodedOffer = encoded(offer);
        String opaque = encoded(map("offerId", offer.offerId(), "offer", encodedOffer));
        PaymentChallenge unsigned = new PaymentChallenge("pending", realm(offer), Protocol.VERSION, "evm",
                wireIntent(offer), offer.validBefore(), opaque, encoded(request(offer)));
        return new PaymentChallenge(challengeSigner.sign(unsigned), unsigned.realm(), unsigned.protocol(),
                unsigned.method(), unsigned.intent(), unsigned.expires(), unsigned.opaque(), unsigned.request());
    }

    String challengeHeader(PaymentChallenge challenge) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("id", challenge.id());
        fields.put("realm", challenge.realm());
        fields.put("protocol", challenge.protocol());
        fields.put("method", challenge.method());
        fields.put("intent", challenge.intent());
        fields.put("expires", challenge.expires().toString());
        fields.put("opaque", challenge.opaque());
        fields.put("request", challenge.request());
        List<String> values = new ArrayList<>();
        CHALLENGE_FIELDS.forEach(name -> values.add(name + "=\"" + quote(fields.get(name)) + "\""));
        return "Payment " + String.join(", ", values);
    }

    PaymentChallenge parseChallengeHeader(String header) {
        String value = Objects.requireNonNull(header, "challenge header").trim();
        if (value.regionMatches(true, 0, "WWW-Authenticate:", 0, 17)) {
            value = value.substring(value.indexOf(':') + 1).trim();
        }
        if (!value.startsWith("Payment ")) throw new IllegalArgumentException("not a Payment challenge");
        Map<String, String> values = new LinkedHashMap<>();
        Matcher matcher = AUTH_PARAM.matcher(value.substring("Payment ".length()));
        while (matcher.find()) values.put(matcher.group(1), unquote(matcher.group(2)));
        for (String field : CHALLENGE_FIELDS) {
            if (!values.containsKey(field)) throw new IllegalArgumentException("challenge missing " + field);
        }
        return new PaymentChallenge(values.get("id"), values.get("realm"), values.get("protocol"),
                values.get("method"), values.get("intent"), Instant.parse(values.get("expires")),
                values.get("opaque"), values.get("request"));
    }

    PaymentCredentialEnvelope credential(String authorization) {
        String value = Objects.requireNonNull(authorization, "authorization").trim();
        if (!value.regionMatches(true, 0, "Payment ", 0, 8)) {
            throw new IllegalArgumentException("Authorization must use the Payment scheme");
        }
        return decoded(value.substring(8).trim(), PaymentCredentialEnvelope.class);
    }

    PaymentOffer validateAndReadOffer(PaymentCredentialEnvelope envelope, OfferHasher hasher) {
        PaymentChallenge challenge = envelope.challenge();
        JsonNode opaque = decodedTree(challenge.opaque());
        String encodedOffer = requiredText(opaque, "offer");
        PaymentOffer offer = decoded(encodedOffer, PaymentOffer.class);
        if (!offer.offerId().equals(requiredText(opaque, "offerId"))) invalid("opaque offerId mismatch");
        JsonNode actualRequest = decodedTree(challenge.request());
        PaymentChallenge challengeForVerification = challenge;
        if (offer.intent() instanceof SubscriptionIntent && actualRequest.isObject()) {
            JsonNode normalized = actualRequest.deepCopy();
            ((ObjectNode) normalized).remove(List.of("termsDeadline", "salt", "permitHash"));
            challengeForVerification = new PaymentChallenge(challenge.id(), challenge.realm(),
                    challenge.protocol(), challenge.method(), challenge.intent(), challenge.expires(),
                    challenge.opaque(), encoded(normalized));
        }
        if (!challengeSigner.verify(challengeForVerification)) invalid("challenge id mismatch");
        if (!challenge.expires().equals(offer.validBefore())) invalid("challenge expiry mismatch");
        if (!challenge.realm().equals(realm(offer))) invalid("challenge realm mismatch");
        if (!challenge.intent().equals(wireIntent(offer))) invalid("challenge intent mismatch");
        actualRequest = actualRequest.deepCopy();
        if (offer.intent() instanceof SubscriptionIntent && actualRequest instanceof ObjectNode object) {
            // Buyer-populated signed fields are allowed additions, never replacements of seller terms.
            object.remove(List.of("termsDeadline", "salt", "permitHash"));
        }
        JsonNode expectedRequest = JSON.valueToTree(request(offer));
        if (!canonicalJson(actualRequest).equals(canonicalJson(expectedRequest))) invalid("challenge request mismatch");
        return offer;
    }

    PaymentMandate mandate(PaymentCredentialEnvelope envelope, PaymentOffer offer,
                            OfferHasher hasher) {
        JsonNode payload = envelope.payload();
        JsonNode request = decodedTree(envelope.challenge().request());
        String payer = payer(envelope);
        PaymentCredential credential = switch (envelope.challenge().intent()) {
            case "charge" -> immediateCredential(payload, request, payer, false);
            case "upto" -> immediateCredential(payload, request, payer, true);
            case "session" -> sessionCredential(payload);
            case "subscription" -> subscriptionCredential(payload, request, payer);
            default -> throw new IllegalArgumentException("unsupported APP intent");
        };
        return new PaymentMandate(null,
                new PaymentMandate.OfferRef(offer.offerId(), hasher.hash(offer)),
                payer, credential, Instant.now(), envelope.challenge(), envelope.source());
    }

    String receipt(PaymentReceipt receipt, PaymentOffer offer, String payer) {
        Map<String, Object> body = map(
                "success", receipt.status() == PaymentReceipt.Status.success,
                "status", receipt.status().name(),
                "protocol", Protocol.VERSION,
                "method", "evm",
                "intent", wireIntent(offer),
                "offerId", receipt.offerId(),
                "payer", payer,
                "settledAmount", receipt.settledAmount(),
                "timestamp", receipt.issuedAt().toString());
        if (receipt.onchain() != null && receipt.onchain().txHash() != null) {
            body.put("reference", receipt.onchain().txHash());
        }
        if (receipt.failure() != null) {
            body.put("errorReason", receipt.failure().code());
            body.put("errorMessage", receipt.failure().message());
        }
        return encoded(body);
    }

    private PaymentCredential immediateCredential(JsonNode payload, JsonNode request,
                                                  String payer, boolean metered) {
        String type = requiredText(payload, "type");
        if ("authorization".equals(type)) {
            if (metered) invalid("upto supports Permit2 only");
            return eip3009(payload, requiredText(payload, "signature"));
        }
        if (!"permit2".equals(type)) invalid("unsupported immediate credential type");
        JsonNode permitDetails = request.path("methodDetails").path("permit2");
        JsonNode witness = payload.path("witness");
        String facilitator = text(witness, "facilitator");
        if (metered && facilitator == null) invalid("upto witness requires facilitator");
        return new Permit2Credential(requiredText(permitDetails, "permit2Address"),
                new Permit2Credential.Permitted(requiredText(payload, "token"),
                        requiredText(payload, "amount")),
                requiredText(payload, "spender"), requiredText(payload, "nonce"),
                requiredLong(payload, "deadline"), requiredText(payload, "signature"),
                new Permit2Credential.Witness(requiredText(witness, "to"), facilitator,
                        requiredLong(witness, "validAfter")));
    }

    private PaymentCredential sessionCredential(JsonNode payload) {
        String action = requiredText(payload, "action");
        Eip3009Credential authorization = null;
        if (payload.hasNonNull("authorization")) {
            authorization = eip3009(payload.get("authorization"), requiredText(payload, "signature"));
        }
        String signature = first(text(payload, "voucherSignature"), text(payload, "signature"));
        return new ChannelVoucherCredential(action, text(payload, "channelId"),
                text(payload, "cumulativeAmount"), payload.path("seq").asLong(0), signature,
                text(payload, "hash"), authorization, text(payload, "salt"),
                text(payload, "authorizedSigner"), text(payload, "additionalDeposit"),
                text(payload, "topUpSalt"), text(payload, "payeeSignature"),
                text(payload, "nonce"), text(payload, "deadline"));
    }

    private PaymentCredential subscriptionCredential(JsonNode payload, JsonNode request,
                                                     String payer) {
        for (String field : List.of("termsDeadline", "salt", "permitHash")) {
            if (text(request, field) == null) {
                invalid("subscription credential challenge.request missing or invalid field: " + field
                        + "; Buyer signing must echo the actual signed termsDeadline, salt and permitHash");
            }
        }
        JsonNode plan = request.path("plan");
        JsonNode initial = request.path("initialCharge");
        JsonNode change = request.path("changeFrom");
        int initialPeriods = initial.isObject() ? initial.path("periods").asInt() : 0;
        String initialAmount = initial.isObject() ? requiredText(initial, "amount") : "0";
        String changeFrom = change.isObject() ? requiredText(change, "fromSubId") : "0x" + "0".repeat(64);
        int effectiveAt = 0;
        if (change.isObject()) {
            effectiveAt = switch (requiredText(change, "effectiveAt")) {
                case "immediate" -> 1;
                case "period_end" -> 2;
                default -> throw new IllegalArgumentException("invalid changeFrom.effectiveAt");
            };
        }
        SubscriptionCredential.SubscriptionTerms terms = new SubscriptionCredential.SubscriptionTerms(
                payer, requiredText(request, "recipient"), requiredText(request, "facilitator"),
                requiredText(request, "currency"), requiredText(request, "amount"),
                requiredLong(request, "periodSec"), requiredInt(request, "maxPeriods"),
                requiredLong(request, "startAt"), initialPeriods, initialAmount,
                requiredLong(request, "termsDeadline"), requiredText(request, "permitHash"),
                requiredText(request, "salt"), requiredInt(plan, "tier"), changeFrom, effectiveAt,
                "calendar_month".equals(requiredText(request, "periodMode")) ? 1 : 0,
                requiredText(plan, "id"));
        SubscriptionCredential.PermitSingle permit = new SubscriptionCredential.PermitSingle(
                new SubscriptionCredential.PermitDetails(requiredText(payload, "token"),
                        requiredText(payload, "allowance"), requiredLong(payload, "expiration"),
                        requiredLong(payload, "nonce")),
                requiredText(payload, "spender"), requiredText(payload, "sigDeadline"));
        return new SubscriptionCredential(requiredLong(request.path("methodDetails"), "chainId"),
                terms, permit, requiredText(payload, "termsSignature"),
                requiredText(payload, "signature"), false);
    }

    private Eip3009Credential eip3009(JsonNode value, String signature) {
        SignatureParts parts = signature(signature);
        return new Eip3009Credential(requiredText(value, "from"), requiredText(value, "to"),
                requiredText(value, "value"), requiredLong(value, "validAfter"),
                requiredLong(value, "validBefore"), requiredText(value, "nonce"),
                parts.v(), parts.r(), parts.s());
    }

    private Map<String, Object> request(PaymentOffer offer) {
        Map<String, Object> result = map(
                "amount", amount(offer), "currency", lc(offer.asset()), "recipient", lc(offer.payee()),
                "description", description(offer), "externalId", offer.offerId());
        if (offer.resource() != null) {
            result.put("resource", map("url", offer.resource().url(),
                    "description", offer.resource().description()));
        }
        if (offer.intent() instanceof MeteredIntent metered) result.put("meter", meter(metered.meter()));
        if (offer.intent() instanceof ChannelIntent channel) {
            result.put("channelContract", lc(channel.contract()));
            if (channel.meter() != null) result.put("meter", meter(channel.meter()));
        }
        if (offer.intent() instanceof SubscriptionIntent subscription) {
            result.put("subscriptionContract", lc(subscription.contract()));
            result.put("periodMode", subscription.periodMode().name());
            result.put("periodSec", subscription.periodSec());
            result.put("maxPeriods", subscription.maxPeriods());
            result.put("startAt", subscription.startAt().equals(Instant.EPOCH)
                    ? 0 : subscription.startAt().getEpochSecond());
            result.put("plan", map("id", subscription.plan().planId(),
                    "tier", subscription.plan().tier()));
            if (subscription.initialCharge() != null) {
                result.put("initialCharge", map("periods", subscription.initialCharge().periodCount(),
                        "amount", subscription.initialCharge().totalAmount()));
            }
            result.put("facilitator", lc(offer.facilitator().address()));
            if (subscription.changeFrom() != null) result.put("changeFrom", map(
                    "fromSubId", subscription.changeFrom().fromSubId(),
                    "effectiveAt", subscription.changeFrom().effectiveAt().name()));
        }
        result.put("methodDetails", methodDetails(offer));
        return result;
    }

    private Map<String, Object> methodDetails(PaymentOffer offer) {
        Map<String, Object> result = map("chainId", chainId(offer.network()), "feePayer", true,
                "acceptedTypes", acceptedTypes(offer));
        if (offer.intent() instanceof ChannelIntent channel) {
            result.put("escrowContract", lc(channel.contract()));
        }
        PaymentOffer.SigningHint hint = offer.signingHint();
        if (hint.permit2Address() != null && hint.permit2Spender() != null) {
            Map<String, Object> permit2 = map("permit2Address", lc(hint.permit2Address()),
                    "spender", lc(hint.permit2Spender()), "eip712Domain", domain(hint.eip712Domain()));
            if (offer.intent() instanceof MeteredIntent) {
                permit2.put("facilitator", lc(offer.facilitator().address()));
            }
            result.put("permit2", permit2);
        }
        return result;
    }

    private List<String> acceptedTypes(PaymentOffer offer) {
        if (offer.intent() instanceof MeteredIntent || offer.intent() instanceof SubscriptionIntent) {
            return List.of("permit2");
        }
        List<String> values = new ArrayList<>();
        for (String type : offer.signingHint().credentialTypes()) {
            String wire = switch (type) {
                case "eip3009" -> "authorization";
                case "permit2", "subscription" -> "permit2";
                case "channel-voucher" -> "authorization";
                case "hash" -> offer.intent() instanceof ChannelIntent ? "hash" : null;
                default -> null;
            };
            if (wire != null && !values.contains(wire)) values.add(wire);
        }
        return List.copyOf(values);
    }

    private static Map<String, Object> domain(PaymentOffer.Eip712Domain domain) {
        if (domain == null) return Map.of();
        return map("name", domain.name(), "version", domain.version(), "chainId", domain.chainId(),
                "verifyingContract", lc(domain.verifyingContract()), "salt", domain.salt());
    }

    private static Map<String, Object> meter(MeteredIntent.Meter meter) {
        return map("unit", meter.unit(), "unitPrice", meter.unitPrice(),
                "description", meter.description());
    }

    private String payer(PaymentCredentialEnvelope envelope) {
        String direct = text(envelope.payload(), "from");
        if (direct != null) return lc(direct);
        String nested = text(envelope.payload().path("authorization"), "from");
        if (nested != null) return lc(nested);
        String source = envelope.source();
        if (source != null && source.matches("(?i)^did:pkh:eip155:[0-9]+:0x[0-9a-f]{40}$")) {
            return lc(source.substring(source.lastIndexOf(':') + 1));
        }
        invalid("credential payer is missing");
        return null;
    }

    private static SignatureParts signature(String signature) {
        if (signature == null || !signature.matches("(?i)^0x[0-9a-f]{130}$")) {
            throw new IllegalArgumentException("signature must be 65-byte hex");
        }
        String r = signature.substring(0, 66);
        String s = "0x" + signature.substring(66, 130);
        int v = Integer.parseInt(signature.substring(130, 132), 16);
        if (v < 27) v += 27;
        return new SignatureParts(v, r, s);
    }

    private static String wireIntent(PaymentOffer offer) {
        return switch (offer.intent().kind()) {
            case "exact" -> "charge";
            case "metered" -> "upto";
            case "channel" -> "session";
            case "subscription" -> "subscription";
            default -> throw new IllegalArgumentException("unsupported APP intent");
        };
    }

    private static String amount(PaymentOffer offer) {
        if (offer.intent() instanceof ExactIntent exact) return exact.amount();
        if (offer.intent() instanceof MeteredIntent metered) return metered.ceiling();
        if (offer.intent() instanceof ChannelIntent channel) return channel.deposit();
        if (offer.intent() instanceof SubscriptionIntent subscription) return subscription.amountPerPeriod();
        throw new IllegalArgumentException("unsupported APP intent");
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

    private static String realm(PaymentOffer offer) {
        if (offer.resource() != null && offer.resource().url() != null) {
            try {
                String host = URI.create(offer.resource().url()).getHost();
                if (host != null && !host.isBlank()) return host;
            } catch (IllegalArgumentException ignored) {
                // Fall through to stable seller identity.
            }
        }
        return offer.payee();
    }

    private static long chainId(String network) {
        if (network == null || !network.startsWith("eip155:")) invalid("network must be eip155:<chainId>");
        return Long.parseLong(network.substring("eip155:".length()));
    }

    private static String requiredText(JsonNode node, String field) {
        String value = text(node, field);
        if (value == null) invalid("missing field: " + field);
        return value;
    }

    private static String text(JsonNode node, String field) {
        if (node == null || node.isMissingNode()) return null;
        JsonNode value = node.get(field);
        return value == null || value.isNull() || value.asText().isBlank() ? null : value.asText();
    }

    private static long requiredLong(JsonNode node, String field) {
        try {
            return Long.parseLong(requiredText(node, field));
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException(field + " must be an integer", error);
        }
    }

    private static int requiredInt(JsonNode node, String field) {
        return Math.toIntExact(requiredLong(node, field));
    }

    private static String encoded(Object value) {
        try {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(JSON.writeValueAsBytes(value));
        } catch (Exception error) {
            throw new IllegalArgumentException("unable to encode APP value", error);
        }
    }

    private static <T> T decoded(String value, Class<T> type) {
        try {
            return JSON.readValue(Base64.getUrlDecoder().decode(value), type);
        } catch (Exception error) {
            throw new IllegalArgumentException("invalid base64url APP value", error);
        }
    }

    private static JsonNode decodedTree(String value) {
        return decoded(value, JsonNode.class);
    }

    private static String canonicalJson(JsonNode value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (Exception error) {
            throw new IllegalArgumentException("unable to canonicalize APP value", error);
        }
    }

    private static String lc(String value) {
        return value == null ? null : value.toLowerCase(Locale.ROOT);
    }

    private static String first(String... values) {
        for (String value : values) if (value != null && !value.isBlank()) return value;
        return null;
    }

    private static String quote(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String unquote(String value) {
        return value.replaceAll("\\\\(.)", "$1");
    }

    private static void invalid(String message) {
        throw new PaymentException("APP_INVALID_CREDENTIAL", message);
    }

    private static Map<String, Object> map(Object... entries) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int index = 0; index < entries.length; index += 2) {
            Object value = entries[index + 1];
            if (value != null) result.put((String) entries[index], value);
        }
        return result;
    }

    private record SignatureParts(int v, String r, String s) {}
}

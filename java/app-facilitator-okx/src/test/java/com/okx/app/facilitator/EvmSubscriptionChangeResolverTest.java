package com.okx.app.facilitator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.okx.app.core.GatewayCommand;
import com.okx.app.core.PaymentOperation;
import com.okx.app.crypto.SubscriptionCrypto;
import com.okx.app.protocol.*;
import com.okx.app.protocol.credential.SubscriptionCredential;
import com.okx.app.protocol.intent.SubscriptionIntent;
import org.junit.jupiter.api.Test;
import org.web3j.crypto.Hash;
import org.web3j.utils.Numeric;

import java.math.BigInteger;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.*;

class EvmSubscriptionChangeResolverTest {
    static final String CONTRACT = a(1), SUB = b(2), HASH = b(3), OLD_HASH = b(4), BLOCK = b(5), RELAYER = a(6);
    static final String CANCEL_HASH = b(8);
    static final String PAYER = a(7), MERCHANT = a(8), FACILITATOR = a(9), TOKEN = a(10);
    static final SubscriptionCredential.SubscriptionTerms TERMS = new SubscriptionCredential.SubscriptionTerms(PAYER, MERCHANT,
            FACILITATOR, TOKEN, "1", 1800, 3, 0, 0, "0", 2_100_000_000, b(11), b(12), 1, SUB, 2, 0, b(15));
    static final String NEW = Numeric.toHexString(SubscriptionCrypto.termsDigest(TERMS, 196, CONTRACT));
    static final SubscriptionChangeReferenceResolver.Context CONTEXT = new SubscriptionChangeReferenceResolver.Context(
            "schedule", "change-evidence", SUB, NEW, 196L, CONTRACT, 1, null, null);

    @Test void canonicalScheduleAndCancelPendingAreBoundToTheirOwnEventsAndCallData() throws Exception {
        for (boolean cancel : List.of(false, true)) {
            Fixture f = new Fixture(cancel);
            assertThat(f.resolver().resolve(f.context)).isEqualTo(HASH);
        }
    }

    @Test void rejectsPriorUpgradeWrongTermsNonceChainContractReceiptOrCanonicalBlock() throws Exception {
        Fixture f = new Fixture(false); f.tx.put("hash", OLD_HASH); assertThat(f.resolver().resolve(f.context)).isNull();
        f = new Fixture(false); f.tx.put("input", "0xbbd15133" + f.tx.path("input").asText().substring(10)); assertThat(f.resolver().resolve(f.context)).isNull();
        f = new Fixture(false); String input = f.tx.path("input").asText();
        f.tx.put("input", input.substring(0, 10 + 4 * 64) + word("2") + input.substring(10 + 5 * 64));
        assertThat(f.resolver().resolve(f.context)).isNull();
        f = new Fixture(false); f.chain = "0x1"; assertThat(f.resolver().resolve(f.context)).isNull();
        f = new Fixture(false); f.receipt.put("status", "0x0"); assertThat(f.resolver().resolve(f.context)).isNull();
        f = new Fixture(false); f.block.put("hash", OLD_HASH); assertThat(f.resolver().resolve(f.context)).isNull();
        f = new Fixture(true); var c = f.context;
        assertThat(f.resolver().resolve(new SubscriptionChangeReferenceResolver.Context(c.action(), c.offerId(), SUB, NEW,
                196L, CONTRACT, null, "2", c.deadline()))).isNull();
    }

    @Test void gatewayStripsStaleReferenceAndResumesOnlyCurrentActionWithoutAnotherPostOrOfferRead() throws Exception {
        AtomicInteger posts = new AtomicInteger(); AtomicBoolean proven = new AtomicBoolean();
        var config = new OkxFacilitatorConfig("offline-placeholder", "offline-placeholder", "offline-placeholder");
        config.httpExecutor = (method, uri, body, headers, timeout) -> {
            assertThat(method).isEqualTo("POST"); posts.incrementAndGet();
            return new HttpExecutor.HttpResult(200, JsonSupport.MAPPER.createObjectNode().put("protocol", "app/1")
                    .put("offerId", CONTEXT.offerId()).put("intent", "subscription").put("method", "evm")
                    .put("success", true).put("status", "success").put("payer", PAYER)
                    .put("reference", uri.getPath().endsWith("cancel-pending-change") ? HASH : OLD_HASH).put("settledAmount", "2").toString());
        };
        config.subscriptionChangeReferenceResolver = c -> { assertThat(c.newSubId()).isEqualTo(NEW);
            return proven.get() ? "schedule".equals(c.action()) ? HASH : CANCEL_HASH : null; };
        var gateway = new OkxFacilitatorGateway(config);
        var command = command();
        var accepted = gateway.execute(command).toReceipt(CONTEXT.offerId());
        assertThat(accepted.status()).isEqualTo(PaymentReceipt.Status.pending);
        assertThat(accepted.onchain()).isNull(); assertThat(accepted.settledAmount()).isEqualTo("0");
        proven.set(true);
        var recovered = gateway.resume(command, accepted);
        assertThat(recovered.status()).isEqualTo(PaymentReceipt.Status.success);
        assertThat(recovered.transactionHash()).isEqualTo(HASH); assertThat(recovered.amount()).isEqualTo("0");
        assertThat(posts).hasValue(1);
        var cancelled = gateway.subscriptionCancelPendingChange(CONTEXT.offerId(),
                new SubscriptionPendingChangeCancelAuthorization(SUB, NEW, "1", 2_100_000_000, "offline-not-replayed"), true);
        assertThat(cancelled.onchain().txHash()).isEqualTo(CANCEL_HASH); assertThat(cancelled.settledAmount()).isEqualTo("0");
        assertThat(posts).hasValue(2);
        config.subscriptionChangeReferenceResolver = null;
        var unverified = new OkxFacilitatorGateway(config).execute(command);
        assertThat(unverified.status()).isEqualTo(PaymentReceipt.Status.pending); assertThat(unverified.transactionHash()).isNull();
    }

    @Test void paginatedEvidenceReadsRespectHundredBlockLimitWithoutGapsOrWrites() throws Exception {
        var ranges = new ArrayList<List<Integer>>();
        var resolver = new EvmSubscriptionChangeResolver(196, CONTRACT, (method, params) -> {
            if (method.equals("eth_chainId")) return JsonSupport.MAPPER.valueToTree("0xc4");
            if (method.equals("eth_blockNumber")) return JsonSupport.MAPPER.valueToTree("0x100");
            assertThat(method).isEqualTo("eth_getLogs");
            var filter = (java.util.Map<?, ?>) params.get(0);
            ranges.add(List.of(Numeric.toBigInt(filter.get("fromBlock").toString()).intValueExact(),
                    Numeric.toBigInt(filter.get("toBlock").toString()).intValueExact()));
            return JsonSupport.MAPPER.createArrayNode();
        }, 251);
        assertThat(resolver.resolve(CONTEXT)).isNull();
        assertThat(ranges).containsExactly(List.of(157, 256), List.of(57, 156), List.of(6, 56));
    }

    private static GatewayCommand command() {
        var intent = new SubscriptionIntent("1", SubscriptionIntent.AmountMode.fixed, 1800,
                SubscriptionIntent.PeriodMode.fixed_seconds, 3, Instant.EPOCH, CONTRACT,
                new SubscriptionIntent.Plan(b(15), "basic", "offline", 1, List.of()), null, SubscriptionIntent.RefundPolicy.no_prorate,
                null, new SubscriptionIntent.ChangeFrom(SUB, SubscriptionIntent.ChangeEffectiveAt.period_end));
        var offer = new PaymentOffer(null, CONTEXT.offerId(), "eip155:196", TOKEN, MERCHANT, intent, PaymentOffer.Mode.persistent,
                null, new PaymentOffer.FacilitatorRef(FACILITATOR, null, null, List.of("subscription")), Instant.now().plusSeconds(30_000),
                null, new PaymentOffer.SigningHint(List.of("subscription"), null, null, null, null));
        var permit = new SubscriptionCredential.PermitSingle(new SubscriptionCredential.PermitDetails(TOKEN, "14", 2_100_000_000, 1), CONTRACT, "2100000000");
        var credential = new SubscriptionCredential(196, TERMS, permit, "offline-terms", "offline-permit", true);
        var mandate = new PaymentMandate(null, new PaymentMandate.OfferRef(offer.offerId(), b(1)), PAYER, credential, Instant.now());
        return new GatewayCommand(offer, mandate, PaymentOperation.CHANGE, null, offer.offerId(), true);
    }

    private static final class Fixture {
        String chain = "0xc4";
        final SubscriptionChangeReferenceResolver.Context context;
        final ObjectNode log = JsonSupport.MAPPER.createObjectNode(), tx = JsonSupport.MAPPER.createObjectNode(),
                receipt = JsonSupport.MAPPER.createObjectNode(), block = JsonSupport.MAPPER.createObjectNode();
        Fixture(boolean cancel) {
            context = cancel ? new SubscriptionChangeReferenceResolver.Context("cancel-pending", CONTEXT.offerId(), SUB, NEW,
                    196L, CONTRACT, null, "1", 2_100_000_000L) : CONTEXT;
            String input;
            if (cancel) input = Hash.sha3String("cancelPendingChange((bytes32,bytes32,bytes32,uint64,bytes))").substring(0, 10)
                    + word("32") + word(SUB) + word(NEW) + word("1") + word("2100000000") + word("160") + word("65") + "ab".repeat(65) + "00".repeat(31);
            else {
                List<String> values = new ArrayList<>(List.of(PAYER, MERCHANT, FACILITATOR, TOKEN, "1", "1800", "3", "0", "0", "0",
                        "2100000000", b(11), b(12), "1", SUB, "2", "0", TOKEN, "14", "2100000000", "1", CONTRACT, "2100000000", "800", "928"));
                input = "0xcd7af691" + values.stream().map(EvmSubscriptionChangeResolverTest::word).reduce("", String::concat)
                        + word("65") + "ab".repeat(65) + "00".repeat(31) + word("65") + "cd".repeat(65) + "00".repeat(31);
            }
            String topic = Hash.sha3String(cancel ? "PendingChangeCanceled(bytes32,address)" : "DowngradeScheduled(bytes32,bytes32,uint8)");
            log.put("address", CONTRACT).put("transactionHash", HASH).put("blockHash", BLOCK).put("blockNumber", "0x63")
                    .put("data", cancel ? "0x" : "0x" + word("1"));
            log.putArray("topics").add(topic).add(SUB).add(cancel ? "0x" + word(RELAYER) : NEW);
            tx.put("hash", HASH).put("to", CONTRACT).put("from", RELAYER).put("input", input);
            receipt.put("status", "0x1").put("to", CONTRACT).put("transactionHash", HASH).put("blockHash", BLOCK).put("blockNumber", "0x63");
            receipt.putArray("logs").add(log); block.put("hash", BLOCK);
        }
        EvmSubscriptionChangeResolver resolver() {
            return new EvmSubscriptionChangeResolver(196, CONTRACT, (method, params) -> switch (method) {
                case "eth_chainId" -> JsonSupport.MAPPER.valueToTree(chain);
                case "eth_blockNumber" -> JsonSupport.MAPPER.valueToTree("0x64");
                case "eth_getLogs" -> JsonSupport.MAPPER.valueToTree(List.of(log));
                case "eth_getTransactionByHash" -> tx;
                case "eth_getTransactionReceipt" -> receipt;
                case "eth_getBlockByNumber" -> block;
                default -> throw new AssertionError("unexpected RPC");
            }, 100);
        }
    }
    private static String word(String n) { return Numeric.toHexStringNoPrefixZeroPadded(n.startsWith("0x") ? Numeric.toBigInt(n) : new BigInteger(n), 64); }
    private static String a(int n) { return "0x" + String.format("%040x", n); }
    private static String b(int n) { return "0x" + String.format("%064x", n); }
}

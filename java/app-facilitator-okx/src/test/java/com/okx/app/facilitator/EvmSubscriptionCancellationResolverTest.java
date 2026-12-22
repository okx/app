package com.okx.app.facilitator;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.okx.app.protocol.JsonSupport;
import org.junit.jupiter.api.Test;
import org.web3j.crypto.Hash;

import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.math.BigInteger;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class EvmSubscriptionCancellationResolverTest {
    private static final String CONTRACT = "0x" + "1".repeat(40), SUB = "0x" + "2".repeat(64);
    private static final String HASH = "0x" + "3".repeat(64), BLOCK = "0x" + "4".repeat(64), RELAYER = "0x" + "5".repeat(40);
    private static final SubscriptionCancellationReferenceResolver.Context CONTEXT =
            new SubscriptionCancellationReferenceResolver.Context("offline", SUB, 0, 0, "1", 123L);

    @Test
    void successfulCurrentCancellationIsStrictlyBoundAndCanonical() throws Exception {
        Fixture f = new Fixture();
        assertThat(f.resolver().resolve(CONTEXT)).isEqualTo(HASH);
        assertThat(f.resolver().resolve(new SubscriptionCancellationReferenceResolver.Context("offline", SUB, 0, null, null, null))).isEqualTo(HASH);
        assertThat(f.resolver().resolve(new SubscriptionCancellationReferenceResolver.Context("offline", SUB, 0, 0, "2", 123L))).isNull();
    }
    @Test
    void rejectsFailedReceiptsCreateHashWrongContractChainAndReorg() throws Exception {
        Fixture f = new Fixture(); f.chain = "0x1"; assertThat(f.resolver().resolve(CONTEXT)).isNull();
        f = new Fixture(); f.receipt.put("status", "0x0"); assertThat(f.resolver().resolve(CONTEXT)).isNull();
        f = new Fixture(); f.tx.put("to", "0x" + "6".repeat(40)); assertThat(f.resolver().resolve(CONTEXT)).isNull();
        f = new Fixture(); f.tx.put("input", "0x78dea054" + f.tx.path("input").asText().substring(10)); assertThat(f.resolver().resolve(CONTEXT)).isNull();
        f = new Fixture(); f.block.put("hash", "0x" + "7".repeat(64)); assertThat(f.resolver().resolve(CONTEXT)).isNull();
    }
    @Test
    void logScansObeyXLayer100BlockLimitWithoutGaps() throws Exception {
        Fixture f = new Fixture(); List<List<BigInteger>> ranges = new ArrayList<>();
        f.log.put("blockNumber", "0x2616"); f.receipt.put("blockNumber", "0x2616"); // 9750, third range.
        var resolver = new EvmSubscriptionCancellationResolver(196, CONTRACT, (method, params) -> {
            if ("eth_getLogs".equals(method)) {
                Map<?, ?> filter = (Map<?, ?>) params.get(0);
                BigInteger start = new BigInteger(filter.get("fromBlock").toString().substring(2), 16);
                BigInteger end = new BigInteger(filter.get("toBlock").toString().substring(2), 16);
                assertThat(end.subtract(start).add(BigInteger.ONE)).isLessThanOrEqualTo(BigInteger.valueOf(100));
                ranges.add(List.of(start, end));
                return JsonSupport.MAPPER.valueToTree(ranges.size() == 3 ? List.of(f.log) : List.of());
            }
            return switch (method) {
                case "eth_chainId" -> JsonSupport.MAPPER.valueToTree(f.chain);
                case "eth_blockNumber" -> JsonSupport.MAPPER.valueToTree("0x2710");
                case "eth_getTransactionByHash" -> f.tx;
                case "eth_getTransactionReceipt" -> f.receipt;
                case "eth_getBlockByNumber" -> f.block;
                default -> throw new AssertionError("unexpected RPC method");
            };
        }, 1000);
        assertThat(resolver.resolve(CONTEXT)).isEqualTo(HASH);
        assertThat(ranges).containsExactly(List.of(BigInteger.valueOf(9901), BigInteger.valueOf(10000)),
                List.of(BigInteger.valueOf(9801), BigInteger.valueOf(9900)), List.of(BigInteger.valueOf(9701), BigInteger.valueOf(9800)));
    }
    @Test
    void gatewayEnrichmentAndReadOnlyRecoveryNeverRepeatCancelPost() throws Exception {
        AtomicInteger posts = new AtomicInteger(), lookups = new AtomicInteger();
        OkxFacilitatorConfig config = new OkxFacilitatorConfig("offline-placeholder", "offline-placeholder", "offline-placeholder");
        config.httpExecutor = (method, uri, body, headers, timeout) -> {
            posts.incrementAndGet();
            return new HttpExecutor.HttpResult(200, "{\"code\":0,\"data\":{\"offerId\":\"offline\",\"status\":\"success\",\"success\":true,\"reference\":\"\"}}");
        };
        config.cancellationReferenceResolver = context -> { lookups.incrementAndGet(); assertThat(context.nonce()).isEqualTo("1"); return HASH; };
        OkxFacilitatorGateway gateway = new OkxFacilitatorGateway(config);
        var receipt = gateway.subscriptionCancel("offline", new SubscriptionCancelAuthorization(0, 0, SUB, "1", 123, "offline-test-only"), true);
        assertThat(receipt.onchain().txHash()).isEqualTo(HASH);
        assertThat(gateway.subscriptionCancellationReference("offline", SUB)).isEqualTo(HASH);
        assertThat(gateway.subscriptionCancellationReference("offline", "0x" + "9".repeat(64))).isNull();
        assertThat(posts.get()).isEqualTo(1); assertThat(lookups.get()).isEqualTo(2);
        config.cancellationReferenceResolver = context -> { throw new java.io.IOException("offline timeout"); };
        var accepted = new OkxFacilitatorGateway(config).subscriptionCancel("offline",
                new SubscriptionCancelAuthorization(0, 0, SUB, "1", 123, "offline-test-only"), true);
        assertThat(accepted.status()).isEqualTo(com.okx.app.protocol.PaymentReceipt.Status.success);
        assertThat(accepted.onchain()).isNull(); assertThat(posts.get()).isEqualTo(2);
    }

    private static String word(long value) { return String.format("%064x", value); }
    private static final class Fixture {
        String chain = "0xc4";
        ObjectNode log = JsonSupport.MAPPER.valueToTree(Map.of("address", CONTRACT,
                "topics", List.of(Hash.sha3String("Canceled(bytes32,uint8,address)"), SUB),
                "data", "0x" + word(0) + "0".repeat(24) + RELAYER.substring(2),
                "transactionHash", HASH, "blockHash", BLOCK, "blockNumber", "0x270f", "removed", false));
        ObjectNode tx = JsonSupport.MAPPER.valueToTree(Map.of("hash", HASH, "to", CONTRACT, "from", RELAYER,
                "input", "0xde7f9b36" + word(32) + word(0) + SUB.substring(2) + word(0) + word(1) + word(123)
                        + word(192) + word(65) + "00".repeat(96)));
        ObjectNode receipt = JsonSupport.MAPPER.valueToTree(Map.of("transactionHash", HASH, "to", CONTRACT, "status", "0x1",
                "blockHash", BLOCK, "blockNumber", "0x270f", "logs", List.of(log)));
        ObjectNode block = JsonSupport.MAPPER.valueToTree(Map.of("hash", BLOCK));
        EvmSubscriptionCancellationResolver resolver() {
            return new EvmSubscriptionCancellationResolver(196, CONTRACT, (method, params) -> switch (method) {
                case "eth_chainId" -> JsonSupport.MAPPER.valueToTree(chain);
                case "eth_blockNumber" -> JsonSupport.MAPPER.valueToTree("0x2710");
                case "eth_getLogs" -> JsonSupport.MAPPER.valueToTree(List.of(log));
                case "eth_getTransactionByHash" -> tx;
                case "eth_getTransactionReceipt" -> receipt;
                case "eth_getBlockByNumber" -> block;
                default -> throw new AssertionError("unexpected RPC method");
            }, 1000);
        }
    }
}

package com.okx.app.facilitator;

import com.fasterxml.jackson.databind.JsonNode;
import org.web3j.crypto.Hash;
import org.web3j.utils.Numeric;
import com.okx.app.crypto.SubscriptionCrypto;
import com.okx.app.protocol.credential.SubscriptionCredential;

import java.math.BigInteger;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/** Pins schedule/cancel-pending to their own deployed event, calldata, receipt and canonical block. Read-only. */
public final class EvmSubscriptionChangeResolver implements SubscriptionChangeReferenceResolver {
    private final long chain;
    private final String contract;
    private final EvmSubscriptionCancellationResolver.Rpc rpc;
    private final long lookback;

    public EvmSubscriptionChangeResolver(long chain, String contract, String url) {
        this(chain, contract, EvmSubscriptionCancellationResolver.http(url), 1_024);
    }
    public EvmSubscriptionChangeResolver(long chain, String contract, EvmSubscriptionCancellationResolver.Rpc rpc, long lookback) {
        if (chain <= 0 || contract == null || !contract.matches("(?i)0x[0-9a-f]{40}") || lookback < 1 || lookback > 10_000) throw new IllegalArgumentException("invalid change resolver configuration");
        this.chain = chain; this.contract = contract; this.rpc = java.util.Objects.requireNonNull(rpc); this.lookback = lookback;
    }

    @Override public String resolve(Context c) throws Exception {
        boolean schedule = "schedule".equals(c.action());
        if (!schedule && !"cancel-pending".equals(c.action()) || !hash(c.subId()) || !hash(c.newSubId())
                || c.chainId() != null && c.chainId() != chain || c.subscriptionContract() != null && !same(c.subscriptionContract(), contract)
                || !schedule && (c.nonce() == null || c.deadline() == null)) return null;
        String topic = Hash.sha3String(schedule ? "DowngradeScheduled(bytes32,bytes32,uint8)" : "PendingChangeCanceled(bytes32,address)");
        String selector = Hash.sha3String(schedule
                ? "scheduleDowngrade((address,address,address,address,uint160,uint64,uint32,uint64,uint32,uint160,uint64,bytes32,bytes32,uint8,bytes32,uint8,uint8),((address,uint160,uint48,uint48),address,uint256),bytes,bytes)"
                : "cancelPendingChange((bytes32,bytes32,bytes32,uint64,bytes))").substring(0, 10);
        if (!number(rpc.call("eth_chainId", List.of()).asText()).equals(BigInteger.valueOf(chain))) return null;
        BigInteger tip = number(rpc.call("eth_blockNumber", List.of()).asText());
        BigInteger floor = tip.subtract(BigInteger.valueOf(lookback - 1)).max(BigInteger.ZERO);
        for (BigInteger end = tip; end.compareTo(floor) >= 0;) {
            BigInteger start = end.subtract(BigInteger.valueOf(99)).max(floor);
            var topics = schedule ? List.of(topic, c.subId(), c.newSubId()) : List.of(topic, c.subId());
            JsonNode logs = rpc.call("eth_getLogs", List.of(Map.of("address", contract, "topics", topics, "fromBlock", hex(start), "toBlock", hex(end))));
            if (!logs.isArray() || logs.size() > 100) return null;
            var found = new HashSet<String>();
            for (JsonNode log : logs) {
                String hash = log.path("transactionHash").asText();
                if (!event(log, c, topic, schedule) || !hash(hash)) continue;
                BigInteger height = number(log.path("blockNumber").asText());
                if (height.compareTo(start) < 0 || height.compareTo(end) > 0) continue;
                JsonNode tx = rpc.call("eth_getTransactionByHash", List.of(hash));
                String input = tx.path("input").asText();
                if (!same(tx.path("hash").asText(), hash) || !same(tx.path("to").asText(), contract)
                        || !input.matches("(?i)0x[0-9a-f]+") || !input.toLowerCase(java.util.Locale.ROOT).startsWith(selector)) continue;
                if (schedule) {
                    if (input.length() < 10 + 25 * 64 || !same(word(input, 14), c.subId())
                            || number(word(input, 15)).intValueExact() != 2
                            || c.planTier() != null && number(word(input, 13)).intValueExact() != c.planTier()) continue;
                    var terms = new SubscriptionCredential.SubscriptionTerms(address(input, 0), address(input, 1), address(input, 2),
                            address(input, 3), number(word(input, 4)).toString(), number(word(input, 5)).longValueExact(),
                            number(word(input, 6)).intValueExact(), number(word(input, 7)).longValueExact(),
                            number(word(input, 8)).intValueExact(), number(word(input, 9)).toString(),
                            number(word(input, 10)).longValueExact(), word(input, 11), word(input, 12),
                            number(word(input, 13)).intValueExact(), word(input, 14), number(word(input, 15)).intValueExact(),
                            number(word(input, 16)).intValueExact(), null);
                    if (!same(Numeric.toHexString(SubscriptionCrypto.termsDigest(terms, chain, contract)), c.newSubId())) continue;
                } else if (input.length() < 10 + 7 * 64 || !number(word(input, 0)).equals(BigInteger.valueOf(32))
                        || !same(word(input, 1), c.subId()) || !same(word(input, 2), c.newSubId())
                        || !number(word(input, 3)).equals(number(c.nonce()))
                        || !number(word(input, 4)).equals(BigInteger.valueOf(c.deadline()))) continue;
                JsonNode receipt = rpc.call("eth_getTransactionReceipt", List.of(hash));
                if (!"0x1".equals(receipt.path("status").asText()) || !same(receipt.path("to").asText(), contract)
                        || !same(receipt.path("transactionHash").asText(), hash) || !hash(receipt.path("blockHash").asText())
                        || !same(receipt.path("blockHash").asText(), log.path("blockHash").asText())
                        || !number(receipt.path("blockNumber").asText()).equals(height)) continue;
                int matches = 0;
                for (JsonNode item : receipt.path("logs")) if (event(item, c, topic, schedule)) {
                    if (schedule || same("0x" + item.path("topics").path(2).asText().substring(26), tx.path("from").asText())) matches++;
                }
                if (matches != 1) continue;
                JsonNode block = rpc.call("eth_getBlockByNumber", List.of(receipt.path("blockNumber").asText(), false));
                if (same(block.path("hash").asText(), receipt.path("blockHash").asText())) found.add(hash);
            }
            if (found.size() > 1) return null;
            if (found.size() == 1) return found.iterator().next();
            if (start.equals(floor)) break;
            end = start.subtract(BigInteger.ONE);
        }
        return null;
    }

    private boolean event(JsonNode log, Context c, String topic, boolean schedule) {
        if (log.path("removed").asBoolean() || !same(log.path("address").asText(), contract)
                || log.path("topics").size() != 3 || !same(log.path("topics").path(0).asText(), topic)
                || !same(log.path("topics").path(1).asText(), c.subId())) return false;
        if (!schedule) return log.path("topics").path(2).asText().matches("(?i)0x0{24}[0-9a-f]{40}") && "0x".equals(log.path("data").asText());
        return same(log.path("topics").path(2).asText(), c.newSubId()) && hash(log.path("data").asText())
                && (c.planTier() == null || number(log.path("data").asText()).equals(BigInteger.valueOf(c.planTier())));
    }
    private static String word(String input, int i) { return "0x" + input.substring(10 + i * 64, 10 + (i + 1) * 64); }
    private static String address(String input, int i) { return "0x" + word(input, i).substring(26); }
    private static boolean hash(String value) { return value != null && value.matches("(?i)0x[0-9a-f]{64}"); }
    private static boolean same(String a, String b) { return a != null && b != null && a.equalsIgnoreCase(b); }
    private static BigInteger number(String value) { return value.startsWith("0x") ? new BigInteger(value.substring(2), 16) : new BigInteger(value); }
    private static String hex(BigInteger value) { return "0x" + value.toString(16); }
}

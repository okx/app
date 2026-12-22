package com.okx.app.facilitator;

import com.fasterxml.jackson.databind.JsonNode;
import com.okx.app.protocol.JsonSupport;
import org.web3j.crypto.Hash;

import java.io.IOException;
import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Deployed-ABI cancellation evidence; never signs, sends a transaction, or queries CREATE status. */
public final class EvmSubscriptionCancellationResolver implements SubscriptionCancellationReferenceResolver {
    private static final String TOPIC = Hash.sha3String("Canceled(bytes32,uint8,address)");
    private static final String SELECTOR = "0xde7f9b36";
    private final long chainId;
    private final String contract;
    private final Rpc rpc;
    private final long lookback;

    @FunctionalInterface
    public interface Rpc { JsonNode call(String method, List<Object> params) throws Exception; }

    public EvmSubscriptionCancellationResolver(long chainId, String contract, String rpcUrl) {
        this(chainId, contract, http(rpcUrl), 8_192);
    }
    public EvmSubscriptionCancellationResolver(long chainId, String contract, Rpc rpc, long lookback) {
        if (contract == null || !contract.matches("(?i)0x[0-9a-f]{40}") || lookback < 1 || lookback > 100_000) {
            throw new IllegalArgumentException("invalid cancellation resolver configuration");
        }
        this.chainId = chainId; this.contract = contract.toLowerCase(java.util.Locale.ROOT);
        this.rpc = java.util.Objects.requireNonNull(rpc); this.lookback = lookback;
    }

    @Override
    public String resolve(Context context) throws Exception {
        if (context.action() != 0 || context.subId() == null || !context.subId().matches("(?i)0x[0-9a-f]{64}")) return null;
        if (!number(rpc.call("eth_chainId", List.of()).asText()).equals(BigInteger.valueOf(chainId))) return null;
        BigInteger tip = number(rpc.call("eth_blockNumber", List.of()).asText());
        BigInteger floor = tip.subtract(BigInteger.valueOf(lookback - 1)).max(BigInteger.ZERO);
        for (BigInteger end = tip; end.compareTo(floor) >= 0;) {
            // X Layer public RPC limits eth_getLogs to 100 blocks per request.
            BigInteger start = end.subtract(BigInteger.valueOf(99)).max(floor);
            JsonNode logs = rpc.call("eth_getLogs", List.of(Map.of("address", contract,
                    "topics", List.of(TOPIC, context.subId()), "fromBlock", hex(start), "toBlock", hex(end))));
            if (!logs.isArray() || logs.size() > 100) return null;
            Set<String> found = new HashSet<>();
            for (JsonNode log : logs) {
                String hash = log.path("transactionHash").asText();
                if (log.path("removed").asBoolean() || !event(log, context.subId()) || !hash.matches("(?i)0x[0-9a-f]{64}")) continue;
                BigInteger logBlock = number(log.path("blockNumber").asText());
                if (logBlock.compareTo(start) < 0 || logBlock.compareTo(end) > 0) continue;
                JsonNode tx = rpc.call("eth_getTransactionByHash", List.of(hash));
                String input = tx.path("input").asText();
                if (!same(tx.path("hash").asText(), hash) || !same(tx.path("to").asText(), contract) || !calldata(input, context)) continue;
                JsonNode receipt = rpc.call("eth_getTransactionReceipt", List.of(hash));
                if (receipt.isNull() || !"0x1".equals(receipt.path("status").asText())
                        || !same(receipt.path("transactionHash").asText(), hash) || !same(receipt.path("to").asText(), contract)
                        || !same(receipt.path("blockHash").asText(), log.path("blockHash").asText())
                        || !receipt.path("blockHash").asText().matches("(?i)0x[0-9a-f]{64}")
                        || !number(receipt.path("blockNumber").asText()).equals(logBlock)) continue;
                int matches = 0;
                boolean validEvent = false;
                for (JsonNode item : receipt.path("logs")) {
                    if (!event(item, context.subId())) continue;
                    matches++;
                    String data = item.path("data").asText();
                    validEvent = data.matches("(?i)0x[0-9a-f]{128}")
                            && number("0x" + data.substring(2, 66)).equals(number("0x" + word(input, 3)))
                            && same("0x" + data.substring(data.length() - 40), tx.path("from").asText());
                }
                if (matches != 1 || !validEvent) continue;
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

    private boolean event(JsonNode log, String subId) {
        return same(log.path("address").asText(), contract) && log.path("topics").size() == 2
                && same(log.path("topics").path(0).asText(), TOPIC) && same(log.path("topics").path(1).asText(), subId);
    }
    private static boolean calldata(String input, Context context) {
        if (!input.matches("(?i)0x[0-9a-f]+") || input.length() < 522 || !input.toLowerCase(java.util.Locale.ROOT).startsWith(SELECTOR)
                || !number("0x" + word(input, 0)).equals(BigInteger.valueOf(32))
                || number("0x" + word(input, 1)).signum() != 0 || !same("0x" + word(input, 2), context.subId())) return false;
        int initiator = number("0x" + word(input, 3)).intValueExact();
        return (initiator == 0 || initiator == 1)
                && (context.initiator() == null || context.initiator() == initiator)
                && (context.nonce() == null || number("0x" + word(input, 4)).equals(number(context.nonce())))
                && (context.deadline() == null || number("0x" + word(input, 5)).equals(BigInteger.valueOf(context.deadline())));
    }
    private static String word(String input, int index) { return input.substring(10 + index * 64, 10 + (index + 1) * 64); }
    private static BigInteger number(String value) { return value.startsWith("0x") ? new BigInteger(value.substring(2), 16) : new BigInteger(value); }
    private static String hex(BigInteger value) { return "0x" + value.toString(16); }
    private static boolean same(String a, String b) { return a != null && b != null && a.equalsIgnoreCase(b); }

    static Rpc http(String url) {
        URI uri = URI.create(url);
        if (!"https".equals(uri.getScheme()) && !"http".equals(uri.getScheme())) throw new IllegalArgumentException("RPC URL must be HTTP(S)");
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();
        long[] nextRequestAt = {System.nanoTime()};
        return (method, params) -> {
            if (!List.of("eth_chainId", "eth_blockNumber", "eth_getLogs", "eth_getTransactionByHash",
                    "eth_getTransactionReceipt", "eth_getBlockByNumber").contains(method)) throw new IllegalArgumentException("read-only RPC required");
            // Pace public-RPC reads, including concurrent callers; never retry a mutation.
            long waitNanos;
            synchronized (nextRequestAt) {
                long now = System.nanoTime();
                long scheduledAt = Math.max(now, nextRequestAt[0]);
                nextRequestAt[0] = scheduledAt + Duration.ofMillis(500).toNanos();
                waitNanos = scheduledAt - now;
            }
            if (waitNanos > 0) Thread.sleep(waitNanos / 1_000_000, (int) (waitNanos % 1_000_000));
            String body = JsonSupport.MAPPER.writeValueAsString(Map.of("jsonrpc", "2.0", "id", 1, "method", method, "params", params));
            HttpRequest request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(4)).header("content-type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            JsonNode result = JsonSupport.MAPPER.readTree(response.body());
            if (response.statusCode() != 200 || result.hasNonNull("error") || !result.has("result")) throw new IOException("cancellation evidence unavailable");
            return result.path("result");
        };
    }
}

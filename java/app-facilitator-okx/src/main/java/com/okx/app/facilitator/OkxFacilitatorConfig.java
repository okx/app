package com.okx.app.facilitator;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Objects;

/** Configuration shared by all four APP/1 intent calls to the OKX Facilitator. */
public final class OkxFacilitatorConfig {
    final String apiKey;
    final String secretKey;
    final String passphrase;
    /** Same production default as the TypeScript SDK; override explicitly for Pre/test. */
    public String baseUrl = "https://web3.okx.com";
    public Duration connectTimeout = Duration.ofSeconds(10);
    public Duration requestTimeout = Duration.ofSeconds(30);
    public HttpClient httpClient;
    public HttpExecutor httpExecutor;
    /** Optional read-only cancellation evidence; absent means no additional RPC. */
    public SubscriptionCancellationReferenceResolver cancellationReferenceResolver;
    /** Optional action-bound evidence. Without it, a schedule/cancel-pending remains pending without an unrelated hash. */
    public SubscriptionChangeReferenceResolver subscriptionChangeReferenceResolver;

    public OkxFacilitatorConfig(String apiKey, String secretKey, String passphrase) {
        this.apiKey = Objects.requireNonNull(apiKey, "apiKey");
        this.secretKey = Objects.requireNonNull(secretKey, "secretKey");
        this.passphrase = Objects.requireNonNull(passphrase, "passphrase");
    }
}

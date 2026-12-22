package com.okx.app.transport.jakarta;

import com.okx.app.core.InMemoryPaymentAttemptStore;
import com.okx.app.core.IntentHandler;
import com.okx.app.core.IntentHandlerRegistry;
import com.okx.app.core.OfferHasher;
import com.okx.app.core.OfferTemplate;
import com.okx.app.core.PaymentContext;
import com.okx.app.core.PaymentException;
import com.okx.app.core.PaymentOperation;
import com.okx.app.core.PaymentService;
import com.okx.app.protocol.PaymentMandate;
import com.okx.app.protocol.PaymentChallenge;
import com.okx.app.protocol.PaymentOffer;
import com.okx.app.protocol.PaymentReceipt;
import com.okx.app.protocol.credential.Eip3009Credential;
import com.okx.app.protocol.intent.ExactIntent;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

class AppPaymentFilterTest {
    private static final String PAYER = "0x1111111111111111111111111111111111111111";
    private static final String PAYEE = "0x2222222222222222222222222222222222222222";
    private static final String ASSET = "0x3333333333333333333333333333333333333333";
    private static final String HASH = "0x" + "44".repeat(32);
    private final AppHeaderCodec codec = new AppHeaderCodec();

    @Test
    void currentBindingIssuesWwwAuthenticateChallengeAndAcceptsAuthorizationPayment() throws Exception {
        OfferTemplate template = template(Duration.ofMinutes(5));
        OfferHasher hasher = ignored -> HASH;
        PaymentService service = new PaymentService(
                new IntentHandlerRegistry(List.of(new FixedReceiptHandler(PaymentReceipt.Status.success))),
                hasher);
        AppPaymentFilter filter = filter(template, service, hasher);

        MockHttpServletRequest initial = new MockHttpServletRequest("GET", "/paid");
        initial.setServerName("localhost");
        initial.setServerPort(80);
        MockHttpServletResponse challengeResponse = new MockHttpServletResponse();
        filter.doFilter(initial, challengeResponse, (ignoredRequest, ignoredResponse) -> {});

        assertThat(challengeResponse.getStatus()).isEqualTo(402);
        String authenticate = challengeResponse.getHeader(AppHeaders.CHALLENGE);
        assertThat(authenticate).startsWith("Payment ");
        PaymentChallenge challenge = codec.decodeChallenge(authenticate);
        assertThat(challenge.protocol()).isEqualTo("app/1");
        assertThat(challenge.intent()).isEqualTo("charge");

        Map<String, Object> payload = Map.of(
                "type", "authorization",
                "from", PAYER,
                "to", PAYEE,
                "value", "1",
                "validAfter", "0",
                "validBefore", Long.toString(challenge.expires().getEpochSecond()),
                "nonce", "0x" + "55".repeat(32),
                "signature", "0x" + "66".repeat(64) + "1b");
        String authorization = "Payment " + codec.encode(Map.of(
                "challenge", challenge,
                "source", "did:pkh:eip155:196:" + PAYER,
                "payload", payload));
        MockHttpServletRequest paid = new MockHttpServletRequest("GET", "/paid");
        paid.setServerName("localhost");
        paid.setServerPort(80);
        paid.addHeader(AppHeaders.AUTHORIZATION, authorization);
        MockHttpServletResponse paidResponse = new MockHttpServletResponse();
        AtomicBoolean chainCalled = new AtomicBoolean();
        filter.doFilter(paid, paidResponse, (ignoredRequest, ignoredResponse) -> chainCalled.set(true));

        assertThat(paidResponse.getStatus())
                .withFailMessage(paidResponse.getContentAsString()).isEqualTo(200);
        assertThat(chainCalled).isTrue();
        assertThat(paidResponse.getHeader(AppHeaders.PAYMENT_RECEIPT)).isNotBlank();
        assertThat(codec.decode(paidResponse.getHeader(AppHeaders.PAYMENT_RECEIPT),
                com.fasterxml.jackson.databind.JsonNode.class).path("status").asText())
                .isEqualTo("success");
    }

    @Test
    void pendingReceiptKeepsResourceClosed() throws Exception {
        Exchange exchange = execute(PaymentReceipt.Status.pending);

        assertThat(exchange.response().getStatus()).isEqualTo(402);
        assertThat(exchange.chainCalled()).isFalse();
        assertThat(codec.decode(exchange.response().getHeader(AppHeaders.RECEIPT),
                PaymentReceipt.class).status()).isEqualTo(PaymentReceipt.Status.pending);
    }

    @Test
    void canonicalCachedReceiptNeverUnlocksForChangedPayerSignatureOrSource() throws Exception {
        for (PaymentReceipt.Status initialStatus : List.of(PaymentReceipt.Status.success, PaymentReceipt.Status.pending)) {
            var posts = new java.util.concurrent.atomic.AtomicInteger();
            var reads = new java.util.concurrent.atomic.AtomicInteger();
            IntentHandler handler = new IntentHandler() {
                public String intentKind() { return ExactIntent.KIND; }
                public Set<String> credentialKinds() { return Set.of(Eip3009Credential.KIND); }
                public Set<PaymentOperation> operations() { return Set.of(PaymentOperation.PAY); }
                public PaymentReceipt handle(PaymentContext c, PaymentMandate m) {
                    posts.incrementAndGet();
                    return new PaymentReceipt(null, c.offer().offerId(), initialStatus, "1", null, null, null, null, Instant.now());
                }
                public PaymentReceipt resume(PaymentContext c, PaymentMandate m) {
                    reads.incrementAndGet();
                    return new PaymentReceipt(null, c.offer().offerId(), PaymentReceipt.Status.success, "1", null, null, null, null, Instant.now());
                }
            };
            var template = template(Duration.ofMinutes(5)); OfferHasher hasher = ignored -> HASH;
            var filter = filter(template, new PaymentService(new IntentHandlerRegistry(List.of(handler)), hasher), hasher);
            var quote = new MockHttpServletResponse();
            filter.doFilter(new MockHttpServletRequest("GET", "/paid"), quote, (r, s) -> {});
            var challenge = codec.decodeChallenge(quote.getHeader(AppHeaders.CHALLENGE));
            Map<String, Object> payload = Map.of("type", "authorization", "from", PAYER, "to", PAYEE, "value", "1",
                    "validAfter", "0", "validBefore", Long.toString(challenge.expires().getEpochSecond()),
                    "nonce", "0x" + "55".repeat(32), "signature", "0x" + "66".repeat(64) + "1b");
            String source = "did:pkh:eip155:196:" + PAYER;
            String authorization = "Payment " + codec.encode(Map.of("challenge", challenge, "source", source, "payload", payload));
            executeAuthorization(filter, authorization);
            for (Map<String, Object> change : List.of(Map.<String, Object>of("from", ASSET),
                    Map.<String, Object>of("signature", "0x" + "77".repeat(64) + "1b"), Map.<String, Object>of())) {
                var modified = new HashMap<>(payload); modified.putAll(change);
                String changedSource = change.isEmpty() ? "did:pkh:eip155:196:" + ASSET : source;
                var denied = executeAuthorization(filter, "Payment " + codec.encode(Map.of("challenge", challenge,
                        "source", changedSource, "payload", modified)));
                assertThat(denied.response().getStatus()).isNotEqualTo(200);
                assertThat(denied.chainCalled()).isFalse();
                assertThat(denied.response().getHeader(AppHeaders.PAYMENT_RECEIPT)).isNull();
            }
            assertThat(posts.get()).isEqualTo(1); assertThat(reads.get()).isZero();
            assertThat(executeAuthorization(filter, authorization).chainCalled()).isTrue();
            assertThat(posts.get()).isEqualTo(1);
        }
    }

    private Exchange executeAuthorization(AppPaymentFilter filter, String authorization) throws Exception {
        var request = new MockHttpServletRequest("GET", "/paid");
        request.addHeader(AppHeaders.AUTHORIZATION, authorization);
        var response = new MockHttpServletResponse(); var called = new AtomicBoolean();
        filter.doFilter(request, response, (r, s) -> called.set(true));
        return new Exchange(response, called.get());
    }

    @Test
    void equivalentPathsAreChallengedBeforeBusinessWhilePublicRoutesStillPassThrough() throws Exception {
        OfferHasher hasher = ignored -> HASH;
        var service = new PaymentService(new IntentHandlerRegistry(List.of(
                new FixedReceiptHandler(PaymentReceipt.Status.success))), hasher);
        var filter = filter(template(Duration.ofMinutes(5)), service, hasher);
        for (String path : List.of("/paid", "/paid/", "//paid//", "/ctx//paid/")) {
            var request = new MockHttpServletRequest("GET", path);
            if (path.startsWith("/ctx/")) request.setContextPath("/ctx");
            var response = new MockHttpServletResponse();
            var called = new AtomicBoolean();
            filter.doFilter(request, response, (r, s) -> called.set(true));
            assertThat(response.getStatus()).as(path).isEqualTo(402);
            assertThat(response.getHeader(AppHeaders.CHALLENGE)).as(path).startsWith("Payment ");
            assertThat(called).as(path).isFalse();
        }
        var publicResponse = new MockHttpServletResponse();
        var called = new AtomicBoolean();
        filter.doFilter(new MockHttpServletRequest("GET", "/public"), publicResponse, (r, s) -> called.set(true));
        assertThat(called).isTrue();
        assertThat(publicResponse.getHeader(AppHeaders.CHALLENGE)).isNull();
    }

    @Test
    void successReceiptUnlocksResource() throws Exception {
        Exchange exchange = execute(PaymentReceipt.Status.success);

        assertThat(exchange.response().getStatus()).isEqualTo(200);
        assertThat(exchange.chainCalled()).isTrue();
    }

    @Test
    void enabledPollingUsesReadonlyResumeAndUnlocksAfterTerminalSuccess() throws Exception {
        OfferTemplate template = template(Duration.ofMinutes(5));
        PaymentOffer offer = template.create("GET", "http://localhost/paid", "paid route");
        PaymentMandate mandate = mandate(offer);
        PendingThenSuccessHandler handler = new PendingThenSuccessHandler();
        OfferHasher hasher = ignored -> HASH;
        PaymentService service = new PaymentService(
                new IntentHandlerRegistry(List.of(handler)), hasher);

        Exchange exchange = execute(filter(template, service, hasher,
                PendingPaymentPolicy.polling(Duration.ZERO, 1)), offer, mandate);

        assertThat(exchange.response().getStatus()).isEqualTo(200);
        assertThat(exchange.chainCalled()).isTrue();
        assertThat(handler.handleCalls).isEqualTo(1);
        assertThat(handler.resumeCalls).isEqualTo(1);
    }

    @Test
    void pollingIoFailureRetainsPendingReceiptAndTransactionReference() throws Exception {
        OfferTemplate template = template(Duration.ofMinutes(5));
        PaymentOffer offer = template.create("GET", "http://localhost/paid", "paid route");
        PaymentMandate mandate = mandate(offer);
        PendingThenIoFailureHandler handler = new PendingThenIoFailureHandler();
        OfferHasher hasher = ignored -> HASH;
        PaymentService service = new PaymentService(
                new IntentHandlerRegistry(List.of(handler)), hasher);

        Exchange exchange = execute(filter(template, service, hasher,
                PendingPaymentPolicy.polling(Duration.ZERO, 1)), offer, mandate);

        assertThat(exchange.response().getStatus()).isEqualTo(402);
        assertThat(exchange.chainCalled()).isFalse();
        assertThat(codec.decode(exchange.response().getHeader(AppHeaders.PAYMENT_RECEIPT),
                com.fasterxml.jackson.databind.JsonNode.class).path("reference").asText())
                .isEqualTo("0x" + "99".repeat(32));
        assertThat(handler.handleCalls).isEqualTo(1);
        assertThat(handler.resumeCalls).isEqualTo(1);
    }

    @Test
    void publicErrorsKeepClassificationAndDiscardExceptionText() throws Exception {
        var template = template(Duration.ofMinutes(5));
        var offer = template.create("GET", "http://localhost/paid", "paid route");
        record Case(RuntimeException error, int status, String reason, boolean retriable) {}
        for (Case test : List.of(
                new Case(new PaymentException("insufficient_balance", "private upstream details"),
                        402, "insufficient_balance", true),
                new Case(new PaymentException("private code", "private upstream details"),
                        402, "internal_error", true),
                new Case(new IllegalArgumentException("private request details"), 400, "invalid_params", false))) {
            var handler = new FixedReceiptHandler(PaymentReceipt.Status.failed) {
                @Override public PaymentReceipt handle(PaymentContext context, PaymentMandate mandate) {
                    throw test.error();
                }
            };
            var exchange = execute(handler, template, offer, mandate(offer));
            assertThat(exchange.chainCalled()).isFalse();
            assertThat(exchange.response().getStatus()).isEqualTo(test.status());
            String body = exchange.response().getContentAsString();
            assertThat(body).doesNotContain("private");
            var json = com.okx.app.protocol.JsonSupport.MAPPER.readTree(body);
            assertThat(json.path("reason").asText()).isEqualTo(test.reason());
            assertThat(json.path("message").asText()).isEqualTo(test.reason());
            assertThat(json.required("retriable").booleanValue()).isEqualTo(test.retriable());
        }
    }

    @Test
    void failedReceiptIsSanitizedInBodyAndBothHeaderFormats() throws Exception {
        var template = template(Duration.ofMinutes(5));
        var offer = template.create("GET", "http://localhost/paid", "paid route");
        var handler = new FixedReceiptHandler(PaymentReceipt.Status.failed) {
            @Override public PaymentReceipt handle(PaymentContext context, PaymentMandate mandate) {
                return new PaymentReceipt(null, context.offer().offerId(), PaymentReceipt.Status.failed,
                        "1", null, null, new PaymentReceipt.Failure("signature_invalid", "private upstream details"),
                        null, Instant.now());
            }
        };
        var exchange = execute(handler, template, offer, mandate(offer));
        assertThat(exchange.chainCalled()).isFalse();
        var response = exchange.response();
        assertThat(response.getStatus()).isEqualTo(402);
        assertThat(response.getContentAsString()).contains("signature_invalid").doesNotContain("private");
        var legacy = codec.decode(response.getHeader(AppHeaders.RECEIPT), PaymentReceipt.class);
        assertThat(legacy.failure().message()).isEqualTo("signature_invalid");
        var canonical = codec.decode(response.getHeader(AppHeaders.PAYMENT_RECEIPT), Map.class);
        assertThat(canonical.get("errorReason")).isEqualTo("signature_invalid");
        assertThat(canonical.get("errorMessage")).isEqualTo("signature_invalid");
    }

    @Test
    void facilitatorIoFailureReturnsStructured502AndKeepsResourceClosed() throws Exception {
        OfferTemplate template = template(Duration.ofMinutes(5));
        PaymentOffer offer = template.create("GET", "http://localhost/paid", "paid route");
        PaymentMandate mandate = mandate(offer);
        OfferHasher hasher = ignored -> HASH;
        PaymentService service = new PaymentService(
                new IntentHandlerRegistry(List.of(new IoFailingHandler())), hasher);

        Exchange exchange = execute(filter(template, service, hasher), offer, mandate);

        assertThat(exchange.response().getStatus()).isEqualTo(502);
        assertThat(exchange.chainCalled()).isFalse();
        assertThat(exchange.response().getHeader(AppHeaders.RECEIPT)).isNull();
        assertThat(exchange.response().getContentAsString())
                .contains("APP_FACILITATOR_UNAVAILABLE")
                .contains("temporarily unavailable")
                .doesNotContain("transport diagnostic");
    }

    @Test
    void terminalReplayUnlocksResourceAfterOriginalOfferExpires() throws Exception {
        OfferTemplate template = template(Duration.ofSeconds(5));
        PaymentOffer offer = template.create("GET", "http://localhost/paid", "paid route");
        PaymentMandate mandate = mandate(offer);
        MutableClock clock = new MutableClock(offer.validBefore().minusSeconds(1));
        PendingThenSuccessHandler handler = new PendingThenSuccessHandler();
        OfferHasher hasher = ignored -> HASH;
        PaymentService service = new PaymentService(
                new IntentHandlerRegistry(List.of(handler)), hasher,
                new InMemoryPaymentAttemptStore(), clock);
        AppPaymentFilter filter = filter(template, service, hasher);

        Exchange pending = execute(filter, offer, mandate);
        clock.set(offer.validBefore().plusSeconds(1));
        Exchange terminal = execute(filter, offer, mandate);

        assertThat(pending.response().getStatus()).isEqualTo(402);
        assertThat(pending.chainCalled()).isFalse();
        assertThat(terminal.response().getStatus()).isEqualTo(200);
        assertThat(terminal.chainCalled()).isTrue();
        assertThat(handler.handleCalls).isEqualTo(1);
        assertThat(handler.resumeCalls).isEqualTo(1);
    }

    private Exchange execute(PaymentReceipt.Status status) throws Exception {
        OfferTemplate template = template(Duration.ofMinutes(5));
        PaymentOffer offer = template.create("GET", "http://localhost/paid", "paid route");
        PaymentMandate mandate = mandate(offer);
        return execute(new FixedReceiptHandler(status), template, offer, mandate);
    }

    private Exchange execute(IntentHandler handler, OfferTemplate template, PaymentOffer offer,
                             PaymentMandate mandate) throws Exception {
        OfferHasher hasher = ignored -> HASH;
        PaymentService service = new PaymentService(new IntentHandlerRegistry(List.of(handler)), hasher);
        return execute(filter(template, service, hasher), offer, mandate);
    }

    private static OfferTemplate template(Duration validity) {
        return new OfferTemplate("eip155:196", ASSET, PAYEE,
                new ExactIntent("1", "filter test"), PaymentOffer.Mode.instant, null,
                new PaymentOffer.FacilitatorRef(PAYEE, null, null, List.of("eip3009")),
                new PaymentOffer.SigningHint(List.of("eip3009"),
                        new PaymentOffer.Eip712Domain("Token", "1", 196, ASSET, null),
                        null, null, null), validity);
    }

    private static PaymentMandate mandate(PaymentOffer offer) {
        Eip3009Credential credential = new Eip3009Credential(PAYER, PAYEE, "1", 0,
                offer.validBefore().getEpochSecond(), "0x" + "55".repeat(32), 27,
                "0x" + "66".repeat(32), "0x" + "77".repeat(32));
        return new PaymentMandate(null,
                new PaymentMandate.OfferRef(offer.offerId(), HASH), PAYER, credential,
                Instant.now());
    }

    private static AppPaymentFilter filter(OfferTemplate template, PaymentService service,
                                           OfferHasher hasher) {
        return filter(template, service, hasher, PendingPaymentPolicy.disabled());
    }

    @Test void invalidExistingAccessProofIsForbiddenWithoutANewPaymentQuote() throws Exception {
        var template = template(Duration.ofMinutes(5));
        OfferHasher hasher = ignored -> HASH;
        var service = new PaymentService(new IntentHandlerRegistry(List.of(new FixedReceiptHandler(PaymentReceipt.Status.success))), hasher);
        var filter = filter(template, service, hasher);
        var request = new MockHttpServletRequest("GET", "/paid"); request.addHeader(AppHeaders.APP_ACCESS, "invalid-proof");
        var response = new MockHttpServletResponse(); var chain = new AtomicBoolean();
        filter.doFilter(request, response, (r, s) -> chain.set(true));
        assertThat(response.getStatus()).isEqualTo(403); assertThat(chain).isFalse();
        assertThat(response.getHeader(AppHeaders.CHALLENGE)).isNull();
    }

    @Test void unavailableAccessAuthorityReturns503WithoutANewPaymentQuote() throws Exception {
        var template = template(Duration.ofMinutes(5)); OfferHasher hasher = ignored -> HASH;
        var service = new PaymentService(new IntentHandlerRegistry(List.of(new FixedReceiptHandler(PaymentReceipt.Status.success))), hasher);
        AccessVerifier verifier = new AccessVerifier() {
            public boolean verify(com.okx.app.protocol.access.AccessProof proof, ProtectedRoute route, jakarta.servlet.http.HttpServletRequest request) { return false; }
            public boolean verifyCanonical(String proof, ProtectedRoute route, jakarta.servlet.http.HttpServletRequest request) {
                throw new com.okx.app.core.PaymentException("APP_ACCESS_UNAVAILABLE", "subscription status is temporarily unavailable");
            }
        };
        var routes = new AppRouteRegistry(List.of(ProtectedRoute.fixed("GET", "/paid", "paid", template, PaymentOperation.PAY, null)));
        var filter = new AppPaymentFilter(routes, service, hasher, codec, verifier);
        var request = new MockHttpServletRequest("GET", "/paid"); request.addHeader(AppHeaders.APP_ACCESS, "proof");
        var response = new MockHttpServletResponse(); var chain = new AtomicBoolean();
        filter.doFilter(request, response, (r, s) -> chain.set(true));
        assertThat(response.getStatus()).isEqualTo(503); assertThat(chain).isFalse();
        assertThat(response.getHeader(AppHeaders.CHALLENGE)).isNull();
        assertThat(response.getContentAsString()).contains("internal_error");
    }

    @Test void identicalPriceOnAnotherRouteCannotReuseAPaidCredential() throws Exception {
        var template = template(Duration.ofMinutes(5)); OfferHasher hasher = ignored -> HASH;
        var service = new PaymentService(new IntentHandlerRegistry(List.of(new FixedReceiptHandler(PaymentReceipt.Status.success))), hasher);
        var routes = new AppRouteRegistry(List.of(ProtectedRoute.fixed("GET", "/paid", "paid", template, PaymentOperation.PAY, null),
                ProtectedRoute.fixed("GET", "/admin", "admin", template, PaymentOperation.PAY, null)));
        var filter = new AppPaymentFilter(routes, service, hasher, codec, null);
        var offer = template.create("GET", "http://localhost/paid", "paid"); var mandate = mandate(offer);
        assertThat(execute(filter, offer, mandate).chainCalled()).isTrue();
        var request = new MockHttpServletRequest("GET", "/admin"); request.setServerName("localhost"); request.setServerPort(80);
        request.addHeader(AppHeaders.OFFER, codec.encode(offer)); request.addHeader(AppHeaders.MANDATE, codec.encode(mandate));
        var response = new MockHttpServletResponse(); var chain = new AtomicBoolean();
        filter.doFilter(request, response, (r, s) -> chain.set(true));
        assertThat(response.getContentAsString()).contains("APP_ROUTE_MISMATCH"); assertThat(chain).isFalse();
    }

    @Test void lifecycleScopeSupportsServletContextPathWithoutOpeningAnotherBusinessScope() throws Exception {
        var channel = new com.okx.app.protocol.intent.ChannelIntent(ASSET, "1", "1", null, 3600, 300L, true, null);
        var hint = new PaymentOffer.SigningHint(List.of("channel-voucher"), null, null, null, null);
        var template = new OfferTemplate("eip155:196", ASSET, PAYEE, channel, PaymentOffer.Mode.persistent, null, null, hint, Duration.ofMinutes(5));
        IntentHandler handler = new IntentHandler() {
            public String intentKind() { return "channel"; }
            public Set<String> credentialKinds() { return Set.of("channel-voucher"); }
            public Set<PaymentOperation> operations() { return Set.of(PaymentOperation.CLOSE); }
            public PaymentReceipt handle(PaymentContext context, PaymentMandate mandate) {
                return new PaymentReceipt(null, context.offer().offerId(), PaymentReceipt.Status.success, "1", null, null, null, null, Instant.now());
            }
        };
        for (String scope : List.of("product-a", "product-b")) {
            var other = new OfferTemplate(template.network(), template.asset(), template.payee(), template.intent(), template.mode(),
                    template.access(), template.facilitator(), template.signingHint(), template.ttl());
            var routes = new AppRouteRegistry(List.of(new ProtectedRoute("POST", "/channel/open", "open", template, PaymentOperation.OPEN, null, "product-a"),
                    new ProtectedRoute("POST", "/channel/close", "close", other, PaymentOperation.CLOSE, null, scope)));
            OfferHasher hasher = ignored -> HASH;
            var service = new PaymentService(new IntentHandlerRegistry(List.of(handler)), hasher);
            var filter = new AppPaymentFilter(routes, service, hasher, codec, null);
            var offer = template.create("POST", "http://localhost/ctx/channel/open", "open");
            var credential = new com.okx.app.protocol.credential.ChannelVoucherCredential("close", HASH, "1", 0, null, null, null, null, null);
            var mandate = new PaymentMandate(null, new PaymentMandate.OfferRef(offer.offerId(), HASH), PAYER, credential, Instant.now());
            var request = new MockHttpServletRequest("POST", "/ctx/channel/close"); request.setContextPath("/ctx");
            request.setServerName("localhost"); request.setServerPort(80);
            request.addHeader(AppHeaders.OFFER, codec.encode(offer)); request.addHeader(AppHeaders.MANDATE, codec.encode(mandate));
            var response = new MockHttpServletResponse(); var chain = new AtomicBoolean();
            filter.doFilter(request, response, (r, s) -> chain.set(true));
            assertThat(chain.get()).isEqualTo(scope.equals("product-a"));
        }
    }

    private static AppPaymentFilter filter(OfferTemplate template, PaymentService service,
                                           OfferHasher hasher,
                                           PendingPaymentPolicy pendingPayments) {
        ProtectedRoute route = ProtectedRoute.fixed("GET", "/paid", "paid route", template,
                PaymentOperation.PAY, null);
        return new AppPaymentFilter(new AppRouteRegistry(List.of(route)),
                service, hasher, new AppHeaderCodec(), null,
                com.okx.app.core.AppChallengeSigner.ephemeral(), pendingPayments);
    }

    private Exchange execute(AppPaymentFilter filter, PaymentOffer offer,
                             PaymentMandate mandate) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/paid");
        request.setServerName("localhost");
        request.setServerPort(80);
        request.addHeader(AppHeaders.OFFER, codec.encode(offer));
        request.addHeader(AppHeaders.MANDATE, codec.encode(mandate));
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean chainCalled = new AtomicBoolean();
        filter.doFilter(request, response, (ignoredRequest, ignoredResponse) ->
                chainCalled.set(true));
        return new Exchange(response, chainCalled.get());
    }

    private record Exchange(MockHttpServletResponse response, boolean chainCalled) {}

    private static class FixedReceiptHandler implements IntentHandler {
        private final PaymentReceipt.Status status;

        private FixedReceiptHandler(PaymentReceipt.Status status) {
            this.status = status;
        }

        @Override public String intentKind() { return ExactIntent.KIND; }
        @Override public Set<String> credentialKinds() { return Set.of(Eip3009Credential.KIND); }
        @Override public Set<PaymentOperation> operations() { return Set.of(PaymentOperation.PAY); }

        @Override
        public PaymentReceipt handle(PaymentContext context, PaymentMandate mandate) {
            return new PaymentReceipt(null, context.offer().offerId(), status, "1", null,
                    null, null, null, Instant.now());
        }
    }

    private static final class PendingThenSuccessHandler implements IntentHandler {
        private int handleCalls;
        private int resumeCalls;

        @Override public String intentKind() { return ExactIntent.KIND; }
        @Override public Set<String> credentialKinds() { return Set.of(Eip3009Credential.KIND); }
        @Override public Set<PaymentOperation> operations() { return Set.of(PaymentOperation.PAY); }

        @Override
        public PaymentReceipt handle(PaymentContext context, PaymentMandate mandate) {
            handleCalls++;
            return receipt(context, PaymentReceipt.Status.pending);
        }

        @Override
        public PaymentReceipt resume(PaymentContext context, PaymentMandate mandate) {
            resumeCalls++;
            return receipt(context, PaymentReceipt.Status.success);
        }

        private static PaymentReceipt receipt(PaymentContext context, PaymentReceipt.Status status) {
            return new PaymentReceipt(null, context.offer().offerId(), status, "1", null,
                    null, null, null, Instant.now());
        }
    }

    private static final class IoFailingHandler implements IntentHandler {
        @Override public String intentKind() { return ExactIntent.KIND; }
        @Override public Set<String> credentialKinds() { return Set.of(Eip3009Credential.KIND); }
        @Override public Set<PaymentOperation> operations() { return Set.of(PaymentOperation.PAY); }

        @Override
        public PaymentReceipt handle(PaymentContext context, PaymentMandate mandate)
                throws IOException {
            throw new IOException("transport diagnostic");
        }
    }

    private static final class PendingThenIoFailureHandler implements IntentHandler {
        private int handleCalls;
        private int resumeCalls;

        @Override public String intentKind() { return ExactIntent.KIND; }
        @Override public Set<String> credentialKinds() { return Set.of(Eip3009Credential.KIND); }
        @Override public Set<PaymentOperation> operations() { return Set.of(PaymentOperation.PAY); }

        @Override
        public PaymentReceipt handle(PaymentContext context, PaymentMandate mandate) {
            handleCalls++;
            return new PaymentReceipt(null, context.offer().offerId(),
                    PaymentReceipt.Status.pending, "1",
                    new PaymentReceipt.OnchainInfo("0x" + "99".repeat(32), null, null),
                    null, null, null, Instant.now());
        }

        @Override
        public PaymentReceipt resume(PaymentContext context, PaymentMandate mandate)
                throws IOException {
            resumeCalls++;
            throw new IOException("status unavailable");
        }
    }

    private static final class MutableClock extends Clock {
        private Instant current;

        private MutableClock(Instant current) {
            this.current = current;
        }

        private void set(Instant current) {
            this.current = current;
        }

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return current; }
    }
}

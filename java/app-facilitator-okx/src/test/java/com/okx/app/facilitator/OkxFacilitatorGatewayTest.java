package com.okx.app.facilitator;

import com.fasterxml.jackson.databind.JsonNode;
import com.okx.app.core.GatewayCommand;
import com.okx.app.core.AppErrorReason;
import com.okx.app.core.PaymentException;
import com.okx.app.core.GatewayResult;
import com.okx.app.core.PaymentOperation;
import com.okx.app.protocol.JsonSupport;
import com.okx.app.protocol.PaymentMandate;
import com.okx.app.protocol.PaymentOffer;
import com.okx.app.protocol.PaymentReceipt;
import com.okx.app.protocol.RefundRequest;
import com.okx.app.protocol.credential.ChannelVoucherCredential;
import com.okx.app.protocol.credential.Eip3009Credential;
import com.okx.app.protocol.credential.Permit2Credential;
import com.okx.app.protocol.credential.SubscriptionCredential;
import com.okx.app.protocol.intent.ChannelIntent;
import com.okx.app.protocol.intent.ExactIntent;
import com.okx.app.protocol.intent.MeteredIntent;
import com.okx.app.protocol.intent.SubscriptionIntent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.SSLHandshakeException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OkxFacilitatorGatewayTest {
    @Test
    void http200MissingSubscriptionTermsIsInvalidParamsNotTransportFailure() {
        AtomicInteger calls = new AtomicInteger();
        HttpExecutor executor = (method, uri, body, headers, timeout) -> {
            calls.incrementAndGet();
            return new HttpExecutor.HttpResult(200,
                    "{\"code\":\"50000\",\"data\":null,"
                            + "\"msg\":\"Invalid challenge.request: missing termsDeadline\"}");
        };
        assertThatThrownBy(() -> gateway(executor).discoverProfile("eip155:196"))
                .isInstanceOf(PaymentException.class)
                .hasMessage("invalid_params")
                .hasMessageNotContaining("missing termsDeadline")
                .satisfies(error -> {
                    assertThat(((PaymentException) error).reason()).isEqualTo(AppErrorReason.INVALID_PARAMS);
                    assertThat(((PaymentException) error).reason().retriable()).isFalse();
                });
        assertThat(calls).hasValue(1);
    }

    @Test
    void explicitEnvelopeBusinessReasonIsPreservedAndNotRetried() {
        AtomicInteger calls = new AtomicInteger();
        HttpExecutor executor = (method, uri, body, headers, timeout) -> {
            calls.incrementAndGet();
            return new HttpExecutor.HttpResult(200,
                    "{\"code\":\"invalid_params\",\"errorReason\":\"signature_invalid\",\"errorMessage\":\"rejected\"}");
        };
        assertThatThrownBy(() -> gateway(executor).discoverProfile("eip155:196"))
                .isInstanceOf(PaymentException.class)
                .satisfies(error -> assertThat(((PaymentException) error).reason())
                        .isEqualTo(AppErrorReason.SIGNATURE_INVALID));
        assertThat(calls).hasValue(1);
    }

    @Test
    void verifyAndFailedReceiptsUseOnlyProtocolReasons() throws Exception {
        var offer = exactOffer();
        var credential = new Eip3009Credential(address(1), offer.payee(), "7", 0,
                offer.validBefore().getEpochSecond(), bytes32(4), 27, bytes32(5), bytes32(6));
        var command = new GatewayCommand(offer, mandate(offer, credential), PaymentOperation.PAY, "7", null, true);
        String rejection = """
                {"valid":false,"error_reason":"insufficient_balance","error_message":"private upstream details"}
                """;
        assertThatThrownBy(() -> gateway(new RecordingExecutor(List.of(rejection))).verify(command))
                .isInstanceOfSatisfying(PaymentException.class, e -> {
                    assertThat(e.code()).isEqualTo("insufficient_balance");
                    assertThat(e.reason().retriable()).isTrue();
                    assertThat(e.getMessage()).isEqualTo("insufficient_balance");
                });

        var rejected = gateway(new RecordingExecutor(List.of(rejection))).execute(command);
        assertThat(rejected.errorCode()).isEqualTo("insufficient_balance");
        assertThat(rejected.errorMessage()).isEqualTo(rejected.errorCode());

        var executor = new RecordingExecutor(List.of("""
                {"valid":true}
                """, """
                {"protocol":"app/1","success":false,"status":"failed",
                 "errorReason":"private upstream reason","errorMessage":"private upstream details"}
                """));
        var failed = gateway(executor).execute(command);
        assertThat(failed.status()).isEqualTo(PaymentReceipt.Status.failed);
        assertThat(failed.errorCode()).isEqualTo("internal_error");
        assertThat(failed.errorMessage()).isEqualTo("internal_error");
        assertThat(executor.calls).hasSize(2);
    }

    @Test
    void envelopeRejectsUnrecognizedDiagnosticValues() {
        var executor = new RecordingExecutor(List.of("""
                {"code":"private code","errorReason":"private reason","msg":"private upstream details"}
                """));
        assertThatThrownBy(() -> gateway(executor).discoverProfile("eip155:196"))
                .isInstanceOf(java.io.IOException.class)
                .hasMessage("internal_error");
        assertThat(executor.calls).hasSize(1);
    }

    @Test
    void tlsHandshakeFailureIsRetriedBeforeImmediatePaymentRequestIsDelivered() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HttpExecutor executor = (method, uri, body, headers, timeout) -> {
            int call = calls.getAndIncrement();
            if (call == 0) throw new SSLHandshakeException("remote closed during handshake");
            if (call == 1) {
                return new HttpExecutor.HttpResult(200,
                        "{\"code\":0,\"data\":{\"valid\":true}}");
            }
            return new HttpExecutor.HttpResult(200,
                    "{\"code\":0,\"data\":{\"success\":true,"
                            + "\"status\":\"success\",\"protocol\":\"app/1\","
                            + "\"settledAmount\":\"7\"}}");
        };
        PaymentOffer offer = exactOffer();
        Instant now = Instant.now();
        Eip3009Credential credential = new Eip3009Credential(address(1), offer.payee(), "7",
                now.minusSeconds(5).getEpochSecond(), offer.validBefore().getEpochSecond(),
                bytes32(4), 27, bytes32(5), bytes32(6));

        GatewayResult result = gateway(executor).execute(new GatewayCommand(
                offer, mandate(offer, credential), PaymentOperation.PAY, "7", null, true));

        assertThat(result.status()).isEqualTo(PaymentReceipt.Status.success);
        assertThat(calls).hasValue(3);
    }

    @Test
    void genericIoFailureIsNotBlindlyRetried() {
        AtomicInteger calls = new AtomicInteger();
        HttpExecutor executor = (method, uri, body, headers, timeout) -> {
            calls.incrementAndGet();
            throw new java.io.IOException("delivery state unknown");
        };
        PaymentOffer offer = exactOffer();
        Instant now = Instant.now();
        Eip3009Credential credential = new Eip3009Credential(address(1), offer.payee(), "7",
                now.minusSeconds(5).getEpochSecond(), offer.validBefore().getEpochSecond(),
                bytes32(4), 27, bytes32(5), bytes32(6));

        assertThatThrownBy(() -> gateway(executor).execute(new GatewayCommand(
                offer, mandate(offer, credential), PaymentOperation.PAY, "7", null, true)))
                .isInstanceOf(java.io.IOException.class)
                .hasMessage("delivery state unknown");
        assertThat(calls).hasValue(1);
    }

    @Test
    void facilitatorTimeoutRemainsPendingSoTransportCanFailClosed() throws Exception {
        RecordingExecutor executor = new RecordingExecutor(List.of(
                "{\"code\":0,\"data\":{\"valid\":true}}",
                "{\"code\":0,\"data\":{\"success\":false,\"status\":\"timeout\","
                        + "\"protocol\":\"app/1\",\"settledAmount\":\"7\"}}"));
        PaymentOffer offer = exactOffer();
        Instant now = Instant.now();
        Eip3009Credential credential = new Eip3009Credential(address(1), offer.payee(), "7",
                now.minusSeconds(5).getEpochSecond(), offer.validBefore().getEpochSecond(),
                bytes32(4), 27, bytes32(5), bytes32(6));

        GatewayResult result = gateway(executor).execute(new GatewayCommand(
                offer, mandate(offer, credential), PaymentOperation.PAY, "7", null, true));

        assertThat(result.status()).isEqualTo(PaymentReceipt.Status.timeout);
    }

    @Test
    void upstreamErrorsCannotLeakCredentialMaterialThroughExceptionMessages() {
        String sensitiveSignature = signature(7);
        String sensitiveRawTransaction = "0x" + "ab".repeat(100);
        HttpExecutor executor = (method, uri, body, headers, timeout) -> new HttpExecutor.HttpResult(
                400, "{\"code\":\"invalid\",\"msg\":\"bad signature "
                        + sensitiveSignature + "\",\"data\":{\"signature\":\""
                        + sensitiveSignature + "\",\"signedTx\":\""
                        + sensitiveRawTransaction + "\"}}");
        PaymentOffer offer = exactOffer();
        Instant now = Instant.now();
        Eip3009Credential credential = new Eip3009Credential(address(1), offer.payee(), "7",
                now.minusSeconds(5).getEpochSecond(), offer.validBefore().getEpochSecond(),
                bytes32(4), 27, bytes32(5), bytes32(6));

        assertThatThrownBy(() -> gateway(executor).execute(new GatewayCommand(
                offer, mandate(offer, credential), PaymentOperation.PAY, "7", null, true)))
                .hasMessage("facilitator HTTP 400")
                .hasMessageNotContaining(sensitiveSignature)
                .hasMessageNotContaining(sensitiveRawTransaction);
    }

    @Test
    void meteredUsesAppVerifyThenUnifiedSettle() throws Exception {
        RecordingExecutor executor = new RecordingExecutor(List.of(
                "{\"code\":0,\"data\":{\"valid\":true,\"payer\":\"" + address(1) + "\"}}",
                "{\"code\":0,\"data\":{\"success\":true,\"status\":\"success\","
                        + "\"protocol\":\"app/1\",\"intent\":\"upto\","
                        + "\"payer\":\"" + address(1) + "\",\"settledAmount\":\"3\","
                        + "\"reference\":\"" + bytes32(9) + "\"}}"));
        OkxFacilitatorGateway gateway = gateway(executor);
        Instant now = Instant.now();
        PaymentOffer offer = new PaymentOffer(null, "offer", "eip155:196", address(3), address(2),
                new MeteredIntent("10", new MeteredIntent.Meter("request", "1", 1, null), null),
                PaymentOffer.Mode.instant, null,
                new PaymentOffer.FacilitatorRef(address(4), null, null, List.of("permit2")),
                now.plus(Duration.ofMinutes(5)), null,
                new PaymentOffer.SigningHint(List.of("permit2"), null, null,
                        address(8), address(7)));
        Permit2Credential credential = new Permit2Credential(address(8),
                new Permit2Credential.Permitted(offer.asset(), "10"), address(7), "12",
                1_900_000_000, signature(1),
                new Permit2Credential.Witness(offer.payee(), address(4), 0));
        PaymentMandate mandate = mandate(offer, credential);

        GatewayResult result = gateway.execute(new GatewayCommand(
                offer, mandate, PaymentOperation.PAY, "3", null, true));

        assertThat(result.status()).isEqualTo(PaymentReceipt.Status.success);
        assertThat(result.amount()).isEqualTo("3");
        assertThat(result.transactionHash()).isEqualTo(bytes32(9));
        assertThat(executor.calls).extracting(Call::target).containsExactly(
                "/api/v6/pay/app/v1/verify", "/api/v6/pay/app/v1/settle");

        JsonNode verify = body(executor.calls.get(0));
        assertThat(verify.at("/challenge/protocol").asText()).isEqualTo("app/1");
        assertThat(verify.at("/challenge/intent").asText()).isEqualTo("upto");
        assertThat(verify.at("/payload/type").asText()).isEqualTo("permit2");
        assertThat(verify.at("/payload/witness/facilitator").asText()).isEqualTo(address(4));
        JsonNode request = decoded(verify.at("/challenge/request").asText());
        assertThat(request.path("amount").asText()).isEqualTo("10");
        assertThat(request.at("/methodDetails/permit2/spender").asText()).isEqualTo(address(7));
        assertThat(body(executor.calls.get(1)).path("actualAmount").asText()).isEqualTo("3");
    }

    @Test
    void exactAuthorizationUsesFlatAppPayload() throws Exception {
        RecordingExecutor executor = new RecordingExecutor(List.of(
                "{\"code\":0,\"data\":{\"valid\":true}}",
                "{\"code\":0,\"data\":{\"success\":true,\"status\":\"success\","
                        + "\"protocol\":\"app/1\",\"settledAmount\":\"7\","
                        + "\"reference\":\"" + bytes32(9) + "\"}}"));
        OkxFacilitatorGateway gateway = gateway(executor);
        PaymentOffer offer = exactOffer();
        Instant now = Instant.now();
        Eip3009Credential credential = new Eip3009Credential(address(1), offer.payee(), "7",
                now.minusSeconds(5).getEpochSecond(), offer.validBefore().getEpochSecond(),
                bytes32(4), 27, bytes32(5), bytes32(6));

        gateway.execute(new GatewayCommand(offer, mandate(offer, credential),
                PaymentOperation.PAY, "7", null, true));

        JsonNode request = body(executor.calls.get(0));
        assertThat(request.fieldNames()).toIterable()
                .containsExactly("challenge", "source", "payload");
        assertThat(request.at("/challenge/intent").asText()).isEqualTo("charge");
        assertThat(request.at("/source").asText())
                .isEqualTo("did:pkh:eip155:196:" + address(1));
        assertThat(request.at("/payload/type").asText()).isEqualTo("authorization");
        assertThat(request.at("/payload/value").asText()).isEqualTo("7");
    }

    @Test
    void exactStatusRecoveryQueriesOfferWithoutResubmittingCredential() throws Exception {
        RecordingExecutor executor = new RecordingExecutor(List.of(
                "{\"code\":0,\"data\":{\"status\":\"success\","
                        + "\"payer\":\"" + address(1) + "\",\"settledAmount\":\"7\","
                        + "\"reference\":\"" + bytes32(9) + "\"}}"));
        PaymentOffer offer = exactOffer();
        Instant now = Instant.now();
        Eip3009Credential credential = new Eip3009Credential(address(1), offer.payee(), "7",
                now.minusSeconds(5).getEpochSecond(), offer.validBefore().getEpochSecond(),
                bytes32(4), 27, bytes32(5), bytes32(6));

        GatewayResult result = gateway(executor).execute(new GatewayCommand(
                offer, mandate(offer, credential), PaymentOperation.STATUS,
                null, offer.offerId(), false));

        assertThat(result.status()).isEqualTo(PaymentReceipt.Status.success);
        assertThat(result.amount()).isEqualTo("7");
        assertThat(result.transactionHash()).isEqualTo(bytes32(9));
        assertThat(executor.calls).extracting(Call::method).containsExactly("GET");
        assertThat(executor.calls).extracting(Call::target).containsExactly(
                "/api/v6/pay/app/v1/offer?offerId=" + offer.offerId());
    }

    @Test
    void discoversCapabilitiesAndSubscriptionContractFromAppEndpoints() throws Exception {
        RecordingExecutor executor = new RecordingExecutor(List.of("""
                {"code":0,"data":{
                  "protocol":"app/1",
                  "methods":{"evm":{
                    "chains":[196],
                    "permit2Address":"0x000000000022D473030F116dDEE9F6B43aC78BA3",
                    "exactPermit2Proxy":"0x1111111111111111111111111111111111111111",
                    "uptoPermit2Proxy":"0x2222222222222222222222222222222222222222",
                    "facilitator":"0x3333333333333333333333333333333333333333"
                  }},
                  "intents":{}
                }}
                """, """
                {"code":0,"data":{
                  "nonce":4,
                  "subscriptionContract":"0x4444444444444444444444444444444444444444",
                  "permit2Contract":"0x000000000022D473030F116dDEE9F6B43aC78BA3"
                }}
                """));

        FacilitatorProfile profile = gateway(executor)
                .discoverProfile("eip155:196", address(5), address(6));

        assertThat(profile.immediateFacilitatorAddress())
                .isEqualTo("0x3333333333333333333333333333333333333333");
        assertThat(profile.subscriptionFacilitatorAddress())
                .isEqualTo("0x3333333333333333333333333333333333333333");
        assertThat(profile.subscriptionContract())
                .isEqualTo("0x4444444444444444444444444444444444444444");
        assertThat(profile.exactPermit2Spender())
                .isEqualTo("0x1111111111111111111111111111111111111111");
        assertThat(profile.meteredPermit2Spender())
                .isEqualTo("0x2222222222222222222222222222222222222222");
        assertThat(executor.calls).extracting(Call::target).containsExactly(
                "/api/v6/pay/app/v1/capabilities",
                "/api/v6/pay/app/v1/subscription/allowance-status?buyer=" + address(5)
                        + "&token=" + address(6) + "&chainId=196");
    }

    @Test
    void channelOpenUsesTheSameUnifiedSettleEndpoint() throws Exception {
        RecordingExecutor executor = new RecordingExecutor(List.of(
                "{\"code\":0,\"data\":{\"success\":true,\"status\":\"success\","
                        + "\"protocol\":\"app/1\",\"intent\":\"session\","
                        + "\"settledAmount\":\"20\","
                        + "\"reference\":\"" + bytes32(9) + "\"}}"));
        PaymentOffer offer = new PaymentOffer(null, "channel-offer", "eip155:196",
                address(3), address(2),
                new ChannelIntent(address(9), "20", "1",
                        new MeteredIntent.Meter("request", "1", 1, null),
                        3_600, 300L, true, null), PaymentOffer.Mode.persistent, null,
                new PaymentOffer.FacilitatorRef(address(4), null, null,
                        List.of("channel-voucher")),
                Instant.now().plus(Duration.ofMinutes(5)), null,
                new PaymentOffer.SigningHint(List.of("channel-voucher"), null,
                        new PaymentOffer.Eip712Domain("EVM Payment Channel", "1", 196,
                                address(9), null), null, null));
        Instant now = Instant.now();
        Eip3009Credential authorization = new Eip3009Credential(address(1), address(9), "20",
                0, now.plusSeconds(300).getEpochSecond(), bytes32(4),
                27, bytes32(5), bytes32(6));
        ChannelVoucherCredential credential = new ChannelVoucherCredential(
                "open", bytes32(2), null, 0, null, null, authorization,
                bytes32(3), address(8));

        GatewayResult result = gateway(executor).execute(new GatewayCommand(
                offer, mandate(offer, credential), PaymentOperation.OPEN, null, null, true));

        assertThat(result.reference()).isEqualTo(bytes32(2));
        assertThat(result.accessKind()).isEqualTo("channel");
        assertThat(executor.calls.get(0).target()).isEqualTo("/api/v6/pay/app/v1/settle");
        JsonNode request = body(executor.calls.get(0));
        assertThat(request.at("/challenge/intent").asText()).isEqualTo("session");
        assertThat(request.at("/payload/action").asText()).isEqualTo("open");
        assertThat(request.at("/payload/type").asText()).isEqualTo("authorization");
    }

    @Test
    void channelTopUpMapsNestedAuthorizationAndUsesUnifiedSettle() throws Exception {
        RecordingExecutor executor = new RecordingExecutor(List.of(
                "{\"code\":0,\"data\":{\"success\":true,\"status\":\"success\","
                        + "\"protocol\":\"app/1\",\"intent\":\"session\","
                        + "\"settledAmount\":\"27\"}}"));
        PaymentOffer offer = channelOffer();
        Instant now = Instant.now();
        Eip3009Credential authorization = new Eip3009Credential(address(1), address(9), "7",
                0, now.plusSeconds(300).getEpochSecond(), bytes32(7),
                27, bytes32(5), bytes32(6));
        ChannelVoucherCredential credential = new ChannelVoucherCredential(
                "topup", bytes32(2), null, 0, null, null, authorization,
                null, null, "7", bytes32(8), null, null, null);

        GatewayResult result = gateway(executor).execute(new GatewayCommand(
                offer, mandate(offer, credential), PaymentOperation.TOP_UP, null, null, true));

        assertThat(result.amount()).isEqualTo("27");
        assertThat(executor.calls.get(0).target()).isEqualTo("/api/v6/pay/app/v1/settle");
        JsonNode request = body(executor.calls.get(0));
        assertThat(request.at("/payload/action").asText()).isEqualTo("topup");
        assertThat(request.at("/payload/additionalDeposit").asText()).isEqualTo("7");
        assertThat(request.at("/payload/topUpSalt").asText()).isEqualTo(bytes32(8));
        assertThat(request.at("/payload/authorization/value").asText()).isEqualTo("7");
        assertThat(request.at("/payload/signature").asText()).hasSize(132);
    }

    @Test
    void channelSettleAndCloseUseTheirSpecifiedWireShapes() throws Exception {
        PaymentOffer offer = channelOffer();
        ChannelVoucherCredential settle = new ChannelVoucherCredential(
                "settle", bytes32(2), "5", 0, signature(1), null,
                null, null, null, null, null, signature(2), "42", "1900000000");
        JsonNode settleBody = JsonSupport.MAPPER.valueToTree(new AppPayWireMapper().settleRequest(
                new GatewayCommand(offer, mandate(offer, settle), PaymentOperation.SETTLE,
                        null, offer.offerId(), true)));
        assertThat(settleBody.at("/payload/action").asText()).isEqualTo("voucher");
        assertThat(settleBody.at("/payload/voucherSignature").asText()).isEqualTo(signature(1));
        assertThat(settleBody.at("/payload/payeeSignature").asText()).isEqualTo(signature(2));
        assertThat(settleBody.at("/payload/nonce").asText()).isEqualTo("42");

        RecordingExecutor executor = new RecordingExecutor(List.of(
                "{\"code\":0,\"data\":{\"success\":true,\"status\":\"success\","
                        + "\"protocol\":\"app/1\",\"intent\":\"session\","
                        + "\"settledAmount\":\"5\"}}"));
        ChannelVoucherCredential close = new ChannelVoucherCredential(
                "close", bytes32(2), "5", 0, signature(1), null,
                null, null, null, null, null, signature(2), "43", "1900000001");
        gateway(executor).execute(new GatewayCommand(offer, mandate(offer, close),
                PaymentOperation.CLOSE, null, offer.offerId(), true));

        assertThat(executor.calls.get(0).target())
                .isEqualTo("/api/v6/pay/app/v1/session/close");
        JsonNode closeBody = body(executor.calls.get(0));
        assertThat(closeBody.path("offerId").asText()).isEqualTo(offer.offerId());
        assertThat(closeBody.path("channelId").asText()).isEqualTo(bytes32(2));
        assertThat(closeBody.path("voucherSignature").asText()).isEqualTo(signature(1));
        assertThat(closeBody.path("payeeSignature").asText()).isEqualTo(signature(2));
    }

    @Test
    void subscriptionKeepsValidatedBytes32PlanIdOnTheWire() throws Exception {
        Instant now = Instant.now();
        String asset = address(3);
        String contract = address(9);
        SubscriptionIntent intent = new SubscriptionIntent("1",
                SubscriptionIntent.AmountMode.fixed, 300,
                SubscriptionIntent.PeriodMode.fixed_seconds, 12, Instant.EPOCH, contract,
                new SubscriptionIntent.Plan("0x" + "64".repeat(32), "Demo Basic", null, 1, List.of()),
                new SubscriptionIntent.InitialCharge(1, "1", true),
                SubscriptionIntent.RefundPolicy.no_prorate, null);
        PaymentOffer offer = new PaymentOffer(null, "subscription-offer", "eip155:196",
                asset, address(2), intent, PaymentOffer.Mode.persistent, null,
                new PaymentOffer.FacilitatorRef(address(4), null, null,
                        List.of("subscription")), now.plusSeconds(300), null,
                new PaymentOffer.SigningHint(List.of("subscription"),
                        new PaymentOffer.Eip712Domain("A2APaySubscription", "1", 196,
                                contract, null), null, address(8), contract));
        SubscriptionCredential.PermitSingle permit = new SubscriptionCredential.PermitSingle(
                new SubscriptionCredential.PermitDetails(asset, "12", 1_900_000_000, 0),
                contract, "1900000000");
        SubscriptionCredential.SubscriptionTerms terms =
                new SubscriptionCredential.SubscriptionTerms(address(1), offer.payee(), address(4),
                        asset, "1", 300, 12, 0, 1, "1",
                        now.plusSeconds(300).getEpochSecond(), bytes32(5), bytes32(6), 1,
                        bytes32(0), 0, 0,
                        "0x7343d8463f25dc0d052faf02bea9b87532d9042bf086d8db8e78aff244a56b76");
        SubscriptionCredential credential = new SubscriptionCredential(196, terms, permit,
                signature(2), signature(3), true);

        Map<String, Object> body = new AppPayWireMapper().settleRequest(new GatewayCommand(
                offer, mandate(offer, credential), PaymentOperation.CREATE, null, null, true));
        JsonNode request = decoded(JsonSupport.MAPPER.valueToTree(body)
                .at("/challenge/request").asText());

        assertThat(intent.plan().planId()).isEqualTo("0x" + "64".repeat(32));
        assertThat(request.at("/plan/id").asText())
                .isEqualTo("0x" + "64".repeat(32));
    }

    @Test
    void refundPostsTheSignedSellerEip3009PayloadAndParsesTheReceipt() throws Exception {
        java.util.List<String> capturedPaths = new ArrayList<>();
        java.util.List<String> capturedBodies = new ArrayList<>();
        HttpExecutor executor = (method, uri, body, headers, timeout) -> {
            capturedPaths.add(uri.getPath());
            capturedBodies.add(body);
            return new HttpExecutor.HttpResult(200, "{\"code\":0,\"data\":{"
                    + "\"success\":true,\"status\":\"success\",\"protocol\":\"app/1\","
                    + "\"offerId\":\"refund-1\",\"settledAmount\":\"5\","
                    + "\"timestamp\":\"2026-01-01T00:00:00Z\"}}");
        };
        Eip3009Credential payload = new Eip3009Credential(address(1), address(2), "5",
                Instant.parse("2026-01-01T00:00:00Z").minusSeconds(5).getEpochSecond(),
                Instant.parse("2026-01-01T01:00:00Z").getEpochSecond(),
                bytes32(9), 27, bytes32(10), bytes32(11));
        RefundRequest request = new RefundRequest("origin-offer-1", "refund-1", "5",
                "customer requested", payload, true);

        PaymentReceipt receipt = gateway(executor).refund(request);

        assertThat(capturedPaths).containsExactly(OkxFacilitatorGateway.API_ROOT + "/refund");
        JsonNode sentBody = JsonSupport.MAPPER.readTree(capturedBodies.get(0));
        assertThat(sentBody.path("originOfferId").asText()).isEqualTo("origin-offer-1");
        assertThat(sentBody.path("refundOfferId").asText()).isEqualTo("refund-1");
        assertThat(sentBody.path("amount").asText()).isEqualTo("5");
        assertThat(sentBody.path("reason").asText()).isEqualTo("customer requested");
        assertThat(sentBody.path("syncSettle").asBoolean()).isTrue();
        assertThat(sentBody.path("payload").path("type").asText()).isEqualTo("seller-eip3009");
        assertThat(sentBody.path("payload").path("from").asText()).isEqualTo(address(1));
        assertThat(sentBody.path("payload").path("to").asText()).isEqualTo(address(2));
        assertThat(sentBody.path("payload").path("value").asText()).isEqualTo("5");
        assertThat(sentBody.path("payload").has("signature")).isTrue();

        assertThat(receipt.status()).isEqualTo(PaymentReceipt.Status.success);
        assertThat(receipt.offerId()).isEqualTo("refund-1");
        assertThat(receipt.settledAmount()).isEqualTo("5");
    }

    @Test
    void publicSubscriptionManagementUsesCurrentAppEndpointsAndPreservesTimeout() throws Exception {
        RecordingExecutor executor = new RecordingExecutor(List.of(
                "{\"code\":0,\"data\":{\"success\":false,\"status\":\"timeout\",\"protocol\":\"app/1\",\"offerId\":\"offer-1\"}}",
                "{\"code\":0,\"data\":{\"success\":true,\"status\":\"success\",\"offerId\":\"offer-1\"}}",
                "{\"code\":0,\"data\":{\"success\":true,\"status\":\"success\",\"offerId\":\"offer-1\"}}"));
        OkxFacilitatorGateway gateway = gateway(executor);

        SubscriptionChargeResult charged = gateway.subscriptionCharge("offer-1", true);
        gateway.subscriptionCancel("offer-1", new SubscriptionCancelAuthorization(
                1, 0, bytes32(1), "1", 2_100_000_000L, signature(1)), true);
        gateway.subscriptionCancelPendingChange("offer-1",
                new SubscriptionPendingChangeCancelAuthorization(
                        bytes32(1), bytes32(2), "2", 2_100_000_000L, signature(2)), true);

        assertThat(charged.receipt().status()).isEqualTo(PaymentReceipt.Status.timeout);
        assertThat(executor.calls).extracting(Call::target).containsExactly(
                OkxFacilitatorGateway.API_ROOT + "/subscription/charge",
                OkxFacilitatorGateway.API_ROOT + "/subscription/cancel",
                OkxFacilitatorGateway.API_ROOT + "/subscription/cancel-pending-change");
        assertThat(body(executor.calls.get(1)).at("/cancelAuthorization/subId").asText())
                .isEqualTo(bytes32(1));
        assertThat(body(executor.calls.get(2)).at("/authorization/newSubId").asText())
                .isEqualTo(bytes32(2));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", ",\"pendingChange\":null", ",\"pendingChange\":{}"})
    void subscriptionListParsesAuthoritativeRowsForAccessAndRestartRecovery(String changeField) throws Exception {
        RecordingExecutor executor = new RecordingExecutor(List.of("""
                {"code":0,"data":{"subscriptions":[{
                  "offerId":"offer-1","subId":"%s","chainIndex":196,"state":1,
                  "payer":"%s","token":"%s","amountPerPeriod":"1",
                  "periodSec":60,"periodMode":0,"maxPeriods":2,"startAt":100,
                  "billingAnchorAt":100,"initialChargePeriods":1,"initialChargeAmount":"1",
                  "lastChargedPeriod":1,"totalPulled":"1","planId":"%s","planTier":1,
                  "changedToSubId":null,"isActive":true,"serviceEnded":false,
                  "currentPeriod":2,"elapsedPeriods":2,"nextChargeableAt":160%s
                }]}}
                """.formatted(bytes32(1), address(1), address(3), bytes32(2), changeField)));

        List<BuyerSubscription> rows = gateway(executor).subscriptionList(address(1), 20, 0);

        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).offerId()).isEqualTo("offer-1");
        assertThat(rows.get(0).lastChargedPeriod()).isEqualTo(1);
        assertThat(rows.get(0).elapsedPeriods()).isEqualTo(2);
        if (changeField.endsWith("{}")) assertThat(rows.get(0).pendingChange().isObject()).isTrue();
        else assertThat(rows.get(0).pendingChange() == null || rows.get(0).pendingChange().isNull()).isTrue();
        assertThat(executor.calls).extracting(Call::target).containsExactly(
                OkxFacilitatorGateway.API_ROOT + "/subscription/list?buyer=" + address(1)
                        + "&limit=20&offset=0");
    }

    @Test
    void subscriptionListStillRejectsUnknownRowFields() {
        RecordingExecutor executor = new RecordingExecutor(List.of("""
                {"code":0,"data":{"subscriptions":[{"offerId":"offline","unexpectedField":true}]}}
                """));
        assertThatThrownBy(() -> gateway(executor).subscriptionList(address(1), 20, 0))
                .isInstanceOf(com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException.class)
                .hasMessageContaining("unexpectedField");
        assertThat(executor.calls).hasSize(1);
    }

    private static OkxFacilitatorGateway gateway(HttpExecutor executor) {
        OkxFacilitatorConfig config = new OkxFacilitatorConfig("api", "secret", "pass");
        config.baseUrl = "https://facilitator.test";
        config.httpExecutor = executor;
        return new OkxFacilitatorGateway(config);
    }

    @Test void receiptBindingAndUnknownOrContradictoryStatusCannotBecomeSuccess() {
        var offer = exactOffer(); var now = Instant.now();
        var credential = new Eip3009Credential(address(1), offer.payee(), "7", 0, now.plusSeconds(300).getEpochSecond(), bytes32(4), 27, bytes32(5), bytes32(6));
        for (String field : List.of("\"offerId\":\"another\"", "\"payer\":\"" + address(9) + "\"", "\"intent\":\"session\"",
                "\"method\":\"other\"", "\"status\":\"unexpected\"", "\"success\":false")) {
            String body = "{\"protocol\":\"app/1\",\"status\":\"success\",\"success\":true," + field + "}";
            var executor = new RecordingExecutor(List.of("{\"valid\":true}", body));
            assertThatThrownBy(() -> gateway(executor).execute(new GatewayCommand(offer, mandate(offer, credential), PaymentOperation.PAY, "7", null, true)))
                    .isInstanceOf(PaymentException.class);
        }
    }

    @Test void lifecycleResumeUsesTheAcceptedHashNotTheLatestOtherTransaction() throws Exception {
        var offer = channelOffer(); String channelId = bytes32(1), original = bytes32(2), latest = bytes32(3);
        var credential = new ChannelVoucherCredential("close", channelId, "2", 0, null, null, null, null, null);
        var command = new GatewayCommand(offer, mandate(offer, credential), PaymentOperation.CLOSE, null, offer.offerId(), false);
        var previous = new PaymentReceipt(null, offer.offerId(), PaymentReceipt.Status.pending, "2",
                new PaymentReceipt.OnchainInfo(original, null, null), null, null, null, Instant.now());
        String offerView = "{\"offerId\":\"channel-offer\",\"status\":\"success\",\"reference\":\"" + latest +
                "\",\"session\":{\"channelId\":\"" + channelId + "\"}}";
        String history = "{\"offerId\":\"channel-offer\",\"transactions\":[{\"reference\":\"" + original + "\",\"status\":\"pending\"}]}";
        var executor = new RecordingExecutor(List.of(offerView, history));
        assertThat(gateway(executor).resume(command, previous).status()).isEqualTo(PaymentReceipt.Status.pending);
        var success = new RecordingExecutor(List.of(offerView, history.replace("pending", "success")));
        var result = gateway(success).resume(command, previous);
        assertThat(result.status()).isEqualTo(PaymentReceipt.Status.success); assertThat(result.transactionHash()).isEqualTo(original);
        var noHash = new PaymentReceipt(null, offer.offerId(), PaymentReceipt.Status.pending, "2", null, null, null, null, Instant.now());
        assertThat(gateway(new RecordingExecutor(List.of(offerView))).resume(command, noHash).status()).isEqualTo(PaymentReceipt.Status.pending);
    }

    @Test void refundAlsoRejectsAContradictoryConfirmedSuccessFlag() {
        var origin = new RefundRequest("origin", "refund", "1", null,
                new Eip3009Credential(address(1), address(2), "1", 0, 9_999_999_999L, bytes32(1), 27, bytes32(2), bytes32(3)), true);
        var executor = new RecordingExecutor(List.of("{\"protocol\":\"app/1\",\"success\":false,\"status\":\"confirmed\",\"offerId\":\"refund\"}"));
        assertThatThrownBy(() -> gateway(executor).refund(origin)).isInstanceOf(PaymentException.class).hasMessageContaining("contradictory");
    }

    private static PaymentOffer channelOffer() {
        Instant now = Instant.now();
        return new PaymentOffer(null, "channel-offer", "eip155:196",
                address(3), address(2),
                new ChannelIntent(address(9), "20", "1",
                        new MeteredIntent.Meter("request", "1", 1, null),
                        3_600, 300L, true, null), PaymentOffer.Mode.persistent, null,
                new PaymentOffer.FacilitatorRef(address(4), null, null,
                        List.of("channel-voucher")), now.plusSeconds(300), null,
                new PaymentOffer.SigningHint(List.of("channel-voucher"),
                        new PaymentOffer.Eip712Domain("Global Dollar", "1", 196,
                                address(3), null),
                        new PaymentOffer.Eip712Domain("EVM Payment Channel", "1", 196,
                                address(9), null), null, null));
    }

    private static PaymentOffer exactOffer() {
        return new PaymentOffer(null, "offer", "eip155:196", address(3), address(2),
                new ExactIntent("7", null), PaymentOffer.Mode.instant, null,
                new PaymentOffer.FacilitatorRef(address(4), null, null, List.of("eip3009")),
                Instant.now().plus(Duration.ofMinutes(5)),
                new PaymentOffer.Resource("http://localhost/demo", "GET", "demo", "application/json"),
                new PaymentOffer.SigningHint(List.of("eip3009"),
                        new PaymentOffer.Eip712Domain("USDG", "2", 196, address(3), null),
                        null, null, null));
    }

    private static PaymentMandate mandate(PaymentOffer offer,
                                           com.okx.app.protocol.credential.PaymentCredential credential) {
        return new PaymentMandate(null,
                new PaymentMandate.OfferRef(offer.offerId(), bytes32(1)),
                address(1), credential, Instant.now());
    }

    private static JsonNode body(Call call) throws Exception {
        return JsonSupport.MAPPER.readTree(call.body());
    }

    private static JsonNode decoded(String encoded) throws Exception {
        return JsonSupport.MAPPER.readTree(new String(
                Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8));
    }

    private record Call(String method, String origin, String target, String body,
                        Map<String, String> headers) {}

    private static final class RecordingExecutor implements HttpExecutor {
        private final List<String> responses;
        private final List<Call> calls = new ArrayList<>();

        private RecordingExecutor(List<String> responses) { this.responses = responses; }

        @Override
        public HttpResult execute(String method, URI uri, String body, Map<String, String> headers,
                                  Duration timeout) {
            String target = uri.getRawPath()
                    + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
            calls.add(new Call(method, uri.getScheme() + "://" + uri.getAuthority(),
                    target, body, headers));
            return new HttpResult(200, responses.get(calls.size() - 1));
        }
    }

    private static String signature(int value) {
        return "0x" + String.format("%0130x", value);
    }

    private static String address(int value) { return "0x" + String.format("%040x", value); }
    private static String bytes32(int value) { return "0x" + String.format("%064x", value); }
}

package com.okx.app.intent.channel;

import com.okx.app.core.GatewayResult;
import com.okx.app.core.IntentHandlerRegistry;
import com.okx.app.core.PaymentContext;
import com.okx.app.core.PaymentException;
import com.okx.app.core.PaymentOperation;
import com.okx.app.core.PaymentService;
import com.okx.app.crypto.ChannelCrypto;
import com.okx.app.crypto.EvmPrivateKeySigner;
import com.okx.app.protocol.PaymentMandate;
import com.okx.app.protocol.PaymentOffer;
import com.okx.app.protocol.PaymentReceipt;
import com.okx.app.protocol.credential.ChannelVoucherCredential;
import com.okx.app.protocol.credential.Eip3009Credential;
import com.okx.app.protocol.intent.ChannelIntent;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ChannelIntentHandlerFailClosedTest {
    private static final String ASSET = "0x3333333333333333333333333333333333333333";
    private static final String ESCROW = "0x4444444444444444444444444444444444444444";
    private static final String ZERO_ADDRESS = "0x0000000000000000000000000000000000000000";
    private static final String HASH = "0x" + "55".repeat(32);

    @Test
    void pendingOpenOnlyCreatesStateAfterTerminalSuccess() throws Exception {
        EvmPrivateKeySigner payerSigner = EvmPrivateKeySigner.ephemeral();
        PrivateKeyChannelPayeeSigner payeeSigner = PrivateKeyChannelPayeeSigner.ephemeral();
        InMemoryChannelStateStore store = new InMemoryChannelStateStore();
        AtomicInteger calls = new AtomicInteger();
        ChannelIntentHandler handler = new ChannelIntentHandler(command -> {
            if (calls.getAndIncrement() == 0) {
                return new GatewayResult(PaymentReceipt.Status.pending, command.mandate().payer(),
                        "20", "0x" + "99".repeat(32), null, null, null, null,
                        null, null, Map.of());
            }
            String resolvedChannelId = ((ChannelVoucherCredential)
                    command.mandate().credential()).channelId();
            return new GatewayResult(PaymentReceipt.Status.success, command.mandate().payer(),
                    "0", "0x" + "99".repeat(32), null, null, null, null,
                    null, null, Map.of("channelId", resolvedChannelId,
                    "deposit", "20", "settledOnChain", "0", "sessionStatus", "OPEN"));
        }, store, payeeSigner);
        Instant validBefore = Instant.now().plusSeconds(300);
        long authorizationValidBefore = validBefore.plusSeconds(300).getEpochSecond();
        PaymentOffer.Eip712Domain tokenDomain = new PaymentOffer.Eip712Domain(
                "Global Dollar", "1", 196, ASSET, null);
        PaymentOffer offer = new PaymentOffer(null, "pending-open", "eip155:196", ASSET,
                payeeSigner.address(), new ChannelIntent(ESCROW, "20", "1", null,
                3600, 300L, true, "pending test"), PaymentOffer.Mode.persistent,
                null, new PaymentOffer.FacilitatorRef(payeeSigner.address(), null, null,
                List.of(ChannelVoucherCredential.KIND)), validBefore, null,
                new PaymentOffer.SigningHint(List.of(ChannelVoucherCredential.KIND), tokenDomain,
                        new PaymentOffer.Eip712Domain("EVM Payment Channel", "1", 196,
                                ESCROW, null), null, null));
        String salt = "0x" + "aa".repeat(32);
        String channelId = ChannelCrypto.channelId(payerSigner.address(), payeeSigner.address(),
                ASSET, salt, ZERO_ADDRESS, ESCROW, 196);
        String nonce = ChannelCrypto.openAuthorizationNonce(payerSigner.address(),
                payeeSigner.address(), ASSET, salt, ZERO_ADDRESS);
        Eip3009Credential unsigned = new Eip3009Credential(payerSigner.address(), ESCROW, "20",
                0, authorizationValidBefore, nonce, 27,
                "0x" + "11".repeat(32), "0x" + "22".repeat(32));
        String signature = payerSigner.signDigest(
                ChannelCrypto.openAuthorizationDigest(unsigned, tokenDomain));
        Eip3009Credential authorization = new Eip3009Credential(payerSigner.address(), ESCROW,
                "20", 0, authorizationValidBefore, nonce,
                Integer.parseInt(signature.substring(130), 16),
                signature.substring(0, 66), "0x" + signature.substring(66, 130));
        ChannelVoucherCredential credential = new ChannelVoucherCredential("open", channelId,
                null, 0, null, null, authorization, salt, ZERO_ADDRESS);
        PaymentMandate mandate = new PaymentMandate(null,
                new PaymentMandate.OfferRef(offer.offerId(), "0x" + "55".repeat(32)),
                payerSigner.address(), credential, Instant.now());

        PaymentReceipt receipt = handler.handle(new PaymentContext(offer, PaymentOperation.OPEN,
                null, null, true), mandate);

        assertThat(receipt.status()).isEqualTo(PaymentReceipt.Status.pending);
        assertThat(store.find(channelId)).isEmpty();

        PaymentReceipt terminal = handler.resume(new PaymentContext(offer, PaymentOperation.OPEN,
                null, null, true), mandate, receipt);

        assertThat(terminal.status()).isEqualTo(PaymentReceipt.Status.success);
        assertThat(terminal.settledAmount()).isEqualTo("20");
        assertThat(store.find(channelId)).get()
                .extracting(ChannelStateStore.ChannelState::deposit)
                .isEqualTo(new BigInteger("20"));
        assertThat(calls).hasValue(2);
    }

    @Test
    void pendingTopUpRecoversReceiptAmountFromAuthoritativeDeposit() throws Exception {
        EvmPrivateKeySigner payerSigner = EvmPrivateKeySigner.ephemeral();
        PrivateKeyChannelPayeeSigner payeeSigner = PrivateKeyChannelPayeeSigner.ephemeral();
        InMemoryChannelStateStore store = new InMemoryChannelStateStore();
        Instant validBefore = Instant.now().plusSeconds(300);
        PaymentOffer.Eip712Domain tokenDomain = new PaymentOffer.Eip712Domain(
                "Global Dollar", "1", 196, ASSET, null);
        PaymentOffer offer = channelOffer("pending-topup", payeeSigner.address(),
                validBefore, tokenDomain);
        String channelId = "0x" + "ab".repeat(32);
        store.saveIfAbsent(new ChannelStateStore.ChannelState(channelId, offer.offerId(),
                payerSigner.address(), payeeSigner.address(), ASSET, ESCROW, 196,
                payerSigner.address(), new BigInteger("20"), BigInteger.ZERO, null,
                BigInteger.ZERO, BigInteger.ZERO, 0,
                ChannelStateStore.ChannelState.State.OPEN, 0));

        AtomicInteger calls = new AtomicInteger();
        ChannelIntentHandler handler = new ChannelIntentHandler(command -> {
            if (calls.getAndIncrement() == 0) {
                return new GatewayResult(PaymentReceipt.Status.pending, command.mandate().payer(),
                        null, "0x" + "99".repeat(32), null, null, channelId, "channel",
                        null, null, Map.of());
            }
            return new GatewayResult(PaymentReceipt.Status.success, command.mandate().payer(),
                    "0", "0x" + "99".repeat(32), null, null, channelId, "channel",
                    null, null, Map.of("channelId", channelId, "deposit", "27",
                    "settledOnChain", "0", "sessionStatus", "OPEN"));
        }, store, payeeSigner);

        String additionalDeposit = "7";
        String topUpSalt = "0x" + "cd".repeat(32);
        String nonce = ChannelCrypto.topUpAuthorizationNonce(channelId, additionalDeposit,
                payerSigner.address(), topUpSalt);
        Eip3009Credential unsigned = new Eip3009Credential(payerSigner.address(), ESCROW,
                additionalDeposit, 0, validBefore.getEpochSecond(), nonce, 27,
                "0x" + "11".repeat(32), "0x" + "22".repeat(32));
        String signature = payerSigner.signDigest(
                ChannelCrypto.openAuthorizationDigest(unsigned, tokenDomain));
        Eip3009Credential authorization = new Eip3009Credential(payerSigner.address(), ESCROW,
                additionalDeposit, 0, validBefore.getEpochSecond(), nonce,
                Integer.parseInt(signature.substring(130), 16), signature.substring(0, 66),
                "0x" + signature.substring(66, 130));
        ChannelVoucherCredential credential = new ChannelVoucherCredential("topup", channelId,
                null, 0, null, null, authorization, null, null,
                additionalDeposit, topUpSalt, null, null, null);
        PaymentMandate mandate = new PaymentMandate(null,
                new PaymentMandate.OfferRef(offer.offerId(), "0x" + "55".repeat(32)),
                payerSigner.address(), credential, Instant.now());
        PaymentContext context = new PaymentContext(offer, PaymentOperation.TOP_UP,
                null, null, true);

        PaymentReceipt pending = handler.handle(context, mandate);
        assertThat(pending.status()).isEqualTo(PaymentReceipt.Status.pending);
        assertThat(store.find(channelId)).get()
                .extracting(ChannelStateStore.ChannelState::deposit)
                .isEqualTo(new BigInteger("20"));

        PaymentReceipt terminal = handler.resume(context, mandate, pending);

        assertThat(terminal.status()).isEqualTo(PaymentReceipt.Status.success);
        assertThat(terminal.settledAmount()).isEqualTo("27");
        assertThat(store.find(channelId)).get()
                .extracting(ChannelStateStore.ChannelState::deposit)
                .isEqualTo(new BigInteger("27"));
        assertThat(store.find(channelId)).get()
                .extracting(ChannelStateStore.ChannelState::settledOnChain)
                .isEqualTo(BigInteger.ZERO);
        assertThat(calls).hasValue(2);
    }

    @Test
    void pendingCloseKeepsSubmittedCumulativeWhenSessionProjectionIsStale() throws Exception {
        EvmPrivateKeySigner payerSigner = EvmPrivateKeySigner.ephemeral();
        PrivateKeyChannelPayeeSigner payeeSigner = PrivateKeyChannelPayeeSigner.ephemeral();
        InMemoryChannelStateStore store = new InMemoryChannelStateStore();
        Instant validBefore = Instant.now().plusSeconds(300);
        PaymentOffer offer = channelOffer("pending-close", payeeSigner.address(), validBefore,
                new PaymentOffer.Eip712Domain("Global Dollar", "1", 196, ASSET, null));
        String channelId = "0x" + "ac".repeat(32);
        String voucherSignature = payerSigner.signDigest(ChannelCrypto.voucherDigest(
                channelId, "2", "EVM Payment Channel", "1", 196, ESCROW));
        store.saveIfAbsent(new ChannelStateStore.ChannelState(channelId, offer.offerId(),
                payerSigner.address(), payeeSigner.address(), ASSET, ESCROW, 196,
                payerSigner.address(), new BigInteger("3"), new BigInteger("2"),
                voucherSignature, BigInteger.ZERO, new BigInteger("2"), 2,
                ChannelStateStore.ChannelState.State.OPEN, 0));

        AtomicInteger calls = new AtomicInteger();
        ChannelIntentHandler handler = new ChannelIntentHandler(command -> {
            if (calls.getAndIncrement() == 0) {
                return new GatewayResult(PaymentReceipt.Status.pending, command.mandate().payer(),
                        "2", "0x" + "98".repeat(32), null, null, channelId, "channel",
                        null, null, Map.of());
            }
            return new GatewayResult(PaymentReceipt.Status.success, command.mandate().payer(),
                    "0", "0x" + "98".repeat(32), null, null, channelId, "channel",
                    null, null, Map.of("channelId", channelId, "deposit", "3",
                    "settledOnChain", "0", "sessionStatus", "CLOSING"));
        }, store, payeeSigner);
        ChannelVoucherCredential credential = new ChannelVoucherCredential("close", channelId,
                "2", 2, voucherSignature, null, null, null, null);
        PaymentMandate mandate = new PaymentMandate(null,
                new PaymentMandate.OfferRef(offer.offerId(), HASH), payerSigner.address(),
                credential, Instant.now());
        PaymentContext context = new PaymentContext(offer, PaymentOperation.CLOSE,
                null, null, true);

        PaymentReceipt pending = handler.handle(context, mandate);
        assertThat(store.find(channelId).orElseThrow().state()).isEqualTo(ChannelStateStore.ChannelState.State.CLOSING);
        PaymentReceipt terminal = handler.resume(context, mandate, pending);

        assertThat(pending.status()).isEqualTo(PaymentReceipt.Status.pending);
        assertThat(pending.settledAmount()).isEqualTo("2");
        assertThat(terminal.status()).isEqualTo(PaymentReceipt.Status.success);
        assertThat(terminal.settledAmount()).isEqualTo("2");
        assertThat(store.find(channelId)).get()
                .extracting(ChannelStateStore.ChannelState::settledOnChain,
                        ChannelStateStore.ChannelState::state)
                .containsExactly(new BigInteger("2"),
                        ChannelStateStore.ChannelState.State.CLOSED);
        assertThat(calls).hasValue(2);
    }

    @Test
    void paymentServiceDebitsEveryResourceUseWhenTheSameVoucherIsReplayed() throws Exception {
        EvmPrivateKeySigner payerSigner = EvmPrivateKeySigner.ephemeral();
        PrivateKeyChannelPayeeSigner payeeSigner = PrivateKeyChannelPayeeSigner.ephemeral();
        InMemoryChannelStateStore store = new InMemoryChannelStateStore();
        Instant validBefore = Instant.now().plusSeconds(300);
        PaymentOffer.Eip712Domain tokenDomain = new PaymentOffer.Eip712Domain(
                "Global Dollar", "1", 196, ASSET, null);
        PaymentOffer offer = channelOffer("voucher-replay", payeeSigner.address(),
                validBefore, tokenDomain);
        String channelId = "0x" + "ab".repeat(32);
        store.saveIfAbsent(new ChannelStateStore.ChannelState(channelId, offer.offerId(),
                payerSigner.address(), payeeSigner.address(), ASSET, ESCROW, 196,
                payerSigner.address(), new BigInteger("2"), BigInteger.ZERO, null,
                BigInteger.ZERO, BigInteger.ZERO, 0,
                ChannelStateStore.ChannelState.State.OPEN, 0));
        String voucherSignature = payerSigner.signDigest(ChannelCrypto.voucherDigest(
                channelId, "2", "EVM Payment Channel", "1", 196, ESCROW));
        ChannelVoucherCredential credential = new ChannelVoucherCredential("voucher", channelId,
                "2", 1, voucherSignature, null, null, null, null);
        PaymentMandate mandate = new PaymentMandate(null,
                new PaymentMandate.OfferRef(offer.offerId(), HASH), payerSigner.address(),
                credential, Instant.now());
        ChannelIntentHandler handler = new ChannelIntentHandler(command -> {
            throw new AssertionError("local voucher debit must not call the Facilitator");
        }, store, payeeSigner);
        PaymentService service = new PaymentService(
                new IntentHandlerRegistry(List.of(handler)), ignored -> HASH);
        PaymentContext context = new PaymentContext(offer, PaymentOperation.VOUCHER,
                "1", null, false);

        assertThatThrownBy(() -> service.execute(new PaymentContext(offer,
                PaymentOperation.VOUCHER, "0", null, false), mandate))
                .isInstanceOfSatisfying(PaymentException.class,
                        error -> assertThat(error.code()).isEqualTo("APP_INVALID_AMOUNT"));

        PaymentReceipt first = service.execute(context, mandate);
        PaymentReceipt second = service.execute(context, mandate);

        assertThat(first.status()).isEqualTo(PaymentReceipt.Status.success);
        assertThat(second.status()).isEqualTo(PaymentReceipt.Status.success);
        assertThat(store.find(channelId)).get()
                .extracting(ChannelStateStore.ChannelState::spent,
                        ChannelStateStore.ChannelState::units)
                .containsExactly(new BigInteger("2"), 2L);
    }

    @Test
    void topUpAttemptIdentityUsesTheSignedTopUpSalt() {
        PrivateKeyChannelPayeeSigner payeeSigner = PrivateKeyChannelPayeeSigner.ephemeral();
        ChannelIntentHandler handler = new ChannelIntentHandler(command -> {
            throw new AssertionError("identity lookup must not call the Facilitator");
        }, new InMemoryChannelStateStore(), payeeSigner);
        PaymentOffer offer = channelOffer("topup-identities", payeeSigner.address(),
                Instant.now().plusSeconds(300), new PaymentOffer.Eip712Domain(
                        "Global Dollar", "1", 196, ASSET, null));
        String payer = "0x" + "11".repeat(20);
        String channelId = "0x" + "ab".repeat(32);
        ChannelVoucherCredential first = new ChannelVoucherCredential("topup", channelId,
                null, 0, null, null, null, null, null,
                "1", "0x" + "cd".repeat(32), null, null, null);
        ChannelVoucherCredential second = new ChannelVoucherCredential("topup", channelId,
                null, 0, null, null, null, null, null,
                "1", "0x" + "ef".repeat(32), null, null, null);
        PaymentContext context = new PaymentContext(offer, PaymentOperation.TOP_UP,
                null, null, true);

        String firstId = handler.attemptId(context, new PaymentMandate(null,
                new PaymentMandate.OfferRef(offer.offerId(), HASH), payer, first,
                Instant.now())).orElseThrow();
        String firstReplayId = handler.attemptId(context, new PaymentMandate(null,
                new PaymentMandate.OfferRef(offer.offerId(), HASH), payer, first,
                Instant.now())).orElseThrow();
        String secondId = handler.attemptId(context, new PaymentMandate(null,
                new PaymentMandate.OfferRef(offer.offerId(), HASH), payer, second,
                Instant.now())).orElseThrow();

        assertThat(firstReplayId).isEqualTo(firstId);
        assertThat(secondId).isNotEqualTo(firstId);
    }

    private static PaymentOffer channelOffer(String offerId, String payee, Instant validBefore,
                                             PaymentOffer.Eip712Domain tokenDomain) {
        return new PaymentOffer(null, offerId, "eip155:196", ASSET, payee,
                new ChannelIntent(ESCROW, "20", "1", null, 3600, 300L, true,
                        "pending test"), PaymentOffer.Mode.persistent, null,
                new PaymentOffer.FacilitatorRef(payee, null, null,
                        List.of(ChannelVoucherCredential.KIND)), validBefore, null,
                new PaymentOffer.SigningHint(List.of(ChannelVoucherCredential.KIND), tokenDomain,
                        new PaymentOffer.Eip712Domain("EVM Payment Channel", "1", 196,
                                ESCROW, null), null, null));
    }

    @Test void concurrentVoucherCannotIncreaseSpentPastTheClosingSnapshot() {
        var payer = EvmPrivateKeySigner.ephemeral(); var payee = PrivateKeyChannelPayeeSigner.ephemeral();
        var delegate = new InMemoryChannelStateStore(); var channelId = "0x" + "bc".repeat(32);
        var offer = channelOffer("close-race", payee.address(), Instant.now().plusSeconds(300),
                new PaymentOffer.Eip712Domain("Global Dollar", "1", 196, ASSET, null));
        String first = payer.signDigest(ChannelCrypto.voucherDigest(channelId, "1", "EVM Payment Channel", "1", 196, ESCROW));
        String second = payer.signDigest(ChannelCrypto.voucherDigest(channelId, "2", "EVM Payment Channel", "1", 196, ESCROW));
        delegate.saveIfAbsent(new ChannelStateStore.ChannelState(channelId, offer.offerId(), payer.address(), payee.address(),
                ASSET, ESCROW, 196, payer.address(), new BigInteger("3"), BigInteger.ONE, first,
                BigInteger.ZERO, BigInteger.ONE, 1, ChannelStateStore.ChannelState.State.OPEN, 0));
        var injected = new java.util.concurrent.atomic.AtomicBoolean();
        ChannelStateStore store = new ChannelStateStore() {
            public java.util.Optional<ChannelState> find(String id) { return delegate.find(id); }
            public boolean saveIfAbsent(ChannelState state) { return delegate.saveIfAbsent(state); }
            public boolean replace(String id, long version, ChannelState next) {
                if (next.state() == ChannelState.State.CLOSING && injected.compareAndSet(false, true)) {
                    var current = delegate.find(id).orElseThrow();
                    delegate.replace(id, current.version(), new ChannelState(id, current.offerId(), current.payer(), current.payee(),
                            current.token(), current.escrow(), current.chainId(), current.authorizedSigner(), current.deposit(),
                            new BigInteger("2"), second, current.settledOnChain(), new BigInteger("2"), 2, ChannelState.State.OPEN, current.version()));
                    return false;
                }
                return delegate.replace(id, version, next);
            }
        };
        var submissions = new AtomicInteger();
        var handler = new ChannelIntentHandler(command -> { submissions.incrementAndGet(); throw new AssertionError("must not broadcast"); }, store, payee);
        var credential = new ChannelVoucherCredential("close", channelId, "1", 0, first, null, null, null, null);
        var mandate = new PaymentMandate(null, new PaymentMandate.OfferRef(offer.offerId(), HASH), payer.address(), credential, Instant.now());
        assertThatThrownBy(() -> handler.handle(new PaymentContext(offer, PaymentOperation.CLOSE, null, null, true), mandate))
                .isInstanceOf(PaymentException.class).hasMessageContaining("outside the channel balance");
        assertThat(submissions).hasValue(0); assertThat(store.find(channelId).orElseThrow().spent()).isEqualTo(new BigInteger("2"));
        assertThat(store.find(channelId).orElseThrow().state()).isEqualTo(ChannelStateStore.ChannelState.State.OPEN);
    }

    @Test void pendingCloseBlocksConsumptionAndOldOpenStatusCannotReopenIt() throws Exception {
        var payer = EvmPrivateKeySigner.ephemeral(); var payee = PrivateKeyChannelPayeeSigner.ephemeral();
        var store = new InMemoryChannelStateStore(); var channelId = "0x" + "bd".repeat(32);
        var offer = channelOffer("close-freeze", payee.address(), Instant.now().plusSeconds(300),
                new PaymentOffer.Eip712Domain("Global Dollar", "1", 196, ASSET, null));
        var signature = payer.signDigest(ChannelCrypto.voucherDigest(channelId, "2", "EVM Payment Channel", "1", 196, ESCROW));
        store.saveIfAbsent(new ChannelStateStore.ChannelState(channelId, offer.offerId(), payer.address(), payee.address(), ASSET, ESCROW,
                196, payer.address(), new BigInteger("3"), new BigInteger("2"), signature, BigInteger.ZERO, BigInteger.ONE, 1,
                ChannelStateStore.ChannelState.State.OPEN, 0));
        var closeConfirmed = new java.util.concurrent.atomic.AtomicBoolean();
        var handler = new ChannelIntentHandler(command -> new GatewayResult(command.operation() == PaymentOperation.CLOSE ?
                PaymentReceipt.Status.pending : PaymentReceipt.Status.success, payer.address(), "2",
                command.operation() == PaymentOperation.CLOSE || closeConfirmed.get() ? HASH : "0x" + "aa".repeat(32),
                null, null, channelId, "channel", null, null,
                Map.of("channelId", channelId, "deposit", "2", "settledOnChain", "0", "sessionStatus", "OPEN")), store, payee);
        var closeCredential = new ChannelVoucherCredential("close", channelId, "2", 0, signature, null, null, null, null);
        var mandate = new PaymentMandate(null, new PaymentMandate.OfferRef(offer.offerId(), HASH), payer.address(), closeCredential, Instant.now());
        var pending = handler.handle(new PaymentContext(offer, PaymentOperation.CLOSE, null, null, true), mandate);
        handler.status(offer, channelId);
        assertThat(store.find(channelId).orElseThrow().state()).isEqualTo(ChannelStateStore.ChannelState.State.CLOSING);
        assertThat(store.find(channelId).orElseThrow().deposit()).isEqualTo(new BigInteger("3"));
        var voucher = new ChannelVoucherCredential("voucher", channelId, "2", 0, signature, null, null, null, null);
        var voucherMandate = new PaymentMandate(null, mandate.offerRef(), payer.address(), voucher, Instant.now());
        assertThatThrownBy(() -> handler.handle(new PaymentContext(offer, PaymentOperation.VOUCHER, "1", null, false), voucherMandate)).isInstanceOf(PaymentException.class);
        closeConfirmed.set(true);
        var terminal = handler.resume(new PaymentContext(offer, PaymentOperation.CLOSE, null, null, false), mandate, pending);
        assertThat(terminal.status()).isEqualTo(PaymentReceipt.Status.success);
        assertThat(store.find(channelId).orElseThrow().state()).isEqualTo(ChannelStateStore.ChannelState.State.CLOSED);
    }
}

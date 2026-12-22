package com.okx.app.crypto;

import com.okx.app.protocol.PaymentMandate;
import com.okx.app.protocol.PaymentOffer;
import com.okx.app.protocol.credential.Eip3009Credential;
import com.okx.app.protocol.credential.PaymentCredential;
import com.okx.app.protocol.credential.Permit2Credential;
import com.okx.app.protocol.intent.ExactIntent;
import com.okx.app.protocol.intent.MeteredIntent;
import org.web3j.crypto.ECKeyPair;
import org.web3j.crypto.Hash;
import org.web3j.crypto.Keys;
import org.web3j.crypto.Sign;
import org.web3j.utils.Numeric;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;

/** Local EOA signer for exact and metered demo flows, and for Seller-signed refunds. */
public final class EvmPaymentSigner {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final byte[] DOMAIN_TYPEHASH = Hash.sha3(
            "EIP712Domain(string name,string version,uint256 chainId,address verifyingContract)"
                    .getBytes(StandardCharsets.UTF_8));
    private static final byte[] TRANSFER_TYPEHASH = Hash.sha3(
            "TransferWithAuthorization(address from,address to,uint256 value,uint256 validAfter,uint256 validBefore,bytes32 nonce)"
                    .getBytes(StandardCharsets.UTF_8));

    private final ECKeyPair keyPair;
    private final String address;

    public EvmPaymentSigner(String privateKeyHex) {
        if (privateKeyHex == null || privateKeyHex.isBlank()) {
            throw new IllegalArgumentException("private key must not be blank");
        }
        String clean = Numeric.cleanHexPrefix(privateKeyHex);
        this.keyPair = ECKeyPair.create(new BigInteger(clean, 16));
        this.address = Keys.toChecksumAddress("0x" + Keys.getAddress(keyPair));
    }

    private EvmPaymentSigner(ECKeyPair keyPair) {
        this.keyPair = keyPair;
        this.address = Keys.toChecksumAddress("0x" + Keys.getAddress(keyPair));
    }

    /** Creates an ephemeral signer for mock-mode demos, mirroring EvmPrivateKeySigner.ephemeral(). */
    public static EvmPaymentSigner ephemeral() {
        try {
            return new EvmPaymentSigner(Keys.createEcKeyPair());
        } catch (Exception e) {
            throw new IllegalStateException("could not create ephemeral EVM signer", e);
        }
    }

    public String address() {
        return address;
    }

    public PaymentMandate signEip3009(PaymentOffer offer, String offerHash) {
        if (!(offer.intent() instanceof ExactIntent intent)) {
            throw new IllegalArgumentException("EIP-3009 local signer requires ExactIntent");
        }
        PaymentOffer.Eip712Domain domain = offer.signingHint().eip712Domain();
        if (domain == null) throw new IllegalArgumentException("offer signingHint.eip712Domain is required");
        long now = Instant.now().getEpochSecond();
        long validAfter = Math.max(0, now - 5);
        long validBefore = offer.validBefore().getEpochSecond();
        byte[] nonceBytes = new byte[32];
        RANDOM.nextBytes(nonceBytes);
        String nonce = Numeric.toHexString(nonceBytes);

        byte[] domainSeparator = Hash.sha3(concat(DOMAIN_TYPEHASH,
                Hash.sha3(domain.name().getBytes(StandardCharsets.UTF_8)),
                Hash.sha3(domain.version().getBytes(StandardCharsets.UTF_8)),
                uint(BigInteger.valueOf(domain.chainId())), address(domain.verifyingContract())));
        byte[] structHash = Hash.sha3(concat(TRANSFER_TYPEHASH,
                address(address), address(offer.payee()), uint(intent.amount()),
                uint(BigInteger.valueOf(validAfter)), uint(BigInteger.valueOf(validBefore)),
                Numeric.hexStringToByteArray(nonce)));
        Sign.SignatureData signature = Sign.signMessage(
                Hash.sha3(concat(new byte[]{0x19, 0x01}, domainSeparator, structHash)),
                keyPair, false);

        Eip3009Credential credential = new Eip3009Credential(
                address, offer.payee(), intent.amount(), validAfter, validBefore, nonce,
                signature.getV()[0] & 0xff,
                Numeric.toHexString(signature.getR()), Numeric.toHexString(signature.getS()));
        return mandate(offer, offerHash, credential);
    }

    /**
     * Signs a Seller-initiated EIP-3009 refund authorization: {@code from} is this signer's own
     * address, {@code to} is the original payer being refunded. Unlike {@link #signEip3009}, the
     * EIP-712 domain is NOT read from an Offer's signingHint (a refund has no Offer/challenge
     * round-trip) — the caller supplies {@code tokenName}/{@code tokenVersion} directly, matching
     * the same non-on-chain-verified domain pattern TS's own refund signer uses.
     */
    public Eip3009Credential signRefundAuthorization(String tokenName, String tokenVersion,
                                                      long chainId, String token, String to,
                                                      String value, long validForSec) {
        long now = Instant.now().getEpochSecond();
        long validAfter = Math.max(0, now - 5);
        long validBefore = now + validForSec;
        byte[] nonceBytes = new byte[32];
        RANDOM.nextBytes(nonceBytes);
        String nonce = Numeric.toHexString(nonceBytes);

        byte[] domainSeparator = Hash.sha3(concat(DOMAIN_TYPEHASH,
                Hash.sha3(tokenName.getBytes(StandardCharsets.UTF_8)),
                Hash.sha3(tokenVersion.getBytes(StandardCharsets.UTF_8)),
                uint(BigInteger.valueOf(chainId)), address(token)));
        byte[] structHash = Hash.sha3(concat(TRANSFER_TYPEHASH,
                address(address), address(to), uint(value),
                uint(BigInteger.valueOf(validAfter)), uint(BigInteger.valueOf(validBefore)),
                Numeric.hexStringToByteArray(nonce)));
        Sign.SignatureData signature = Sign.signMessage(
                Hash.sha3(concat(new byte[]{0x19, 0x01}, domainSeparator, structHash)),
                keyPair, false);

        return new Eip3009Credential(address, to, value, validAfter, validBefore, nonce,
                signature.getV()[0] & 0xff,
                Numeric.toHexString(signature.getR()), Numeric.toHexString(signature.getS()));
    }

    public PaymentMandate signPermit2(PaymentOffer offer, String offerHash) {
        String amount;
        boolean metered;
        if (offer.intent() instanceof ExactIntent exact) {
            amount = exact.amount();
            metered = false;
        } else if (offer.intent() instanceof MeteredIntent usage) {
            amount = usage.ceiling();
            metered = true;
        } else {
            throw new IllegalArgumentException("Permit2 local signer supports exact or metered only");
        }
        long chainId = extractChainId(offer.network());
        long deadline = offer.validBefore().getEpochSecond() + Permit2Support.DEADLINE_BUFFER_SECONDS;
        byte[] nonceBytes = new byte[32];
        RANDOM.nextBytes(nonceBytes);
        String nonce = new BigInteger(1, nonceBytes).toString();
        String facilitator = offer.facilitator() == null ? null : offer.facilitator().address();
        String permit2Address = offer.signingHint().permit2Address();
        String spender = offer.signingHint().permit2Spender();
        if (permit2Address == null || permit2Address.isBlank()
                || spender == null || spender.isBlank()) {
            throw new IllegalArgumentException(
                    "Permit2 offer requires runtime permit2Address and permit2Spender");
        }
        if (metered && (facilitator == null || facilitator.isBlank())) {
            throw new IllegalArgumentException("metered offer requires facilitator address");
        }
        byte[] digest = metered
                ? Permit2Support.meteredDigest(chainId, permit2Address, spender,
                    offer.asset(), amount, nonce,
                    Long.toString(deadline), offer.payee(), facilitator, "0")
                : Permit2Support.exactDigest(chainId, permit2Address, spender,
                    offer.asset(), amount, nonce,
                    Long.toString(deadline), offer.payee(), "0");
        String signature = packed(Sign.signMessage(digest, keyPair, false));
        Permit2Credential credential = new Permit2Credential(
                permit2Address,
                new Permit2Credential.Permitted(offer.asset(), amount),
                spender, nonce, deadline, signature,
                new Permit2Credential.Witness(offer.payee(), facilitator, 0));
        return mandate(offer, offerHash, credential);
    }

    private PaymentMandate mandate(PaymentOffer offer, String offerHash,
                                    PaymentCredential credential) {
        return new PaymentMandate(null,
                new PaymentMandate.OfferRef(offer.offerId(), offerHash),
                address, credential, Instant.now());
    }

    private static long extractChainId(String network) {
        if (network == null || !network.startsWith("eip155:")) {
            throw new IllegalArgumentException("network must be eip155:<chainId>");
        }
        return Long.parseLong(network.substring("eip155:".length()));
    }

    private static String packed(Sign.SignatureData signature) {
        return Numeric.toHexString(concat(signature.getR(), signature.getS(), signature.getV()));
    }

    private static byte[] address(String value) {
        return Numeric.toBytesPadded(Numeric.toBigInt(value), 32);
    }

    private static byte[] uint(String value) {
        return uint(new BigInteger(value));
    }

    private static byte[] uint(BigInteger value) {
        return Numeric.toBytesPadded(value, 32);
    }

    private static byte[] concat(byte[]... values) {
        int length = 0;
        for (byte[] value : values) length += value.length;
        byte[] result = new byte[length];
        int offset = 0;
        for (byte[] value : values) {
            System.arraycopy(value, 0, result, offset, value.length);
            offset += value.length;
        }
        return result;
    }
}

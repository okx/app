package com.okx.app.crypto;

import com.okx.app.protocol.PaymentOffer;
import com.okx.app.protocol.credential.Eip3009Credential;
import org.web3j.abi.FunctionEncoder;
import org.web3j.abi.datatypes.Address;
import org.web3j.abi.datatypes.DynamicArray;
import org.web3j.abi.datatypes.Type;
import org.web3j.abi.datatypes.generated.Bytes32;
import org.web3j.abi.datatypes.generated.Uint16;
import org.web3j.abi.datatypes.generated.Uint128;
import org.web3j.crypto.Hash;
import org.web3j.utils.Numeric;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.List;

public final class ChannelCrypto {
    private static final byte[] DOMAIN_TYPEHASH = hash(
            "EIP712Domain(string name,string version,uint256 chainId,address verifyingContract)");
    private static final byte[] VOUCHER_TYPEHASH = hash(
            "Voucher(bytes32 channelId,uint128 cumulativeAmount)");
    private static final byte[] SETTLE_AUTHORIZATION_TYPEHASH = hash(
            "SettleAuthorization(bytes32 channelId,uint128 cumulativeAmount,uint256 nonce,uint256 deadline)");
    private static final byte[] CLOSE_AUTHORIZATION_TYPEHASH = hash(
            "CloseAuthorization(bytes32 channelId,uint128 cumulativeAmount,uint256 nonce,uint256 deadline)");
    private static final byte[] RECEIVE_AUTHORIZATION_TYPEHASH = hash(
            "ReceiveWithAuthorization(address from,address to,uint256 value,uint256 validAfter,uint256 validBefore,bytes32 nonce)");

    private ChannelCrypto() {}

    public static String channelId(String payer, String payee, String token, String salt,
                                   String authorizedSigner, String escrow, long chainId) {
        return Numeric.toHexString(Hash.sha3(concat(address(payer), address(payee), address(token),
                bytes32(salt), address(authorizedSigner), address(escrow),
                uint(BigInteger.valueOf(chainId)))));
    }

    /** Mirrors escrow.computeOpenAuthorizationNonce with empty split arrays. */
    public static String openAuthorizationNonce(String payer, String payee, String token,
                                                String salt, String authorizedSigner) {
        List<Type> values = List.of(
                new Address(payer), new Address(payee), new Address(token),
                new Bytes32(bytes32(salt)), new Address(authorizedSigner),
                new DynamicArray<>(Address.class, List.of()),
                new DynamicArray<>(Uint16.class, List.of()));
        byte[] encoded = Numeric.hexStringToByteArray(FunctionEncoder.encodeConstructor(values));
        return Numeric.toHexString(Hash.sha3(encoded));
    }

    /** Mirrors escrow.computeTopUpAuthorizationNonce. */
    public static String topUpAuthorizationNonce(String channelId, String additionalDeposit,
                                                 String payer, String topUpSalt) {
        List<Type> values = List.of(
                new Bytes32(bytes32(channelId)),
                new Uint128(new BigInteger(additionalDeposit)),
                new Address(payer),
                new Bytes32(bytes32(topUpSalt)));
        byte[] encoded = Numeric.hexStringToByteArray(FunctionEncoder.encodeConstructor(values));
        return Numeric.toHexString(Hash.sha3(encoded));
    }

    public static byte[] voucherDigest(String channelId, String cumulativeAmount,
                                       String domainName, String domainVersion,
                                       long chainId, String escrow) {
        byte[] domain = Hash.sha3(concat(DOMAIN_TYPEHASH, hash(domainName), hash(domainVersion),
                uint(BigInteger.valueOf(chainId)), address(escrow)));
        byte[] voucher = Hash.sha3(concat(VOUCHER_TYPEHASH, bytes32(channelId),
                uint(new BigInteger(cumulativeAmount))));
        return Hash.sha3(concat(new byte[]{0x19, 0x01}, domain, voucher));
    }

    public static byte[] settleAuthorizationDigest(String channelId, String cumulativeAmount,
                                                   String nonce, String deadline,
                                                   PaymentOffer.Eip712Domain domain) {
        return managementAuthorizationDigest(SETTLE_AUTHORIZATION_TYPEHASH, channelId,
                cumulativeAmount, nonce, deadline, domain);
    }

    public static byte[] closeAuthorizationDigest(String channelId, String cumulativeAmount,
                                                  String nonce, String deadline,
                                                  PaymentOffer.Eip712Domain domain) {
        return managementAuthorizationDigest(CLOSE_AUTHORIZATION_TYPEHASH, channelId,
                cumulativeAmount, nonce, deadline, domain);
    }

    public static byte[] openAuthorizationDigest(Eip3009Credential authorization,
                                                  PaymentOffer.Eip712Domain domain) {
        return Numeric.hexStringToByteArray(openAuthorizationDiagnostics(
                authorization.from(), authorization.to(), authorization.value(),
                authorization.validAfter(), authorization.validBefore(), authorization.nonce(),
                domain).eip712Digest());
    }

    /**
     * Non-sensitive hashes used to compare wallet and Facilitator EIP-3009 encoding.
     * The digest is exactly the value accepted by {@link #openAuthorizationDigest}.
     */
    public static OpenAuthorizationDiagnostics openAuthorizationDiagnostics(
            String from, String to, String value, long validAfter, long validBefore, String nonce,
            PaymentOffer.Eip712Domain domain) {
        byte[] domainSeparator = Hash.sha3(concat(DOMAIN_TYPEHASH,
                hash(domain.name()), hash(domain.version()),
                uint(BigInteger.valueOf(domain.chainId())), address(domain.verifyingContract())));
        byte[] structHash = Hash.sha3(concat(RECEIVE_AUTHORIZATION_TYPEHASH,
                address(from), address(to), uint(new BigInteger(value)),
                uint(BigInteger.valueOf(validAfter)), uint(BigInteger.valueOf(validBefore)),
                bytes32(nonce)));
        byte[] digest = Hash.sha3(concat(new byte[]{0x19, 0x01}, domainSeparator, structHash));
        return new OpenAuthorizationDiagnostics(
                Numeric.toHexString(domainSeparator),
                Numeric.toHexString(RECEIVE_AUTHORIZATION_TYPEHASH),
                Numeric.toHexString(structHash),
                Numeric.toHexString(digest));
    }

    public static void verifyVoucher(byte[] digest, String signatureHex, String expectedSigner) {
        EvmSignatureVerifier.verify(digest, signatureHex, expectedSigner);
    }

    private static byte[] managementAuthorizationDigest(byte[] typeHash, String channelId,
                                                        String cumulativeAmount, String nonce,
                                                        String deadline,
                                                        PaymentOffer.Eip712Domain domain) {
        byte[] domainSeparator = Hash.sha3(concat(DOMAIN_TYPEHASH,
                hash(domain.name()), hash(domain.version()),
                uint(BigInteger.valueOf(domain.chainId())), address(domain.verifyingContract())));
        byte[] structHash = Hash.sha3(concat(typeHash, bytes32(channelId),
                uint(new BigInteger(cumulativeAmount)), uint(new BigInteger(nonce)),
                uint(new BigInteger(deadline))));
        return Hash.sha3(concat(new byte[]{0x19, 0x01}, domainSeparator, structHash));
    }

    private static byte[] hash(String value) { return Hash.sha3(value.getBytes(StandardCharsets.UTF_8)); }
    private static byte[] address(String value) { return Numeric.toBytesPadded(Numeric.toBigInt(value), 32); }
    private static byte[] uint(BigInteger value) { return Numeric.toBytesPadded(value, 32); }
    private static byte[] bytes32(String value) {
        byte[] raw = Numeric.hexStringToByteArray(value);
        if (raw.length != 32) throw new IllegalArgumentException("value must be bytes32");
        return raw;
    }
    private static byte[] concat(byte[]... values) {
        int length = 0; for (byte[] value : values) length += value.length;
        byte[] result = new byte[length]; int offset = 0;
        for (byte[] value : values) { System.arraycopy(value, 0, result, offset, value.length); offset += value.length; }
        return result;
    }

    public record OpenAuthorizationDiagnostics(
            String domainSeparator,
            String authorizationTypeHash,
            String authorizationStructHash,
            String eip712Digest) {}
}

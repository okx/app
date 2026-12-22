package com.okx.app.crypto;

import org.web3j.crypto.Hash;
import org.web3j.utils.Numeric;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;

public final class Permit2Support {
    public static final String PERMIT2_ADDRESS =
            "0x000000000022D473030F116dDEE9F6B43aC78BA3";
    public static final String EXACT_SPENDER =
            "0x402085c248EeA27D92E8b30b2C58ed07f9E20001";
    public static final String METERED_SPENDER =
            "0x4020e7393B728A3939659E5732F87fdd8e680002";
    public static final int DEADLINE_BUFFER_SECONDS = 6;

    private static final String TOKEN_PERMISSIONS_TYPE =
            "TokenPermissions(address token,uint256 amount)";
    private static final String EXACT_WITNESS_TYPE =
            "Witness(address to,uint256 validAfter)";
    private static final String METERED_WITNESS_TYPE =
            "Witness(address to,address facilitator,uint256 validAfter)";
    private static final byte[] DOMAIN_TYPEHASH = hash(
            "EIP712Domain(string name,uint256 chainId,address verifyingContract)");
    private static final byte[] TOKEN_TYPEHASH = hash(TOKEN_PERMISSIONS_TYPE);
    private static final byte[] EXACT_WITNESS_TYPEHASH = hash(EXACT_WITNESS_TYPE);
    private static final byte[] METERED_WITNESS_TYPEHASH = hash(METERED_WITNESS_TYPE);
    private static final byte[] EXACT_TRANSFER_TYPEHASH = hash(
            "PermitWitnessTransferFrom(TokenPermissions permitted,address spender,uint256 nonce,uint256 deadline,Witness witness)"
                    + TOKEN_PERMISSIONS_TYPE + EXACT_WITNESS_TYPE);
    private static final byte[] METERED_TRANSFER_TYPEHASH = hash(
            "PermitWitnessTransferFrom(TokenPermissions permitted,address spender,uint256 nonce,uint256 deadline,Witness witness)"
                    + TOKEN_PERMISSIONS_TYPE + METERED_WITNESS_TYPE);

    private Permit2Support() {}

    public static byte[] domainSeparator(long chainId, String permit2Address) {
        return Hash.sha3(concat(DOMAIN_TYPEHASH, hash("Permit2"),
                uint(BigInteger.valueOf(chainId)), address(permit2Address)));
    }

    public static byte[] exactDigest(long chainId, String permit2Address, String spender,
                                     String token, String amount,
                                     String nonce, String deadline, String to,
                                     String validAfter) {
        byte[] witness = Hash.sha3(concat(EXACT_WITNESS_TYPEHASH,
                address(to), uint(validAfter)));
        return digest(domainSeparator(chainId, permit2Address), transferHash(EXACT_TRANSFER_TYPEHASH,
                token, amount, spender, nonce, deadline, witness));
    }

    public static byte[] meteredDigest(long chainId, String permit2Address, String spender,
                                       String token, String ceiling,
                                       String nonce, String deadline, String to,
                                       String facilitator, String validAfter) {
        byte[] witness = Hash.sha3(concat(METERED_WITNESS_TYPEHASH,
                address(to), address(facilitator), uint(validAfter)));
        return digest(domainSeparator(chainId, permit2Address), transferHash(METERED_TRANSFER_TYPEHASH,
                token, ceiling, spender, nonce, deadline, witness));
    }

    private static byte[] transferHash(byte[] typeHash, String token, String amount,
                                       String spender, String nonce, String deadline,
                                       byte[] witnessHash) {
        byte[] permissions = Hash.sha3(concat(TOKEN_TYPEHASH, address(token), uint(amount)));
        return Hash.sha3(concat(typeHash, permissions, address(spender),
                uint(nonce), uint(deadline), witnessHash));
    }

    private static byte[] digest(byte[] domain, byte[] structHash) {
        return Hash.sha3(concat(new byte[]{0x19, 0x01}, domain, structHash));
    }

    private static byte[] hash(String value) {
        return Hash.sha3(value.getBytes(StandardCharsets.UTF_8));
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

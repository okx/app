package com.okx.app.crypto;

import com.okx.app.protocol.credential.SubscriptionCredential;
import org.web3j.crypto.Hash;
import org.web3j.utils.Numeric;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;

public final class SubscriptionCrypto {
    public static final String TERMS_TYPE =
            "SubscriptionTerms(address payer,address merchant,address facilitator,address token,"
                    + "uint160 amountPerPeriod,uint64 periodSec,uint32 maxPeriods,uint64 startAt,"
                    + "uint32 initialChargePeriods,uint160 initialChargeAmount,uint64 termsDeadline,"
                    + "bytes32 permitHash,bytes32 salt,uint8 planTier,bytes32 changeFromSubId,"
                    + "uint8 changeEffectiveAt,uint8 periodMode)";
    private static final byte[] TERMS_TYPEHASH = hash(TERMS_TYPE);
    public static final String PERMIT_SINGLE_TYPE =
            "PermitSingle(PermitDetails details,address spender,uint256 sigDeadline)"
                    + "PermitDetails(address token,uint160 amount,uint48 expiration,uint48 nonce)";
    private static final String PERMIT_DETAILS_TYPE =
            "PermitDetails(address token,uint160 amount,uint48 expiration,uint48 nonce)";
    private static final byte[] PERMIT_SINGLE_TYPEHASH = hash(PERMIT_SINGLE_TYPE);
    private static final byte[] PERMIT_DETAILS_TYPEHASH = hash(PERMIT_DETAILS_TYPE);
    private static final byte[] DOMAIN_TYPEHASH = hash(
            "EIP712Domain(string name,string version,uint256 chainId,address verifyingContract)");
    private static final byte[] PERMIT_DOMAIN_TYPEHASH = hash(
            "EIP712Domain(string name,uint256 chainId,address verifyingContract)");

    private SubscriptionCrypto() {}

    public static byte[] termsDigest(SubscriptionCredential.SubscriptionTerms terms,
                                     long chainId, String verifyingContract) {
        byte[] domain = Hash.sha3(concat(DOMAIN_TYPEHASH, hash("A2APaySubscription"), hash("1"),
                uint(BigInteger.valueOf(chainId)), address(verifyingContract)));
        byte[] structHash = Hash.sha3(concat(
                TERMS_TYPEHASH,
                address(terms.payer()), address(terms.merchant()), address(terms.facilitator()),
                address(terms.token()), uint(terms.amountPerPeriod()),
                uint(BigInteger.valueOf(terms.periodSec())),
                uint(BigInteger.valueOf(terms.maxPeriods())),
                uint(BigInteger.valueOf(terms.startAt())),
                uint(BigInteger.valueOf(terms.initialChargePeriods())),
                uint(terms.initialChargeAmount()),
                uint(BigInteger.valueOf(terms.termsDeadline())),
                bytes32(terms.permitHash()), bytes32(terms.salt()),
                uint(BigInteger.valueOf(terms.planTier())), bytes32(terms.changeFromSubId()),
                uint(BigInteger.valueOf(terms.changeEffectiveAt())),
                uint(BigInteger.valueOf(terms.periodMode()))));
        return Hash.sha3(concat(new byte[]{0x19, 0x01}, domain, structHash));
    }

    public static byte[] accessProofDigest(String subId, String payer, long timestamp) {
        byte[] packed = concat(bytes32(subId), Numeric.hexStringToByteArray(payer),
                uint(BigInteger.valueOf(timestamp)));
        byte[] inner = Hash.sha3(packed);
        return Hash.sha3(concat(new byte[]{0x19},
                "Ethereum Signed Message:\n32".getBytes(StandardCharsets.UTF_8), inner));
    }

    /** PermitSingle struct hash stored in SubscriptionTerms.permitHash. */
    public static byte[] permitHash(SubscriptionCredential.PermitSingle permit) {
        byte[] detailsHash = Hash.sha3(concat(PERMIT_DETAILS_TYPEHASH,
                address(permit.details().token()), uint(permit.details().amount()),
                uint(BigInteger.valueOf(permit.details().expiration())),
                uint(BigInteger.valueOf(permit.details().nonce()))));
        return Hash.sha3(concat(PERMIT_SINGLE_TYPEHASH, detailsHash,
                address(permit.spender()), uint(permit.sigDeadline())));
    }

    /** Full Permit2 EIP-712 digest signed by the allowance owner. */
    public static byte[] permitDigest(SubscriptionCredential.PermitSingle permit,
                                      long chainId, String permit2Contract) {
        byte[] domain = Hash.sha3(concat(PERMIT_DOMAIN_TYPEHASH, hash("Permit2"),
                uint(BigInteger.valueOf(chainId)), address(permit2Contract)));
        return Hash.sha3(concat(new byte[]{0x19, 0x01}, domain, permitHash(permit)));
    }

    private static byte[] hash(String value) { return Hash.sha3(value.getBytes(StandardCharsets.UTF_8)); }
    private static byte[] address(String value) { return Numeric.toBytesPadded(Numeric.toBigInt(value), 32); }
    private static byte[] uint(String value) { return uint(new BigInteger(value)); }
    private static byte[] uint(BigInteger value) { return Numeric.toBytesPadded(value, 32); }
    private static byte[] bytes32(String value) {
        if (value == null || value.isBlank()) return new byte[32];
        byte[] raw = Numeric.hexStringToByteArray(value);
        if (raw.length != 32) throw new IllegalArgumentException("bytes32 value must be 32 bytes");
        return raw;
    }
    private static byte[] concat(byte[]... values) {
        int length = 0; for (byte[] value : values) length += value.length;
        byte[] result = new byte[length]; int offset = 0;
        for (byte[] value : values) { System.arraycopy(value, 0, result, offset, value.length); offset += value.length; }
        return result;
    }
}

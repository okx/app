package com.okx.app.crypto;

import org.web3j.crypto.Keys;
import org.web3j.crypto.Sign;
import org.web3j.utils.Numeric;

import java.math.BigInteger;
import java.security.SignatureException;
import java.util.Arrays;

/** Shared strict EOA signature recovery for APP EIP-712 credentials. */
public final class EvmSignatureVerifier {
    private static final BigInteger HALF_CURVE_ORDER = new BigInteger(
            "7fffffffffffffffffffffffffffffff5d576e7357a4501ddfe92f46681b20a0", 16);

    private EvmSignatureVerifier() {}

    public static void verify(byte[] digest, String signatureHex, String expectedSigner) {
        verify(digest, signatureHex, expectedSigner, false);
    }

    /** Verify an EIP-191 personal-sign signature over the supplied raw message bytes. */
    public static void verifyPersonalMessage(byte[] message, String signatureHex,
                                             String expectedSigner) {
        verify(message, signatureHex, expectedSigner, true);
    }

    private static void verify(byte[] digest, String signatureHex, String expectedSigner,
                               boolean personalMessage) {
        byte[] signature = Numeric.hexStringToByteArray(signatureHex);
        if (signature.length != 65) throw new IllegalArgumentException("signature must be 65 bytes");
        byte[] r = Arrays.copyOfRange(signature, 0, 32);
        byte[] s = Arrays.copyOfRange(signature, 32, 64);
        byte v = signature[64];
        // Personal-sign clients may encode the recovery id as 0/1. Keep the
        // existing EIP-712 credential rules unchanged and never map v=2..26.
        if (personalMessage && (v == 0 || v == 1)) v += 27;
        if (v != 27 && v != 28) throw new IllegalArgumentException("signature v must be 27 or 28");
        if (new BigInteger(1, s).compareTo(HALF_CURVE_ORDER) > 0) {
            throw new IllegalArgumentException("high-s signature rejected");
        }
        try {
            Sign.SignatureData signatureData = new Sign.SignatureData(v, r, s);
            BigInteger key = personalMessage
                    ? Sign.signedPrefixedMessageToKey(digest, signatureData)
                    : Sign.signedMessageHashToKey(digest, signatureData);
            String recovered = "0x" + Keys.getAddress(key);
            if (!Numeric.cleanHexPrefix(recovered)
                    .equalsIgnoreCase(Numeric.cleanHexPrefix(expectedSigner))) {
                throw new IllegalArgumentException("signature signer does not match expected signer");
            }
        } catch (SignatureException e) {
            throw new IllegalArgumentException("unable to recover signature signer", e);
        }
    }
}

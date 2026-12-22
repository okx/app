package com.okx.app.crypto;

import org.web3j.crypto.ECKeyPair;
import org.web3j.crypto.Keys;
import org.web3j.crypto.Sign;
import org.web3j.utils.Numeric;

import java.math.BigInteger;

/** Minimal secp256k1 digest signer for local development key custody. */
public final class EvmPrivateKeySigner {
    private final ECKeyPair keyPair;
    private final String address;

    public EvmPrivateKeySigner(String privateKeyHex) {
        if (privateKeyHex == null || privateKeyHex.isBlank()) {
            throw new IllegalArgumentException("private key must not be blank");
        }
        this.keyPair = ECKeyPair.create(new BigInteger(Numeric.cleanHexPrefix(privateKeyHex), 16));
        this.address = "0x" + Keys.getAddress(keyPair);
    }

    private EvmPrivateKeySigner(ECKeyPair keyPair) {
        this.keyPair = keyPair;
        this.address = "0x" + Keys.getAddress(keyPair);
    }

    /** Creates an ephemeral signer using web3j's secure key generator. */
    public static EvmPrivateKeySigner ephemeral() {
        try {
            return new EvmPrivateKeySigner(Keys.createEcKeyPair());
        } catch (Exception e) {
            throw new IllegalStateException("could not create ephemeral EVM signer", e);
        }
    }

    public String address() {
        return address;
    }

    public String signDigest(byte[] digest) {
        Sign.SignatureData signature = Sign.signMessage(digest, keyPair, false);
        byte[] packed = new byte[65];
        System.arraycopy(signature.getR(), 0, packed, 0, 32);
        System.arraycopy(signature.getS(), 0, packed, 32, 32);
        packed[64] = signature.getV()[0];
        return Numeric.toHexString(packed);
    }
}

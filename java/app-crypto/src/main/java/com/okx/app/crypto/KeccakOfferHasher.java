package com.okx.app.crypto;

import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.okx.app.core.OfferHasher;
import com.okx.app.protocol.JsonSupport;
import com.okx.app.protocol.PaymentOffer;
import org.web3j.crypto.Hash;
import org.web3j.utils.Numeric;

/** Deterministic sorted-JSON keccak256 offer hashing used by the migrated Java profile. */
public final class KeccakOfferHasher implements OfferHasher {
    private final ObjectMapper mapper = JsonSupport.MAPPER.copy()
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);

    @Override
    public String hash(PaymentOffer offer) {
        try {
            return Numeric.toHexString(Hash.sha3(mapper.writeValueAsBytes(offer)));
        } catch (Exception e) {
            throw new IllegalArgumentException("unable to hash payment offer", e);
        }
    }
}

package com.okx.app.core;

import com.okx.app.protocol.PaymentOffer;

public interface OfferHasher {
    String hash(PaymentOffer offer);
}

package com.okx.app.intent.channel;

import com.okx.app.protocol.PaymentOffer;

/** Seller key-custody boundary for channel settle and close authorizations. */
public interface ChannelPayeeSigner {
    String address();

    String signSettleAuthorization(String channelId, String cumulativeAmount,
                                   String nonce, String deadline,
                                   PaymentOffer.Eip712Domain domain);

    String signCloseAuthorization(String channelId, String cumulativeAmount,
                                  String nonce, String deadline,
                                  PaymentOffer.Eip712Domain domain);
}

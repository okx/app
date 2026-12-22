package com.okx.app.protocol;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.okx.app.protocol.intent.PaymentIntent;

import java.time.Instant;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record PaymentOffer(
        String protocol,
        String offerId,
        String network,
        String asset,
        String payee,
        PaymentIntent intent,
        Mode mode,
        AccessSpec access,
        FacilitatorRef facilitator,
        Instant validBefore,
        Resource resource,
        SigningHint signingHint) {

    public PaymentOffer {
        if (protocol == null) protocol = Protocol.VERSION;
        if (!Protocol.VERSION.equals(protocol)) {
            throw new IllegalArgumentException("protocol must be " + Protocol.VERSION);
        }
        Protocol.required(offerId, "offerId");
        Protocol.required(network, "network");
        Protocol.required(asset, "asset");
        Protocol.required(payee, "payee");
        Protocol.required(intent, "intent");
        Protocol.required(mode, "mode");
        Protocol.required(validBefore, "validBefore");
        Protocol.required(signingHint, "signingHint");
    }

    public enum Mode { instant, persistent }

    public record AccessSpec(String kind, Long ttlSec, List<String> scope, Boolean renewable) {}
    public record FacilitatorRef(String address, String endpoint, String publicKey,
                                 List<String> supportedCredentials) {}
    public record Resource(String url, String method, String description, String contentType) {}
    public record Eip712Domain(String name, String version, long chainId,
                               String verifyingContract, String salt) {}
    public record SigningHint(List<String> credentialTypes, Eip712Domain eip712Domain,
                              Eip712Domain channelDomain, String permit2Address,
                              String permit2Spender) {}
}

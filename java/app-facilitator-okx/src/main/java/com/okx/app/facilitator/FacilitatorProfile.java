package com.okx.app.facilitator;

import java.util.Objects;

/** Production contract addresses advertised by the facilitator for one APP network. */
public record FacilitatorProfile(
        String network,
        String immediateFacilitatorAddress,
        String subscriptionFacilitatorAddress,
        String subscriptionContract,
        String permit2Contract,
        String exactPermit2Spender,
        String meteredPermit2Spender) {

    public FacilitatorProfile {
        Objects.requireNonNull(network, "network");
        Objects.requireNonNull(immediateFacilitatorAddress, "immediateFacilitatorAddress");
        Objects.requireNonNull(subscriptionFacilitatorAddress, "subscriptionFacilitatorAddress");
        Objects.requireNonNull(permit2Contract, "permit2Contract");
        Objects.requireNonNull(exactPermit2Spender, "exactPermit2Spender");
        Objects.requireNonNull(meteredPermit2Spender, "meteredPermit2Spender");
    }
}

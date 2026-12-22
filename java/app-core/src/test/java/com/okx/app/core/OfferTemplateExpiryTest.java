package com.okx.app.core;

import com.okx.app.protocol.intent.ExactIntent;
import com.okx.app.protocol.PaymentOffer;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;

class OfferTemplateExpiryTest {
    @Test void defaultExpiryIs30000SecondsAndExplicitShortTtlStillApplies() {
        for (Duration ttl : new Duration[] { null, Duration.ofSeconds(7) }) {
            var template = new OfferTemplate("eip155:196", "0x" + "11".repeat(20), "0x" + "22".repeat(20),
                    new ExactIntent("1", null), null, null, null,
                    new PaymentOffer.SigningHint(List.of("eip3009"), null, null, null, null), ttl);
            var before = Instant.now();
            var offer = template.create("GET", "http://seller.test/paid", "test");
            long seconds = Duration.between(before, offer.validBefore()).getSeconds();
            assertThat(seconds).isBetween(ttl == null ? 30000L : 7L, ttl == null ? 30001L : 8L);
        }
    }
}

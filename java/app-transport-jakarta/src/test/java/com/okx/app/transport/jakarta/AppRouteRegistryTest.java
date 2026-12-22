package com.okx.app.transport.jakarta;

import com.okx.app.core.OfferTemplate;
import com.okx.app.core.PaymentOperation;
import com.okx.app.protocol.PaymentOffer;
import com.okx.app.protocol.intent.ExactIntent;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AppRouteRegistryTest {
    @Test
    void lookupPreservesPaymentsSdkEquivalentPathsAndMethodIsolation() {
        var paid = route("/paid");
        var registry = new AppRouteRegistry(List.of(paid));
        for (String path : List.of("/paid", "/paid/", "//paid//", "/paid?q=1", "/paid#part")) {
            assertThat(registry.find("get", path)).contains(paid);
        }
        assertThat(registry.find("POST", "/paid/")).isEmpty();
        assertThat(registry.find("GET", "/public")).isEmpty();
    }

    @Test
    void configurationAndRequestsUseTheSameNormalizationIncludingContextPath() {
        var paid = route("//paid//?configuration=1#part");
        var registry = new AppRouteRegistry(List.of(paid));
        var request = new MockHttpServletRequest("GET", "/ctx//paid//");
        request.setContextPath("/ctx");
        request.setQueryString("request=1");
        assertThat(registry.find(request)).contains(paid);
        assertThat(registry.find("GET", "/paid")).contains(paid);
    }

    @Test
    void rootRemainsRootAndNormalizedDuplicatePoliciesAreRejected() {
        var root = route("/");
        var registry = new AppRouteRegistry(List.of(root));
        assertThat(registry.find("GET", "///?q=1")).contains(root);
        assertThatThrownBy(() -> new AppRouteRegistry(List.of(route("/paid"), route("//paid/"))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("duplicate APP route");
    }

    @Test
    void normalizationDoesNotIntroduceDecodingOrMatrixParameterRules() {
        var registry = new AppRouteRegistry(List.of(route("/paid")));
        assertThat(registry.find("GET", "/%70aid")).isEmpty();
        assertThat(registry.find("GET", "/paid;v=1")).isEmpty();
        assertThat(registry.find("GET", "/x/../paid")).isEmpty();
    }

    private static ProtectedRoute route(String path) {
        var template = new OfferTemplate("eip155:196", "0x" + "11".repeat(20), "0x" + "22".repeat(20),
                new ExactIntent("1", "test"), PaymentOffer.Mode.instant, null, null, null, Duration.ofMinutes(5));
        return new ProtectedRoute("GET", path, "paid", template, PaymentOperation.PAY, null);
    }
}

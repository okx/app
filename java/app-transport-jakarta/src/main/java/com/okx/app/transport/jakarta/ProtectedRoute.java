package com.okx.app.transport.jakarta;

import com.okx.app.core.OfferTemplate;
import com.okx.app.core.PaymentOperation;
import jakarta.servlet.http.HttpServletRequest;

import java.util.Objects;
import java.util.function.Function;

/** A Jakarta route protected by one concrete APP intent. */
public record ProtectedRoute(
        String method,
        String path,
        String description,
        OfferTemplate offer,
        PaymentOperation operation,
        Function<HttpServletRequest, String> actualAmount,
        String resourceScope) {

    public ProtectedRoute(String method, String path, String description, OfferTemplate offer,
                          PaymentOperation operation, Function<HttpServletRequest, String> actualAmount) {
        this(method, path, description, offer, operation, actualAmount, null);
    }

    public ProtectedRoute {
        method = Objects.requireNonNull(method, "method").toUpperCase();
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(offer, "offer");
        if (operation == null) operation = PaymentOperation.PAY;
    }

    public static ProtectedRoute fixed(String method, String path, String description,
                                       OfferTemplate offer, PaymentOperation operation,
                                       String actualAmount) {
        return new ProtectedRoute(method, path, description, offer, operation,
                request -> actualAmount);
    }
}

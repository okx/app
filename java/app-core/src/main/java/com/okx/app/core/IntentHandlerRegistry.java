package com.okx.app.core;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class IntentHandlerRegistry {
    private final Map<String, IntentHandler> handlers;

    public IntentHandlerRegistry(List<IntentHandler> handlers) {
        Map<String, IntentHandler> indexed = new LinkedHashMap<>();
        for (IntentHandler handler : handlers) {
            IntentHandler previous = indexed.putIfAbsent(handler.intentKind(), handler);
            if (previous != null) {
                throw new IllegalArgumentException("duplicate intent handler: " + handler.intentKind());
            }
        }
        this.handlers = Map.copyOf(indexed);
    }

    public IntentHandler require(String intentKind) {
        IntentHandler handler = handlers.get(intentKind);
        if (handler == null) {
            throw new PaymentException("APP_INVALID_INTENT", "unknown intent kind: " + intentKind);
        }
        return handler;
    }

    public Map<String, IntentHandler> handlers() {
        return handlers;
    }
}

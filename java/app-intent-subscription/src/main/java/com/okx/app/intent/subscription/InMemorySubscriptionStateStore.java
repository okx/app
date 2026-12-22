package com.okx.app.intent.subscription;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;

/** Process-local development/test store; production integrations should provide a durable SPI. */
public final class InMemorySubscriptionStateStore implements SubscriptionStateStore {
    private final ConcurrentHashMap<String, State> values = new ConcurrentHashMap<>();

    @Override public Optional<State> find(String offerId) { return Optional.ofNullable(values.get(offerId)); }

    @Override
    public State update(String offerId, UnaryOperator<State> update) {
        return values.compute(offerId, (ignored, current) -> update.apply(current));
    }

    @Override public List<State> list() { return List.copyOf(values.values()); }
}

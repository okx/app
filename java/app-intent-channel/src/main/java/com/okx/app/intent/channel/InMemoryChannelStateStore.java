package com.okx.app.intent.channel;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Thread-safe development store; production integrations can provide persistent storage. */
public final class InMemoryChannelStateStore implements ChannelStateStore {
    private final ConcurrentHashMap<String, ChannelState> states = new ConcurrentHashMap<>();

    @Override public Optional<ChannelState> find(String channelId) {
        return Optional.ofNullable(states.get(channelId));
    }

    @Override public boolean saveIfAbsent(ChannelState state) {
        return states.putIfAbsent(state.channelId(), state) == null;
    }

    @Override public boolean replace(String channelId, long expectedVersion, ChannelState next) {
        return states.computeIfPresent(channelId,
                (key, current) -> current.version() == expectedVersion ? next : current) == next;
    }
}

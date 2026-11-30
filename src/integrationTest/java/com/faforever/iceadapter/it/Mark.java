package com.faforever.iceadapter.it;

import java.util.Map;

/**
 * A point in time across every adapter of a {@link Lobby}, so a test can wait for what happens after it and
 * not trip over an older notification. An adapter started after the mark counts from its first notification.
 */
final class Mark {

    /** Before anything happened: every notification counts. */
    static final Mark START = new Mark(Map.of());

    private final Map<IceAdapterProcess, Integer> positions;

    Mark(Map<IceAdapterProcess, Integer> positions) {
        this.positions = Map.copyOf(positions);
    }

    /** The position in {@code adapter}'s notification stream that this mark stands for. */
    int of(IceAdapterProcess adapter) {
        return positions.getOrDefault(adapter, 0);
    }
}

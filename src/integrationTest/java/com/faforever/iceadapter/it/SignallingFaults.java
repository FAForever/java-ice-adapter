package com.faforever.iceadapter.it;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * What goes wrong between two adapters' signalling, as a lobby server under load or a client that restarts at the
 * wrong moment would make it: the next messages from one player to another are lost or arrive late. Messages from
 * one player keep their order, as on the server's single connection, so a late message holds back the ones behind
 * it.
 *
 * <p>Rules are per direction and are used up message by message; without one a message goes through at once.
 */
final class SignallingFaults {

    /** What happens to one message. */
    sealed interface Fault {
        record Drop() implements Fault {}

        record Delay(Duration by) implements Fault {}
    }

    private final Map<List<Integer>, Deque<Fault>> pending = new HashMap<>();
    private final Map<List<Integer>, Integer> sent = new HashMap<>();

    /** Loses the next {@code count} messages {@code from} sends to {@code to}. */
    synchronized void dropNext(Player from, Player to, int count) {
        for (int i = 0; i < count; i++) {
            rules(from.id(), to.id()).add(new Fault.Drop());
        }
    }

    /** Holds the next message {@code from} sends to {@code to}, and everything {@code from} sends after it, for {@code by}. */
    synchronized void delayNext(Player from, Player to, Duration by) {
        rules(from.id(), to.id()).add(new Fault.Delay(by));
    }

    /** How many messages {@code from}'s adapter has sent to {@code to}, delivered or not. */
    synchronized int sent(Player from, Player to) {
        return sent.getOrDefault(List.of(from.id(), to.id()), 0);
    }

    /**
     * Called by the relay for each message before delivering it, on the sender's relay thread: counts it, waits out
     * a delay, and returns whether to deliver it.
     */
    boolean beforeDelivery(int fromId, int toId) throws InterruptedException {
        Fault fault;
        synchronized (this) {
            sent.merge(List.of(fromId, toId), 1, Integer::sum);
            fault = rules(fromId, toId).poll();
        }
        return switch (fault) {
            case null -> true;
            case Fault.Drop drop -> false;
            case Fault.Delay delay -> {
                Thread.sleep(delay.by().toMillis());
                yield true;
            }
        };
    }

    private Deque<Fault> rules(int fromId, int toId) {
        return pending.computeIfAbsent(List.of(fromId, toId), key -> new ArrayDeque<>());
    }
}

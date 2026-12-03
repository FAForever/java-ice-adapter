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
    private final Map<List<Integer>, Duration> latencies = new HashMap<>();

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

    /**
     * From now on, every message {@code from} sends to {@code to} arrives {@code latency} after it was sent, as
     * through a slow lobby server: a constant delay, not a queue, so messages sent close together arrive close
     * together. Applies on top of the one-off rules above.
     */
    synchronized void latency(Player from, Player to, Duration latency) {
        latencies.put(List.of(from.id(), to.id()), latency);
    }

    /** Like {@link #latency(Player, Player, Duration)}, both ways between {@code a} and {@code b}. */
    void latencyBetween(Player a, Player b, Duration latency) {
        latency(a, b, latency);
        latency(b, a, latency);
    }

    /** How many messages {@code from}'s adapter has sent to {@code to}, delivered or not. */
    synchronized int sent(Player from, Player to) {
        return sent.getOrDefault(List.of(from.id(), to.id()), 0);
    }

    /**
     * The latency a message {@code fromId} sends to {@code toId} now gets. The relay reads it when the message
     * arrives, so a change of latency only affects messages sent after it, also while earlier ones are held back.
     */
    synchronized Duration latency(int fromId, int toId) {
        return latencies.getOrDefault(List.of(fromId, toId), Duration.ZERO);
    }

    /**
     * Called by the relay for each message before delivering it, on the sender's relay thread: counts it, waits until
     * {@code latency} after {@code sentAt} ({@link System#nanoTime()}) and out a delay, and returns whether to
     * deliver it.
     */
    boolean beforeDelivery(int fromId, int toId, long sentAt, Duration latency) throws InterruptedException {
        Fault fault;
        synchronized (this) {
            sent.merge(List.of(fromId, toId), 1, Integer::sum);
            fault = rules(fromId, toId).poll();
        }
        long wait = sentAt + latency.toNanos() - System.nanoTime();
        if (wait > 0) {
            Thread.sleep(wait / 1_000_000, (int) (wait % 1_000_000));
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

package com.faforever.iceadapter.it;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.IntFunction;

/**
 * Signalling as the lobby server and the FAF clients do it over JSON-RPC: ICE servers come in through {@code
 * setIceServers}, and each {@code onIceMsg} an adapter sends is handed to the addressed player's adapter as {@code
 * iceMsg}.
 */
final class RpcRelaySignalling implements Signalling {

    private final IntFunction<Player> route;
    private final SignallingFaults faults;
    private final Map<Player, Relay> relays = new ConcurrentHashMap<>();

    /**
     * {@code route} gives the player whose adapter currently runs for an id, or {@code null} for none; {@code faults}
     * says which messages to lose or hold back.
     */
    RpcRelaySignalling(IntFunction<Player> route, SignallingFaults faults) {
        this.route = route;
        this.faults = faults;
    }

    @Override
    public void attach(Player player, List<Map<String, Object>> iceServers) throws Exception {
        Relay relay = new Relay(player);
        relays.put(player, relay);
        player.adapter().events.onEvent(event -> {
            if (event instanceof AdapterEvent.IceMessage message) {
                relay.forward(message);
            }
        });
        if (!iceServers.isEmpty()) {
            player.adapter().rpc.call("setIceServers", iceServers);
        }
    }

    @Override
    public void detach(Player player) {
        Relay relay = relays.get(player);
        if (relay != null) {
            // Set first: shutdownNow() interrupts a delivery in flight, and that is no failure.
            relay.detaching = true;
            relay.executor.shutdownNow();
        }
    }

    @Override
    public List<Exception> failuresFrom(Player player) {
        Relay relay = relays.get(player);
        return relay == null ? List.of() : List.copyOf(relay.failures);
    }

    /**
     * Forwards one adapter's ICE messages one at a time, in the order it sent them, as the lobby server's single
     * connection does. A reconnect sends a new candidates message, and an older one overtaking it would hand the
     * remote ICE agent stale candidates.
     */
    private final class Relay {

        private final Player from;
        private final ExecutorService executor;
        private final List<Exception> failures = new CopyOnWriteArrayList<>();
        private volatile boolean detaching;

        Relay(Player from) {
            this.from = from;
            this.executor = Executors.newSingleThreadExecutor(
                    Thread.ofVirtual().name("ice-relay-" + from.login()).factory());
        }

        /**
         * Delivers {@code message} to whichever adapter currently runs for the addressed player. Messages for a
         * player with none, or whose adapter died, are dropped, as the server drops them for a player who left.
         */
        void forward(AdapterEvent.IceMessage message) {
            long sentAt = System.nanoTime();
            Duration latency = faults.latency(from.id(), message.remoteId());
            executor.execute(() -> {
                try {
                    if (!faults.beforeDelivery(from.id(), message.remoteId(), sentAt, latency)) {
                        return;
                    }
                } catch (InterruptedException e) {
                    // Detached while the message was held back.
                    return;
                }
                // Looked up after a delay, so a message that arrives late reaches whoever runs for the id by then.
                Player target = route.apply(message.remoteId());
                if (target == null || !target.adapter().process.isAlive()) {
                    return;
                }
                try {
                    // juice-ice-adapter (ICE_IT_ADAPTER_BINARY) only takes the message as a JSON object, the jar as a
                    // string.
                    Object payload = System.getenv("ICE_IT_ADAPTER_BINARY") == null
                            ? message.payload()
                            : new com.fasterxml.jackson.databind.ObjectMapper().readTree(message.payload());
                    target.adapter().rpc.call("iceMsg", from.id(), payload);
                } catch (Exception e) {
                    if (target.adapter().process.isAlive() && !detaching) {
                        failures.add(new IllegalStateException(
                                "Relaying ICE message " + from.id() + " -> " + message.remoteId(), e));
                    }
                    // Otherwise the target died while the message was on its way, which is what the drop above
                    // covers, or the sender was detached and its delivery interrupted.
                }
            });
        }
    }
}

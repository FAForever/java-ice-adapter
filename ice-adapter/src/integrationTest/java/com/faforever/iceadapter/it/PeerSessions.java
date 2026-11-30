package com.faforever.iceadapter.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeoutException;
import java.util.function.IntFunction;
import java.util.function.Supplier;

/**
 * The FAF client's and the lobby server's part between adapters, played by the test: relaying ICE
 * messages and issuing the host/join/connect/disconnect calls of a custom game.
 */
final class PeerSessions {

    static final Duration TIMEOUT = Duration.ofSeconds(30);

    private PeerSessions() {}

    /**
     * Relays {@code from}'s ICE messages to whichever adapter {@code to} names when one arrives. Messages
     * are dropped while it names none or one that is no longer running, as the lobby server drops them for
     * a player who left.
     */
    static void relayIceMessages(IceAdapterProcess from, Supplier<IceAdapterProcess> to) {
        relayIceMessages(from, remotePlayerId -> to.get());
    }

    /**
     * Relays {@code from}'s ICE messages to the adapter {@code byPlayerId} returns for the player each
     * message is addressed to, as the lobby server routes them in a game of more than two.
     */
    static void relayIceMessages(IceAdapterProcess from, IntFunction<IceAdapterProcess> byPlayerId) {
        from.rpc.onNotification(n -> {
            if (!n.method().equals("onIceMsg")) {
                return;
            }
            // params: localPlayerId, remotePlayerId, msg
            int remotePlayerId = n.params().get(1).asInt();
            String msg = n.params().get(2).asText();
            from.relay("Relaying ICE message " + from.playerId + " -> " + remotePlayerId, () -> {
                IceAdapterProcess target = byPlayerId.apply(remotePlayerId);
                if (target == null || !target.process.isAlive()) {
                    return null;
                }
                try {
                    return target.rpc.call("iceMsg", from.playerId, msg);
                } catch (Exception e) {
                    if (!target.process.isAlive()) {
                        // Died while the message was on its way, which is what the drop above covers.
                        return null;
                    }
                    throw e;
                }
            });
        });
    }

    /**
     * Brings both games to the lobby and connects the peers in the client's order for a custom game: host,
     * then join, then the host connects back. Returns once both adapters report the connection.
     */
    static void connect(IceAdapterProcess host, IceAdapterProcess joiner) throws Exception {
        host.rpc.awaitGpgNetMessage("GameState", "Lobby", TIMEOUT);
        joiner.rpc.awaitGpgNetMessage("GameState", "Lobby", TIMEOUT);

        host.rpc.call("hostGame", "monument_valley.v0001");
        joiner.rpc.call("joinGame", host.login, host.playerId);
        host.rpc.call("connectToPeer", joiner.login, joiner.playerId, true);

        awaitConnected(host, joiner, true, 0, TIMEOUT);
        awaitConnected(joiner, host, true, 0, TIMEOUT);
    }

    /**
     * Adds {@code joiner} to the lobby {@code host} runs, in the lobby server's order: the joiner joins the
     * host, then the host connects to it, and for every other player already in the game the joiner
     * offers and that player answers. Each answerer is told before the offer can reach it. Returns once
     * every pair reports the connection.
     */
    static void join(IceAdapterProcess host, IceAdapterProcess joiner, IceAdapterProcess... others) throws Exception {
        joiner.rpc.awaitGpgNetMessage("GameState", "Lobby", TIMEOUT);
        joiner.rpc.call("joinGame", host.login, host.playerId);
        host.rpc.call("connectToPeer", joiner.login, joiner.playerId, true);
        for (IceAdapterProcess other : others) {
            other.rpc.call("connectToPeer", joiner.login, joiner.playerId, false);
            joiner.rpc.call("connectToPeer", other.login, other.playerId, true);
        }

        awaitConnected(host, joiner, true, 0, TIMEOUT);
        awaitConnected(joiner, host, true, 0, TIMEOUT);
        for (IceAdapterProcess other : others) {
            awaitConnected(other, joiner, true, 0, TIMEOUT);
            awaitConnected(joiner, other, true, 0, TIMEOUT);
        }
    }

    /**
     * Tells {@code local} that {@code leaver} left, as the client does when the lobby server reports it,
     * and waits until the adapter has dropped it and the game has acknowledged with {@code Disconnected}.
     */
    static void disconnect(IceAdapterProcess local, IceAdapterProcess leaver) throws Exception {
        int mark = local.rpc.mark();
        local.rpc.call("disconnectFromPeer", leaver.playerId);
        awaitConnected(local, leaver, false, mark, TIMEOUT);
        // FA's lobby answers every DisconnectFromPeer with Disconnected and the id; the adapter forwards it.
        local.rpc.awaitGpgNetMessageSince(mark, "Disconnected", Integer.toString(leaver.playerId), TIMEOUT);
        awaitRelayGone(local, leaver);
    }

    /** Waits for {@code local} to report its connection to {@code remote} as up or down after {@code mark}. */
    static void awaitConnected(
            IceAdapterProcess local, IceAdapterProcess remote, boolean connected, int mark, Duration timeout)
            throws Exception {
        try {
            local.rpc.awaitSince(
                    mark,
                    "onConnected " + local.playerId + " -> " + remote.playerId + " " + connected,
                    n -> n.method().equals("onConnected")
                            && n.params().get(1).asInt() == remote.playerId
                            && n.params().get(2).asBoolean() == connected,
                    timeout);
        } catch (TimeoutException e) {
            // A relay that failed is the likelier cause than ICE; show it rather than only the timeout.
            local.relayFailures().forEach(e::addSuppressed);
            remote.relayFailures().forEach(e::addSuppressed);
            throw e;
        }
        assertThat(local.relayFailures())
                .as("ICE relay failures from " + local.login)
                .isEmpty();
        assertThat(remote.relayFailures())
                .as("ICE relay failures from " + remote.login)
                .isEmpty();
    }

    /** The {@code relays} block of {@code local}'s status: one entry per peer it has. */
    static JsonNode relays(IceAdapterProcess local) throws Exception {
        return local.rpc.status().path("relays");
    }

    /** Asserts that {@code local} has exactly one relay to {@code remote} and that it is connected. */
    static void assertRelayConnected(IceAdapterProcess local, IceAdapterProcess remote, boolean offerer)
            throws Exception {
        List<JsonNode> toRemote = relaysTo(local, remote);
        assertThat(toRemote).as(local.login + "'s relays to " + remote.login).hasSize(1);
        JsonNode relay = toRemote.get(0);
        assertThat(relay.path("remote_player_login").asText()).isEqualTo(remote.login);
        assertThat(relay.path("ice").path("offerer").asBoolean()).isEqualTo(offerer);
        assertThat(relay.path("ice").path("connected").asBoolean()).isTrue();
        assertThat(relay.path("ice").path("loc_cand_type").asText()).isEqualTo("host");
    }

    /** Waits for {@code local} to drop its relay to {@code remote}; the peer reports the loss while closing. */
    static void awaitRelayGone(IceAdapterProcess local, IceAdapterProcess remote) throws Exception {
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        List<JsonNode> toRemote = relaysTo(local, remote);
        while (!toRemote.isEmpty() && System.nanoTime() < deadline) {
            Thread.sleep(100);
            toRemote = relaysTo(local, remote);
        }
        assertThat(toRemote).as(local.login + "'s relays to " + remote.login).isEmpty();
    }

    private static List<JsonNode> relaysTo(IceAdapterProcess local, IceAdapterProcess remote) throws Exception {
        List<JsonNode> toRemote = new ArrayList<>();
        relays(local).forEach(relay -> {
            if (relay.path("remote_player_id").asInt() == remote.playerId) {
                toRemote.add(relay);
            }
        });
        return toRemote;
    }
}

package com.faforever.iceadapter.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeoutException;

/**
 * One direction of a peer connection: what {@code local}'s adapter knows and reports about its peer for {@code
 * remote}.
 */
final class Link {

    private final Lobby lobby;
    private final Player local;
    private final Player remote;

    Link(Lobby lobby, Player local, Player remote) {
        this.lobby = lobby;
        this.local = local;
        this.remote = remote;
    }

    /** Waits for {@code local} to report this link as connected after {@code since}. */
    void awaitUp(Mark since) throws Exception {
        awaitUp(since, Lobby.TIMEOUT);
    }

    void awaitUp(Mark since, Duration timeout) throws Exception {
        awaitConnected(true, since, timeout);
    }

    /** Waits for {@code local} to report this link as lost after {@code since}. */
    void awaitDown(Mark since) throws Exception {
        awaitDown(since, Lobby.TIMEOUT);
    }

    void awaitDown(Mark since, Duration timeout) throws Exception {
        awaitConnected(false, since, timeout);
    }

    private void awaitConnected(boolean connected, Mark since, Duration timeout) throws Exception {
        try {
            local.adapter()
                    .rpc
                    .awaitSince(
                            since.of(local.adapter()),
                            "onConnected " + this + " " + connected,
                            n -> n.method().equals("onConnected")
                                    && n.params().get(1).asInt() == remote.id()
                                    && n.params().get(2).asBoolean() == connected,
                            timeout);
        } catch (TimeoutException e) {
            // A relay that failed is the likelier cause than ICE; show it rather than only the timeout.
            local.adapter().relayFailures().forEach(e::addSuppressed);
            remote.adapter().relayFailures().forEach(e::addSuppressed);
            throw e;
        }
        assertThat(local.adapter().relayFailures())
                .as("ICE relay failures from " + local.login())
                .isEmpty();
        assertThat(remote.adapter().relayFailures())
                .as("ICE relay failures from " + remote.login())
                .isEmpty();
    }

    /** Waits for {@code local} to drop its peer for {@code remote}; the peer reports the loss while closing. */
    void awaitGone() throws Exception {
        long deadline = System.nanoTime() + Lobby.TIMEOUT.toNanos();
        List<JsonNode> relays = relays();
        while (!relays.isEmpty() && System.nanoTime() < deadline) {
            Thread.sleep(100);
            relays = relays();
        }
        assertThat(relays).as(this + ": relays left").isEmpty();
    }

    /**
     * Asserts that {@code local} has exactly one peer for {@code remote}, that it is connected, that the side which
     * offered is the one the lobby told to, and that both ends of the selected pair are of {@code candidateType}
     * ({@code host}, {@code srflx} or {@code relay}).
     */
    void assertConnectedVia(String candidateType) throws Exception {
        List<JsonNode> relays = relays();
        assertThat(relays).as(this + ": relays").hasSize(1);
        JsonNode relay = relays.getFirst();
        assertThat(relay.path("remote_player_login").asText()).isEqualTo(remote.login());
        JsonNode ice = relay.path("ice");
        assertThat(ice.path("offerer").asBoolean()).as(this + ": offerer").isEqualTo(lobby.offers(local, remote));
        assertThat(ice.path("connected").asBoolean()).as(this + ": connected").isTrue();
        assertThat(ice.path("loc_cand_type").asText())
                .as(this + ": local candidate type")
                .isEqualTo(candidateType);
        assertThat(ice.path("rem_cand_type").asText())
                .as(this + ": remote candidate type")
                .isEqualTo(candidateType);
    }

    private List<JsonNode> relays() throws Exception {
        List<JsonNode> toRemote = new ArrayList<>();
        local.relays().forEach(relay -> {
            if (relay.path("remote_player_id").asInt() == remote.id()) {
                toRemote.add(relay);
            }
        });
        return toRemote;
    }

    @Override
    public String toString() {
        return local.login() + " -> " + remote.login();
    }
}

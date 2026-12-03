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
                    .events
                    .await(
                            since.of(local.adapter()),
                            AdapterEvent.PeerConnected.class,
                            p -> p.remoteId() == remote.id() && p.connected() == connected,
                            this + (connected ? " up" : " down"),
                            timeout);
        } catch (TimeoutException e) {
            // A relay that failed is the likelier cause than ICE; show it rather than only the timeout.
            lobby.signalling().failuresFrom(local).forEach(e::addSuppressed);
            lobby.signalling().failuresFrom(remote).forEach(e::addSuppressed);
            throw e;
        }
        assertThat(lobby.signalling().failuresFrom(local))
                .as("ICE relay failures from " + local.login())
                .isEmpty();
        assertThat(lobby.signalling().failuresFrom(remote))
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

    /** The candidate types of the pair ICE selected, as {@code local}'s adapter reports them. */
    record SelectedPair(String localType, String remoteType, String localAddress, String remoteAddress) {

        boolean relayed() {
            return localType.equals("relay") || remoteType.equals("relay");
        }

        /** Whether both ends are IPv6 addresses; the status gives them as {@code address:port/udp}. */
        boolean ipv6() {
            return isIpv6(localAddress) && isIpv6(remoteAddress);
        }

        private static boolean isIpv6(String transportAddress) {
            return transportAddress.chars().filter(c -> c == ':').count() > 1;
        }
    }

    /**
     * The pair {@code local} is connected over, for links whose candidate types depend on the network rather than on
     * the test. Asserts that there is exactly one connected peer, offered by the side the lobby told to.
     */
    SelectedPair selectedPair() throws Exception {
        List<JsonNode> relays = relays();
        assertThat(relays).as(this + ": relays").hasSize(1);
        JsonNode ice = relays.getFirst().path("ice");
        assertThat(ice.path("offerer").asBoolean()).as(this + ": offerer").isEqualTo(lobby.offers(local, remote));
        assertThat(ice.path("connected").asBoolean()).as(this + ": connected").isTrue();
        return new SelectedPair(
                ice.path("loc_cand_type").asText(),
                ice.path("rem_cand_type").asText(),
                ice.path("loc_cand_addr").asText(),
                ice.path("rem_cand_addr").asText());
    }

    /** Whether {@code local}'s adapter has a peer for {@code remote} and reports it connected, right now. */
    boolean isUp() throws Exception {
        return relays().stream()
                .anyMatch(relay -> relay.path("ice").path("connected").asBoolean());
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

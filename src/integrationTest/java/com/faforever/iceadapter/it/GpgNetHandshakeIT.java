package com.faforever.iceadapter.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;

/** One adapter, one game: the adapter boots headless, serves RPC and GPGNet, and relays the lobby handshake. */
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class GpgNetHandshakeIT {

    @RegisterExtension
    final Lobby lobby = new Lobby(0);

    @Test
    void gameReachesLobbyThroughAdapter() throws Exception {
        Player alice = lobby.player("alice").start();

        alice.awaitGameConnection(Mark.START, true);
        alice.awaitGpgNet(Mark.START, "GameState", "Idle");
        alice.awaitGpgNet(Mark.START, "GameState", "Lobby");

        // The game binds the UDP port the adapter announced in CreateLobby.
        alice.game().process.awaitLine("lobby socket bound on port " + alice.adapter().lobbyPort, Lobby.TIMEOUT);

        JsonNode status = alice.adapter().rpc.status();
        assertThat(status.path("lobby_port").asInt()).isEqualTo(alice.adapter().lobbyPort);
        assertThat(status.path("options").path("player_id").asInt()).isEqualTo(alice.id());
        assertThat(status.path("options").path("player_login").asText()).isEqualTo("alice");
        assertThat(status.path("relays")).isEmpty();
    }

    @Test
    void adapterStopsWhenClientConnectionResetsInLobby() throws Exception {
        Player alice = lobby.player("alice").start();

        alice.adapter().rpc.abort();

        assertThat(alice.adapter().process.awaitExit(Lobby.TIMEOUT))
                .as("adapter process exits after stopping")
                .isTrue();
    }

    @Test
    @Disabled("JJsonPeer ends its read loop on a clean EOF without calling the onConnectionLost callback,"
            + " so the adapter outlives a client that closed its socket or died with a FIN")
    void adapterStopsWhenClientClosesConnectionInLobby() throws Exception {
        Player alice = lobby.player("alice").start();

        alice.adapter().rpc.close();

        assertThat(alice.adapter().process.awaitExit(Lobby.TIMEOUT))
                .as("adapter process exits after stopping")
                .isTrue();
    }

    @Test
    @Disabled("RPCService's connection-lost handler calls getName() on an absent game state; the NPE is"
            + " swallowed and the adapter keeps running")
    void adapterStopsWhenClientConnectionResetsBeforeGameConnects() throws Exception {
        Player alice = lobby.player("alice").withoutGame().start();

        alice.adapter().rpc.abort();

        assertThat(alice.adapter().process.awaitExit(Lobby.TIMEOUT))
                .as("adapter process exits after stopping")
                .isTrue();
    }
}

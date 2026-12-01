package com.faforever.iceadapter.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.concurrent.TimeUnit;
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
    void sendToGpgNetReachesTheGame() throws Exception {
        Player alice = lobby.player("alice").start();

        // As the client's IceAdapterApi sends it: the header, then the chunks as one list.
        alice.adapter().rpc.call("sendToGpgNet", "HostGame", List.of("monument_valley.v0001"));

        alice.game().process.awaitLine("Setting up game as host", Lobby.TIMEOUT);
    }

    @Test
    void setLobbyInitModeShowsInTheStatus() throws Exception {
        Player alice = lobby.player("alice").withoutGame().start();

        alice.adapter().rpc.call("setLobbyInitMode", "auto");

        assertThat(alice.adapter().rpc.status().path("init_mode").asText()).isEqualTo("auto");
    }

    @Test
    void unknownMethodIsAnsweredWithAnErrorAndTheAdapterRunsOn() throws Exception {
        Player alice = lobby.player("alice").withoutGame().start();

        assertThatThrownBy(() -> alice.adapter().rpc.call("noSuchMethod", 1)).hasMessageContaining("-32601");

        JsonNode status = alice.adapter().rpc.status();
        assertThat(status.path("options").path("player_id").asInt()).isEqualTo(alice.id());
    }

    @Test
    void malformedJsonIsAnsweredWithAParseErrorBeforeTheAdapterStops() throws Exception {
        Player alice = lobby.player("alice").withoutGame().start();

        alice.adapter().rpc.sendRaw("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":}\n");

        JsonNode response = alice.adapter().rpc.awaitUnmatchedResponse(Lobby.TIMEOUT);
        assertThat(response.path("id").isNull()).as("id of the parse error").isTrue();
        assertThat(response.path("error").path("code").asInt()).isEqualTo(-32700);
        // Nothing after malformed input can be read reliably, so the connection ends, and with it the adapter.
        assertThat(alice.adapter().process.awaitExit(Lobby.TIMEOUT))
                .as("adapter process exits after the parse error")
                .isTrue();
    }

    @Test
    void quitStopsTheAdapter() throws Exception {
        Player alice = lobby.player("alice").start();

        // The adapter may close the connection before its response is out, so do not wait for one.
        alice.adapter().rpc.send("quit");

        assertThat(alice.adapter().process.awaitExit(Lobby.TIMEOUT))
                .as("adapter process exits after quit")
                .isTrue();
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
    void adapterStopsWhenClientClosesConnectionInLobby() throws Exception {
        Player alice = lobby.player("alice").start();

        alice.adapter().rpc.close();

        assertThat(alice.adapter().process.awaitExit(Lobby.TIMEOUT))
                .as("adapter process exits after stopping")
                .isTrue();
    }

    @Test
    void adapterStopsWhenClientConnectionResetsBeforeGameConnects() throws Exception {
        Player alice = lobby.player("alice").withoutGame().start();

        alice.adapter().rpc.abort();

        assertThat(alice.adapter().process.awaitExit(Lobby.TIMEOUT))
                .as("adapter process exits after stopping")
                .isTrue();
    }
}

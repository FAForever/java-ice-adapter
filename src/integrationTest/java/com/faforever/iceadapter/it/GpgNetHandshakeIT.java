package com.faforever.iceadapter.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.faforever.iceadapter.it.GpgNetMessage.GameState;
import com.faforever.iceadapter.it.GpgNetMessage.HostGame;
import com.fasterxml.jackson.databind.JsonNode;
import java.net.ServerSocket;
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
        alice.awaitFromGame(Mark.START, GameState.IDLE);
        alice.awaitFromGame(Mark.START, GameState.LOBBY);

        // The game binds the UDP port the adapter announced in CreateLobby.
        alice.game().awaitLobbySocketOn(alice.adapter().lobbyPort);

        JsonNode status = alice.status();
        assertThat(status.path("lobby_port").asInt()).isEqualTo(alice.adapter().lobbyPort);
        assertThat(status.path("options").path("player_id").asInt()).isEqualTo(alice.id());
        assertThat(status.path("options").path("player_login").asText()).isEqualTo("alice");
        assertThat(status.path("relays")).isEmpty();
    }

    @Test
    void sendToGpgNetReachesTheGame() throws Exception {
        Player alice = lobby.player("alice").start();

        alice.sendToGame(new HostGame("monument_valley.v0001"));

        alice.game().awaitHosting();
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

    /**
     * Something else already listens on the GPGNet port the client picked. The adapter cannot serve the game, so it
     * has to give up rather than run on without it, and the client can start it again on another port.
     *
     * <p>It exits with 0 here, not the -1 it means to: without a system tray, {@code TrayIcon.close()} throws before
     * {@code IceAdapter.close(-1)} schedules the exit, and the JVM ends once nothing keeps it alive.
     */
    @Test
    void adapterStopsWhenItsGpgNetPortIsTaken() throws Exception {
        int gpgNetPort = ManagedProcess.freeTcpPort();
        try (ServerSocket taken = new ServerSocket(gpgNetPort)) {
            ManagedProcess adapter = IceAdapterProcess.launch(
                    1,
                    "alice",
                    lobby.gameId(),
                    lobby.logDir().resolve("alice"),
                    ManagedProcess.freeTcpPort(),
                    gpgNetPort,
                    ManagedProcess.freeUdpPort(),
                    List.of());
            try {
                adapter.awaitLine("Couldn't start GPGNetServer", Lobby.TIMEOUT);
                assertThat(adapter.awaitExit(Lobby.TIMEOUT))
                        .as("adapter process exits without its GPGNet port")
                        .isTrue();
            } finally {
                adapter.close();
            }
        }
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

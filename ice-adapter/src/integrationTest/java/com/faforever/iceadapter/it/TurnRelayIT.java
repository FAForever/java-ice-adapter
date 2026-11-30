package com.faforever.iceadapter.it;

import static com.faforever.iceadapter.it.PeerSessions.TIMEOUT;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.Timeout;

/**
 * Two adapters that can only talk through a real coturn server ({@code --force-turn-relay}), so the happy path of
 * ice4j's TURN client is in play: allocation, permissions and channel binds, and a connection that comes back after a
 * reconnect. It does not cover misbehaving TURN servers, permission refusals or races when freeing relayed
 * candidates.
 * Skipped when no Docker daemon is available, unless {@code ICE_IT_REQUIRE_TURN} is set (as in CI), which makes
 * that a failure.
 */
@Tag("turn")
@Timeout(value = 240, unit = TimeUnit.SECONDS)
class TurnRelayIT {

    private static final int GAME_ID = 4713;
    private static final int RECONNECTS = 5;

    @BeforeAll
    static void requireDocker() {
        CoturnServer.requireAvailable();
    }

    @Test
    void peersConnectAndForwardGameTrafficThroughTurn(TestInfo testInfo) throws Exception {
        Path logDir = IntegrationTestSupport.logDir(testInfo);

        try (CoturnServer coturn = CoturnServer.start(logDir);
                IceAdapterProcess host =
                        IceAdapterProcess.start(1, "alice", GAME_ID, logDir, List.of("--force-turn-relay"));
                IceAdapterProcess joiner =
                        IceAdapterProcess.start(2, "bob", GAME_ID, logDir, List.of("--force-turn-relay"))) {
            host.rpc.call("setIceServers", List.of(coturn.iceServer()));
            joiner.rpc.call("setIceServers", List.of(coturn.iceServer()));
            PeerSessions.relayIceMessages(host, () -> joiner);
            PeerSessions.relayIceMessages(joiner, () -> host);

            try (MockGameProcess hostGame = host.startGame(logDir);
                    MockGameProcess joinerGame = joiner.startGame(logDir)) {
                PeerSessions.connect(host, joiner);

                assertThat(hostGame.awaitTrafficFrom(joiner.playerId, 10, TIMEOUT))
                        .isGreaterThanOrEqualTo(10);
                assertThat(joinerGame.awaitTrafficFrom(host.playerId, 10, TIMEOUT))
                        .isGreaterThanOrEqualTo(10);

                assertRelayedThroughTurn(host, joiner);
                assertRelayedThroughTurn(joiner, host);
            }
        }
    }

    /**
     * Replaces the peer five times in a row, each time freeing the old agent and its relayed candidates, and checks
     * that the connection comes back and carries traffic every time.
     *
     * <p>This does <em>not</em> reliably catch the ice4j {@code Agent.free()} deadlock on relayed candidates (fixed in
     * ice4j 3.2, jitsi/ice4j#320, and worked around before that by removing the media stream first). With that
     * workaround removed on ice4j 3.0-66, this test and a variant that reconnected mid-ICE under a flood of game
     * traffic (about 500 frees per run) still passed.
     */
    @Test
    void repeatedReconnectsThroughTurnRebuildTheConnection(TestInfo testInfo) throws Exception {
        Path logDir = IntegrationTestSupport.logDir(testInfo);

        try (CoturnServer coturn = CoturnServer.start(logDir);
                IceAdapterProcess host =
                        IceAdapterProcess.start(1, "alice", GAME_ID, logDir, List.of("--force-turn-relay"));
                IceAdapterProcess joiner =
                        IceAdapterProcess.start(2, "bob", GAME_ID, logDir, List.of("--force-turn-relay"))) {
            host.rpc.call("setIceServers", List.of(coturn.iceServer()));
            joiner.rpc.call("setIceServers", List.of(coturn.iceServer()));
            PeerSessions.relayIceMessages(host, () -> joiner);
            PeerSessions.relayIceMessages(joiner, () -> host);

            try (MockGameProcess hostGame = host.startGame(logDir);
                    MockGameProcess joinerGame = joiner.startGame(logDir)) {
                PeerSessions.connect(host, joiner);
                hostGame.awaitTrafficFrom(joiner.playerId, 10, TIMEOUT);
                joinerGame.awaitTrafficFrom(host.playerId, 10, TIMEOUT);

                for (int i = 1; i <= RECONNECTS; i++) {
                    int hostMark = host.rpc.mark();
                    int joinerMark = joiner.rpc.mark();
                    // Joiner first, so its fresh peer is already waiting when the host's new offer arrives.
                    joiner.rpc.call("connectToPeer", host.login, host.playerId, false);
                    host.rpc.call("connectToPeer", joiner.login, joiner.playerId, true);

                    PeerSessions.awaitConnected(host, joiner, true, hostMark, TIMEOUT);
                    PeerSessions.awaitConnected(joiner, host, true, joinerMark, TIMEOUT);
                    assertThat(hostGame.awaitMoreTrafficFrom(joiner.playerId, 20, TIMEOUT))
                            .as("traffic from bob after reconnect " + i)
                            .isPositive();
                    assertThat(joinerGame.awaitMoreTrafficFrom(host.playerId, 20, TIMEOUT))
                            .as("traffic from alice after reconnect " + i)
                            .isPositive();
                }
                assertRelayedThroughTurn(host, joiner);
                assertRelayedThroughTurn(joiner, host);
            }
        }
    }

    private static void assertRelayedThroughTurn(IceAdapterProcess local, IceAdapterProcess remote) throws Exception {
        JsonNode ice = null;
        for (JsonNode relay : PeerSessions.relays(local)) {
            if (relay.path("remote_player_id").asInt() == remote.playerId) {
                ice = relay.path("ice");
            }
        }
        assertThat(ice).as(local.login + "'s relay to " + remote.login).isNotNull();
        assertThat(ice.path("connected").asBoolean()).isTrue();
        assertThat(ice.path("loc_cand_type").asText())
                .as(local.login + "'s local candidate type")
                .isEqualTo("relay");
        assertThat(ice.path("rem_cand_type").asText())
                .as(local.login + "'s remote candidate type")
                .isEqualTo("relay");
    }
}

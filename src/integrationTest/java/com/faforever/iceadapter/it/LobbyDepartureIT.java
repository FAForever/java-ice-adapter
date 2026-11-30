package com.faforever.iceadapter.it;

import static com.faforever.iceadapter.it.PeerSessions.TIMEOUT;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.Timeout;

/**
 * A player leaves a custom game's lobby. The test plays the lobby server and the clients: the leaver's
 * client closes its adapter and game, and every remaining client calls {@code disconnectFromPeer}.
 *
 * <p>The mock game answers the resulting {@code DisconnectFromPeer} as FA's lobby does: {@code
 * Disconnected} with the leaver's id, on the host also {@code ClearSlot} with the leaver's slot, and it
 * plays on with whoever remains. The host gives slots in arrival order, so the second player has slot 2
 * and the third slot 3.
 */
@Timeout(value = 180, unit = TimeUnit.SECONDS)
class LobbyDepartureIT {

    private static final int GAME_ID = 4713;

    // More than the 10 datagrams a progress line can lag, so some crossed after the departure.
    private static final int DATAGRAMS_AFTER_DEPARTURE = 20;

    /** The adapters a lobby server would route ICE messages to, by player id. */
    private final Map<Integer, IceAdapterProcess> inGame = new ConcurrentHashMap<>();

    @Test
    void hostDropsAJoinerWhoLeftAndAcceptsTheNextOne(TestInfo testInfo) throws Exception {
        Path logDir = IntegrationTestSupport.logDir(testInfo);

        try (IceAdapterProcess host = start(1, "alice", logDir);
                MockGameProcess hostGame = host.startGame(logDir)) {
            host.rpc.awaitGpgNetMessage("GameState", "Lobby", TIMEOUT);
            host.rpc.call("hostGame", "monument_valley.v0001");

            try (IceAdapterProcess bob = start(2, "bob", logDir);
                    MockGameProcess bobGame = bob.startGame(logDir)) {
                PeerSessions.join(host, bob);
                hostGame.awaitTrafficFrom(bob.playerId, 10, TIMEOUT);

                int departureMark = host.rpc.mark();
                leave(bob, bobGame);
                PeerSessions.disconnect(host, bob);
                host.rpc.awaitGpgNetMessageSince(departureMark, "ClearSlot", "2", TIMEOUT);
            }

            // The host's lobby stays open, so the next player can take the free slot.
            assertThat(hostGame.process.isAlive())
                    .as("host game after its only joiner left")
                    .isTrue();
            assertThat(PeerSessions.relays(host)).isEmpty();

            try (IceAdapterProcess carol = start(3, "carol", logDir.resolve("carol"));
                    MockGameProcess carolGame = carol.startGame(logDir.resolve("carol"))) {
                PeerSessions.join(host, carol);

                hostGame.awaitTrafficFrom(carol.playerId, 10, TIMEOUT);
                carolGame.awaitTrafficFrom(host.playerId, 10, TIMEOUT);
                assertThat(PeerSessions.relays(host)).hasSize(1);
                PeerSessions.assertRelayConnected(host, carol, true);
                PeerSessions.assertRelayConnected(carol, host, false);
            }
        }
    }

    @Test
    void remainingPlayersKeepTheirConnectionWhenAThirdLeaves(TestInfo testInfo) throws Exception {
        Path logDir = IntegrationTestSupport.logDir(testInfo);

        try (IceAdapterProcess host = start(1, "alice", logDir);
                IceAdapterProcess bob = start(2, "bob", logDir);
                IceAdapterProcess carol = start(3, "carol", logDir);
                MockGameProcess hostGame = host.startGame(logDir);
                MockGameProcess bobGame = bob.startGame(logDir);
                MockGameProcess carolGame = carol.startGame(logDir)) {
            host.rpc.awaitGpgNetMessage("GameState", "Lobby", TIMEOUT);
            host.rpc.call("hostGame", "monument_valley.v0001");
            PeerSessions.join(host, bob);
            PeerSessions.join(host, carol, bob);

            // Every game hears from both others: a full mesh, not only links to the host.
            hostGame.awaitTrafficFrom(bob.playerId, 10, TIMEOUT);
            hostGame.awaitTrafficFrom(carol.playerId, 10, TIMEOUT);
            bobGame.awaitTrafficFrom(host.playerId, 10, TIMEOUT);
            bobGame.awaitTrafficFrom(carol.playerId, 10, TIMEOUT);
            carolGame.awaitTrafficFrom(host.playerId, 10, TIMEOUT);
            carolGame.awaitTrafficFrom(bob.playerId, 10, TIMEOUT);

            int departureMark = host.rpc.mark();
            leave(carol, carolGame);
            PeerSessions.disconnect(host, carol);
            PeerSessions.disconnect(bob, carol);
            host.rpc.awaitGpgNetMessageSince(departureMark, "ClearSlot", "3", TIMEOUT);

            hostGame.awaitMoreTrafficFrom(bob.playerId, DATAGRAMS_AFTER_DEPARTURE, TIMEOUT);
            bobGame.awaitMoreTrafficFrom(host.playerId, DATAGRAMS_AFTER_DEPARTURE, TIMEOUT);
            assertThat(hostGame.gapsFrom(bob.playerId))
                    .as("gaps in traffic from bob")
                    .isZero();
            assertThat(bobGame.gapsFrom(host.playerId))
                    .as("gaps in traffic from alice")
                    .isZero();

            assertThat(PeerSessions.relays(host)).hasSize(1);
            assertThat(PeerSessions.relays(bob)).hasSize(1);
            PeerSessions.assertRelayConnected(host, bob, true);
            PeerSessions.assertRelayConnected(bob, host, false);
        }
    }

    private IceAdapterProcess start(int playerId, String login, Path logDir) throws Exception {
        IceAdapterProcess adapter = IceAdapterProcess.start(playerId, login, GAME_ID, logDir);
        inGame.put(playerId, adapter);
        PeerSessions.relayIceMessages(adapter, inGame::get);
        return adapter;
    }

    /** The leaver's client closes its game and adapter; the lobby server stops routing to it. */
    private void leave(IceAdapterProcess leaver, MockGameProcess leaverGame) throws Exception {
        inGame.remove(leaver.playerId);
        leaverGame.close();
        leaver.close();
    }
}

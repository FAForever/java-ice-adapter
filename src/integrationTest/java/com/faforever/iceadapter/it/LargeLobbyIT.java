package com.faforever.iceadapter.it;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * An 8v8 lobby: sixteen adapters and games on one machine, 120 links, fifteen peers per adapter, over host
 * candidates. Too heavy for every CI run, so it has its own task: {@code ./gradlew largeLobbyIntegrationTest}, with
 * {@code -PlargeLobbySoakMinutes=N} for the length of the soak (2 by default).
 */
@Tag("large-lobby")
class LargeLobbyIT {

    private static final int PLAYERS = 16;

    /** Sixteen adapters share the machine's CPU with sixteen games, so links take longer to come up than alone. */
    private static final Duration JOIN_TIMEOUT = Duration.ofSeconds(90);

    /** How often the soak checks that every link still carries traffic. */
    private static final Duration SOAK_CHECK_INTERVAL = Duration.ofSeconds(30);

    @RegisterExtension
    final Lobby lobby = new Lobby(4718);

    @Test
    @Timeout(value = 15, unit = TimeUnit.MINUTES)
    void sixteenPlayersJoiningOneAfterAnotherReachAFullMesh() throws Exception {
        List<Player> players = startPlayers();
        lobby.host(players.getFirst());
        for (Player joiner : players.subList(1, players.size())) {
            lobby.join(joiner, JOIN_TIMEOUT);
        }

        new Mesh(lobby, players).assertFull("host");
    }

    @Test
    @Timeout(value = 15, unit = TimeUnit.MINUTES)
    void fifteenPlayersJoiningAtOnceReachAFullMesh() throws Exception {
        List<Player> players = startPlayers();
        lobby.host(players.getFirst());
        lobby.joinAtOnce(players.subList(1, players.size()), JOIN_TIMEOUT);

        new Mesh(lobby, players).assertFull("host");
    }

    /** Every bound is a deadline or a {@link Lobby#TIMEOUT}, so the method timeout only has to outlast the soak. */
    @Test
    @Timeout(value = 12, unit = TimeUnit.HOURS)
    void fullLobbyKeepsForwardingWithoutLossOrDisconnects() throws Exception {
        Duration soak = Duration.ofMinutes(Long.getLong("largeLobby.soakMinutes", 2));
        List<Player> players = startPlayers();
        lobby.host(players.getFirst());
        lobby.joinAtOnce(players.subList(1, players.size()), JOIN_TIMEOUT);
        Mesh mesh = new Mesh(lobby, players);
        mesh.awaitTrafficBetweenAll();

        mesh.soak(soak, SOAK_CHECK_INTERVAL);

        mesh.assertFull("host");
    }

    private List<Player> startPlayers() throws Exception {
        List<Player> players = new ArrayList<>();
        for (int i = 1; i <= PLAYERS; i++) {
            players.add(lobby.player("player" + i).start());
        }
        return players;
    }
}

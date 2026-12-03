package com.faforever.iceadapter.it;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Checks over every link of a lobby's players at once, for lobbies too big to check pair by pair by hand. */
final class Mesh {

    /** More than the 10 datagrams a game's progress line can lag behind, so some crossed after the snapshot. */
    private static final int MORE_DATAGRAMS = 20;

    private final Lobby lobby;
    private final List<Player> players;

    Mesh(Lobby lobby, List<Player> players) {
        this.lobby = lobby;
        this.players = List.copyOf(players);
    }

    /** Waits until every game has heard at least a little from every other. */
    void awaitTrafficBetweenAll() throws Exception {
        for (int i = 0; i < players.size(); i++) {
            for (int j = i + 1; j < players.size(); j++) {
                lobby.awaitTrafficBetween(players.get(i), players.get(j));
            }
        }
    }

    /**
     * Waits until every game has heard {@link #MORE_DATAGRAMS} more from every other than it had when called. All
     * counts are read first: {@link Player#awaitMoreTrafficFrom} one link at a time would take two seconds per link,
     * ten minutes for the 240 of a 16-player lobby.
     */
    void awaitMoreTrafficOnEveryLink() throws Exception {
        Map<List<Player>, Long> before = new HashMap<>();
        for (Player local : players) {
            for (Player remote : players) {
                if (local != remote) {
                    before.put(List.of(local, remote), local.game().trafficFrom(remote.id()));
                }
            }
        }
        for (Map.Entry<List<Player>, Long> link : before.entrySet()) {
            Player local = link.getKey().get(0);
            Player remote = link.getKey().get(1);
            local.game().awaitTrafficFrom(remote.id(), link.getValue() + MORE_DATAGRAMS, Lobby.TIMEOUT);
        }
    }

    /**
     * Keeps checking for {@code duration}, every {@code interval}, that every link carries traffic and that no
     * adapter reported a lost connection since the call.
     */
    void soak(Duration duration, Duration interval) throws Exception {
        Mark start = lobby.mark();
        long deadline = System.nanoTime() + duration.toNanos();
        while (System.nanoTime() < deadline) {
            Thread.sleep(Math.min(interval.toMillis(), Math.max(0, (deadline - System.nanoTime()) / 1_000_000)));
            awaitMoreTrafficOnEveryLink();
            for (Player player : players) {
                player.assertNoConnectionLostSince(start);
            }
        }
    }

    /**
     * Every game hears from every other without a lost datagram, and every adapter has exactly one connected peer
     * per other player, offered by the side the lobby told to. With {@code candidateType}, both ends of every
     * selected pair must be of that type; with {@code null}, any pair goes.
     */
    void assertFull(String candidateType) throws Exception {
        awaitTrafficBetweenAll();
        for (Player local : players) {
            assertThat(local.relays()).as(local.login() + ": relays").hasSize(players.size() - 1);
            for (Player remote : players) {
                if (local == remote) {
                    continue;
                }
                assertThat(local.gapsFrom(remote))
                        .as("gaps in traffic from " + remote.login() + " at " + local.login())
                        .isZero();
                if (candidateType != null) {
                    local.link(remote).assertConnectedVia(candidateType);
                } else {
                    local.link(remote).selectedPair();
                }
            }
        }
    }

    /** How many links, seen from the offering side, run over each kind of selected pair, e.g. "host <-> srflx". */
    Map<String, Integer> selectedPairCounts() throws Exception {
        Map<String, Integer> counts = new TreeMap<>();
        for (Player local : players) {
            for (Player remote : players) {
                if (local != remote && lobby.offers(local, remote)) {
                    Link.SelectedPair pair = local.link(remote).selectedPair();
                    counts.merge(pair.localType() + " <-> " + pair.remoteType(), 1, Integer::sum);
                }
            }
        }
        return counts;
    }
}

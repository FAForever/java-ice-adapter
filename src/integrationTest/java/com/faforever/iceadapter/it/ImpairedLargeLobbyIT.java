package com.faforever.iceadapter.it;

import com.faforever.iceadapter.it.NetworkLab.Impairment;
import com.faforever.iceadapter.it.NetworkLab.Nat;
import com.faforever.iceadapter.it.NetworkLab.Site;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * An 8v8 lobby in the network lab: sixteen players on the mix of networks players have, with some latency on every
 * link, all joining at once. Runs with {@code netlabIntegrationTest -PnetlabSlow} (see {@link NetworkLab}). The selected pair of
 * every link is written to {@code selected-pairs.txt} in the run's log directory.
 */
@Tag("netlab")
@Tag("slow")
class ImpairedLargeLobbyIT {

    /** Inside out, as {@link NetworkLab#site(String, Nat...)} takes them; empty for a public address. */
    private static final List<Nat[]> NETWORKS = List.of(
            new Nat[] {Nat.HOME_ROUTER},
            new Nat[] {Nat.HOME_ROUTER},
            new Nat[] {Nat.SYMMETRIC},
            new Nat[] {Nat.HOME_ROUTER},
            new Nat[] {Nat.FULL_CONE},
            new Nat[] {Nat.CARRIER_GRADE},
            new Nat[] {Nat.HOME_ROUTER},
            new Nat[] {Nat.SYMMETRIC},
            new Nat[] {Nat.HOME_ROUTER, Nat.CARRIER_GRADE},
            new Nat[] {Nat.HOME_ROUTER},
            new Nat[] {},
            new Nat[] {Nat.OPEN_ROUTER},
            new Nat[] {Nat.HOME_ROUTER},
            new Nat[] {Nat.SYMMETRIC},
            new Nat[] {Nat.CARRIER_GRADE},
            new Nat[] {Nat.HOME_ROUTER});

    /** Everyone joins at once and some pairs need TURN, all on one machine. */
    private static final Duration JOIN_TIMEOUT = Duration.ofSeconds(120);

    @RegisterExtension
    final Lobby lobby = new Lobby(4720);

    /**
     * Latency on every link, 20 to 100 ms round trip per site. Without loss the mesh has to stay gap-free.
     * {@code -Pit.largeLobby.soakMinutes=N} (default 2) and {@code -Pit.largeLobby.lossPercent=P} (default 0, on
     * every other site) make it a long match on real links.
     */
    @Test
    @Timeout(value = 3, unit = TimeUnit.HOURS)
    void sixteenPlayersOnMixedNetworksReachAFullMeshAndKeepIt() throws Exception {
        Duration soak = Duration.ofMinutes(Long.getLong("largeLobby.soakMinutes", 2));
        double loss = Double.parseDouble(System.getProperty("largeLobby.lossPercent", "0"));
        NetworkLab lab = lobby.networkLab();
        List<Player> players = new ArrayList<>();
        for (int i = 0; i < NETWORKS.size(); i++) {
            String login = "p%02d".formatted(i + 1);
            Site site = lab.site(login, NETWORKS.get(i));
            site.impair(Impairment.of(Duration.ofMillis(20 + 20 * (i % 5)), i % 2 == 0 ? loss : 0));
            players.add(lobby.player(login).at(site).iceServer(lab.iceServer()).start());
        }
        // -Pit.largeLobby.signallingMillis=N: a lobby server that relays every ICE message N ms late.
        Duration signalling = Duration.ofMillis(Long.getLong("largeLobby.signallingMillis", 0));
        for (Player a : players) {
            for (Player b : players) {
                if (a != b) {
                    lobby.signallingFaults().latency(a, b, signalling);
                }
            }
        }
        lobby.host(players.getFirst());
        long joinStart = System.nanoTime();
        try {
            lobby.joinAtOnce(players.subList(1, players.size()), JOIN_TIMEOUT);
        } finally {
            Files.writeString(
                    lobby.logDir().resolve("join-time.txt"),
                    "signalling " + signalling.toMillis() + " ms each way: all links up after "
                            + Duration.ofNanos(System.nanoTime() - joinStart).toMillis() + " ms (or gave up)\n");
        }

        Mesh mesh = new Mesh(lobby, players);
        mesh.awaitTrafficBetweenAll();
        writeSelectedPairs(mesh.selectedPairCounts());
        writeThreadCounts(players, "connected");
        mesh.soak(soak, Duration.ofSeconds(30));
        if (loss == 0) {
            mesh.assertFull(null);
        } else {
            // Lossy links have gaps by design; only the peers have to be complete and connected.
            mesh.awaitTrafficBetweenAll();
        }
        writeThreadCounts(players, "after the soak");
    }

    /**
     * Issue #55: people leaving made ICE "go completely nuts". In a full lobby on mixed networks, three players go
     * (two leave, one crashes and the others hear of it 5 s later) and two of them come back. The links between the
     * players who stayed must never drop, and once the returners are in, the lobby has to be a full mesh again.
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.MINUTES)
    void departuresAndRejoinsInAFullLobbyLeaveTheOthersAlone() throws Exception {
        NetworkLab lab = lobby.networkLab();
        List<Player> players = new ArrayList<>();
        for (int i = 0; i < NETWORKS.size(); i++) {
            String login = "p%02d".formatted(i + 1);
            Site site = lab.site(login, NETWORKS.get(i));
            site.impair(Impairment.of(Duration.ofMillis(20 + 20 * (i % 5)), 0));
            players.add(lobby.player(login).at(site).iceServer(lab.iceServer()).start());
        }
        lobby.host(players.getFirst());
        lobby.joinAtOnce(players.subList(1, players.size()), JOIN_TIMEOUT);
        new Mesh(lobby, players).awaitTrafficBetweenAll();

        Player leaverA = players.get(4);
        Player crasher = players.get(9);
        Player leaverB = players.get(14);
        List<Player> stayers = new ArrayList<>(players);
        stayers.removeAll(List.of(leaverA, crasher, leaverB));
        Mark beforeDepartures = lobby.mark();

        lobby.leave(leaverA);
        lobby.crash(crasher);
        lobby.leave(leaverB);
        Thread.sleep(5000);
        for (Player remaining : lobby.members()) {
            remaining.adapter().control.disconnectFromPeer(crasher.id());
        }
        Player backA = lobby.restart(leaverA);
        Player backCrasher = lobby.restart(crasher);
        lobby.joinWithoutWaiting(backA);
        lobby.joinWithoutWaiting(backCrasher);

        List<Player> members = lobby.members();
        Mesh mesh = new Mesh(lobby, members);
        mesh.awaitTrafficBetweenAll();
        mesh.awaitMoreTrafficOnEveryLink();
        for (Player stayer : stayers) {
            stayer.assertNoConnectionLostToSince(stayers, beforeDepartures);
        }
        mesh.assertFull(null);
    }

    /** How many threads each adapter runs: a lobby this size once ran a container out of them. */
    private void writeThreadCounts(List<Player> players, String when) throws Exception {
        StringBuilder out = new StringBuilder("Adapter threads, " + when + ":\n");
        for (Player player : players) {
            out.append("%5d  %s%n".formatted(player.adapter().process.threadCount(), player.login()));
        }
        Files.writeString(
                lobby.logDir().resolve("adapter-threads.txt"),
                out.append('\n').toString(),
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND);
    }

    private void writeSelectedPairs(Map<String, Integer> counts) throws Exception {
        StringBuilder out = new StringBuilder("Selected pairs, seen from the offering side:\n");
        counts.forEach((pair, count) -> out.append("%4d  %s%n".formatted(count, pair)));
        Files.writeString(lobby.logDir().resolve("selected-pairs.txt"), out.toString());
    }
}

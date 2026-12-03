package com.faforever.iceadapter.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.faforever.iceadapter.it.NetworkLab.Site;
import java.time.Duration;
import java.util.List;

/**
 * Two players, alice hosting and bob joining, on sites of the network lab, for the scenarios in
 * {@link NatTraversalIT}, {@link NetworkChangeIT} and {@link DegradedLinkIT}.
 */
final class LabPair {

    /** Behind NAT, gathering waits on unreachable public STUN servers and pairs may need TURN. */
    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(60);

    /** The adapter's default {@code --echo-timeout-ms}: silence after which it declares a peer lost. */
    static final Duration ECHO_TIMEOUT = Duration.ofSeconds(10);

    /**
     * How long the games sit in the lobby before they launch; the mock game then plays twice that, 90 s, long enough
     * for an outage and the reconnect after it to happen inside the match.
     */
    static final Duration LAUNCH_DELAY = Duration.ofSeconds(45);

    private final Lobby lobby;

    LabPair(Lobby lobby) {
        this.lobby = lobby;
    }

    /**
     * alice at {@code aliceSite} hosts, bob at {@code bobSite} joins, both with the lab's coturn as their ICE server;
     * returns once the link is up and game traffic flows both ways.
     */
    List<Player> connect(NetworkLab lab, Site aliceSite, Site bobSite) throws Exception {
        return connect(lab, aliceSite, bobSite, null);
    }

    /**
     * Connects alice and bob as {@link #connect(NetworkLab, Site, Site)} does and returns once both games are in the
     * match.
     */
    List<Player> connectAndLaunch(NetworkLab lab, Site aliceSite, Site bobSite) throws Exception {
        Mark beforeMatch = lobby.mark();
        List<Player> players = connect(lab, aliceSite, bobSite, LAUNCH_DELAY);
        for (Player player : players) {
            player.awaitFromGame(beforeMatch, GpgNetMessage.GameState.LAUNCHING, LAUNCH_DELAY.plus(Lobby.TIMEOUT));
        }
        lobby.awaitTrafficResumes(players.get(0), players.get(1));
        return players;
    }

    /** Both adapters report the link up again after {@code since}, and game traffic flows again. */
    void awaitReconnected(List<Player> players, Mark since) throws Exception {
        Duration recovery = Duration.ofSeconds(90);
        Player a = players.get(0);
        Player b = players.get(1);
        a.link(b).awaitUp(since, recovery);
        b.link(a).awaitUp(since, recovery);
        lobby.awaitTrafficResumes(a, b);
    }

    /** Keeps checking for {@code duration} that game traffic still flows both ways. */
    void keepForwarding(List<Player> players, Duration duration) throws Exception {
        long deadline = System.nanoTime() + duration.toNanos();
        while (System.nanoTime() < deadline) {
            lobby.awaitTrafficResumes(players.get(0), players.get(1));
            Thread.sleep(5000);
        }
    }

    /** On an unimpaired network, nothing should be lost once the link is up. */
    static void assertForwardingWithoutLoss(List<Player> players) throws Exception {
        Player a = players.get(0);
        Player b = players.get(1);
        a.awaitMoreTrafficFrom(b);
        b.awaitMoreTrafficFrom(a);
        assertThat(a.gapsFrom(b)).as("gaps in traffic from bob at alice").isZero();
        assertThat(b.gapsFrom(a)).as("gaps in traffic from alice at bob").isZero();
    }

    /** With games that launch their match {@code launchAfter} after they got their role, or never for null. */
    private List<Player> connect(NetworkLab lab, Site aliceSite, Site bobSite, Duration launchAfter) throws Exception {
        Player alice = lobby.player("alice")
                .at(aliceSite)
                .iceServer(lab.iceServer())
                .launchAfter(launchAfter)
                .start();
        Player bob = lobby.player("bob")
                .at(bobSite)
                .iceServer(lab.iceServer())
                .launchAfter(launchAfter)
                .start();
        lobby.host(alice);
        lobby.join(bob, CONNECT_TIMEOUT);
        lobby.awaitTrafficBetween(alice, bob);
        return List.of(alice, bob);
    }
}

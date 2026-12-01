package com.faforever.iceadapter.it;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * A connected two-peer session that loses its connection and gets it back.
 *
 * <p>Every recovery here is one a client or the server starts. Without ICE servers the peers only have host
 * candidates, and an ICE module that has already made one connection attempt in the past two minutes stops
 * offering them, so the adapter's own retries cannot succeed offline; {@code TurnRelayIT} covers those. A repeated
 * {@code connectToPeer} replaces the peer, and a fresh peer offers host candidates again.
 */
@Timeout(value = 180, unit = TimeUnit.SECONDS)
class ReconnectIT {

    // The offerer's echo checker gives up on a peer after 10 s without an answer.
    private static final Duration LOSS_DETECTION = Duration.ofSeconds(30);

    private static final Duration ECHO_INTERVAL = Duration.ofSeconds(1);

    // Longer than a crashed player takes to restart and rejoin.
    private static final Duration UNNOTICED = Duration.ofSeconds(60);

    @RegisterExtension
    final Lobby lobby = new Lobby(4712);

    @Test
    void repeatedConnectToPeerRebuildsTheConnection() throws Exception {
        Player alice = lobby.player("alice").start();
        Player bob = lobby.player("bob").start();
        lobby.host(alice);
        lobby.join(bob);
        lobby.awaitTrafficBetween(alice, bob);

        Mark beforeReconnect = lobby.mark();
        lobby.reconnect(alice, bob);

        // The old peers went down before the new ones came up.
        alice.link(bob).awaitDown(beforeReconnect);
        bob.link(alice).awaitDown(beforeReconnect);
        lobby.awaitTrafficResumes(alice, bob);
        alice.link(bob).assertConnectedVia("host");
        bob.link(alice).assertConnectedVia("host");
    }

    @Test
    void hostReconnectsToAJoinerThatCrashedAndRejoined() throws Exception {
        Player alice = lobby.player("alice").start();
        Player bob = lobby.player("bob").start();
        lobby.host(alice);
        lobby.join(bob);
        alice.awaitTrafficFrom(bob);

        Mark beforeCrash = lobby.mark();
        lobby.crash(bob);

        // Nobody tells alice; she has to notice the silence herself.
        alice.link(bob).awaitDown(beforeCrash, LOSS_DETECTION);
        alice.awaitLog("Didn't receive any answer to echo requests");

        Player rejoinedBob = lobby.restart(bob);
        lobby.join(rejoinedBob);

        lobby.awaitTrafficResumes(alice, rejoinedBob);
        alice.link(rejoinedBob).assertConnectedVia("host");
        rejoinedBob.link(alice).assertConnectedVia("host");
    }

    /**
     * Carol crashes and is back before anyone noticed: alice, who offered to her, and bob, whom she offered to, both
     * still have a peer for her that looks connected when the lobby connects them to her new adapter. The repeated
     * {@code connectToPeer} has to replace those stale peers on either side.
     */
    @Test
    void playerWhoCrashedAndRejoinedBeforeAnyoneNoticedIsConnectedToEveryone() throws Exception {
        // Nobody notices the silence before the rejoin: the stale peers must be replaced by the new connectToPeer,
        // not by the echo timeout's own reconnect.
        Player alice = lobby.player("alice").echo(ECHO_INTERVAL, UNNOTICED).start();
        Player bob = lobby.player("bob").echo(ECHO_INTERVAL, UNNOTICED).start();
        Player carol = lobby.player("carol").echo(ECHO_INTERVAL, UNNOTICED).start();
        lobby.host(alice);
        lobby.join(bob);
        lobby.join(carol);
        lobby.awaitTrafficBetween(alice, carol);
        lobby.awaitTrafficBetween(bob, carol);

        Mark beforeCrash = lobby.mark();
        lobby.crash(carol);
        Player rejoinedCarol = lobby.restart(carol);
        alice.assertNoConnectionLostSince(beforeCrash);
        bob.assertNoConnectionLostSince(beforeCrash);
        lobby.join(rejoinedCarol);

        lobby.awaitTrafficResumes(alice, rejoinedCarol);
        lobby.awaitTrafficResumes(bob, rejoinedCarol);
        lobby.awaitTrafficResumes(alice, bob);
        for (Player player : new Player[] {alice, bob, rejoinedCarol}) {
            assertThat(player.relays()).as(player.login() + "'s relays").hasSize(2);
        }
        alice.link(rejoinedCarol).assertConnectedVia("host");
        rejoinedCarol.link(alice).assertConnectedVia("host");
        bob.link(rejoinedCarol).assertConnectedVia("host");
        rejoinedCarol.link(bob).assertConnectedVia("host");
    }

    @Test
    void gameCrashClosesThePeersAndARestartedGameIsAccepted() throws Exception {
        Player alice = lobby.player("alice").start();
        Player bob = lobby.player("bob").start();
        lobby.host(alice);
        lobby.join(bob);
        alice.awaitTrafficFrom(bob);

        Mark beforeCrash = lobby.mark();
        alice.crashGame();

        alice.awaitGameConnection(beforeCrash, false);
        alice.link(bob).awaitDown(beforeCrash);
        // The peer reports the disconnect while it closes; the session drops it right after.
        alice.link(bob).awaitGone();

        // The adapter keeps listening on its GPGNet port, so the client can start the game again.
        MockGameProcess restarted = alice.startGame();
        alice.awaitGameConnection(beforeCrash, true);
        alice.awaitFromGame(beforeCrash, GpgNetMessage.GameState.LOBBY);
        restarted.awaitLobbySocketOn(alice.adapter().lobbyPort);
    }
}

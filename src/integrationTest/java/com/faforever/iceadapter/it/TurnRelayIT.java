package com.faforever.iceadapter.it;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * Two adapters that can only talk through a real coturn server ({@code --force-turn-relay}), so the happy path of
 * ice4j's TURN client is in play: allocation, permissions and channel binds, a connection that comes back after a
 * reconnect, and that every TURN allocation is deleted again when its agent is freed (see {@code AgentUtil}). It
 * does not cover misbehaving TURN servers, permission refusals or races when freeing relayed candidates.
 *
 * <p>Relayed candidates are offered on every attempt, so unlike on host candidates alone ({@code ReconnectIT}) the
 * adapter's own reconnects can succeed here.
 *
 * <p>Skipped when no Docker daemon is available, unless {@code ICE_IT_REQUIRE_TURN} is set (as in CI), which makes
 * that a failure.
 */
@Tag("turn")
@Timeout(value = 240, unit = TimeUnit.SECONDS)
class TurnRelayIT {

    private static final int RECONNECTS = 5;

    // Short, so the offerer notices an outage within seconds rather than the default ten.
    private static final Duration ECHO_INTERVAL = Duration.ofMillis(500);
    private static final Duration ECHO_TIMEOUT = Duration.ofSeconds(3);

    // A retry that falls into the outage waits for candidate gathering to time out and then 5 s more.
    private static final Duration RECOVERY = Duration.ofSeconds(60);

    @RegisterExtension
    final Lobby lobby = new Lobby(4714);

    @Test
    void peersConnectAndForwardGameTrafficThroughTurn() throws Exception {
        CoturnServer coturn = lobby.coturn();
        Player alice = lobby.player("alice").relayOnlyThrough(coturn).start();
        Player bob = lobby.player("bob").relayOnlyThrough(coturn).start();

        lobby.host(alice);
        lobby.join(bob);

        lobby.awaitTrafficBetween(alice, bob);
        alice.link(bob).assertConnectedVia("relay");
        bob.link(alice).assertConnectedVia("relay");

        lobby.closeAllPlayers();
        assertAllocationsDeleted(coturn);
    }

    /**
     * Replaces the peer five times in a row, each time freeing the old agent and its relayed candidates, and checks
     * that the connection comes back and carries traffic every time.
     *
     * <p>This does <em>not</em> reliably catch the ice4j {@code Agent.free()} deadlock on relayed candidates
     * (jitsi/ice4j#320, fixed in 3.2). With the media-stream-first workaround removed on ice4j 3.0-66, this test and
     * a variant that reconnected mid-ICE under a flood of game traffic (about 500 frees per run) still passed. The
     * allocation check at the end of the test does catch a plain {@code agent.free()} on 3.2, which leaves
     * allocations on the server.
     */
    @Test
    void repeatedReconnectsThroughTurnRebuildTheConnection() throws Exception {
        CoturnServer coturn = lobby.coturn();
        Player alice = lobby.player("alice").relayOnlyThrough(coturn).start();
        Player bob = lobby.player("bob").relayOnlyThrough(coturn).start();
        lobby.host(alice);
        lobby.join(bob);
        lobby.awaitTrafficBetween(alice, bob);

        for (int i = 1; i <= RECONNECTS; i++) {
            lobby.reconnect(alice, bob);
            lobby.awaitTrafficResumes(alice, bob);
        }
        alice.link(bob).assertConnectedVia("relay");
        bob.link(alice).assertConnectedVia("relay");

        lobby.closeAllPlayers();
        assertAllocationsDeleted(coturn);
    }

    /**
     * The TURN server stops answering long enough for the offerer's echo checker to give up, then comes back. Nobody
     * calls {@code connectToPeer}: the offerer re-offers on its own, the answerer replaces its agent on the new
     * offer, and the game traffic flows again.
     */
    @Test
    void offererRestoresTheConnectionAfterATurnOutage() throws Exception {
        CoturnServer coturn = lobby.coturn();
        Player alice = lobby.player("alice")
                .relayOnlyThrough(coturn)
                .echo(ECHO_INTERVAL, ECHO_TIMEOUT)
                .start();
        Player bob = lobby.player("bob")
                .relayOnlyThrough(coturn)
                .echo(ECHO_INTERVAL, ECHO_TIMEOUT)
                .start();
        lobby.host(alice);
        lobby.join(bob);
        lobby.awaitTrafficBetween(alice, bob);

        Mark beforeOutage = lobby.mark();
        coturn.pause();
        alice.link(bob).awaitDown(beforeOutage);
        alice.awaitLog("Didn't receive any answer to echo requests");

        // Nothing can reconnect while coturn is frozen, so everything after this mark is the recovery.
        Mark afterLoss = lobby.mark();
        coturn.unpause();

        alice.link(bob).awaitUp(afterLoss, RECOVERY);
        bob.link(alice).awaitUp(afterLoss, RECOVERY);
        lobby.awaitTrafficResumes(alice, bob);
        alice.link(bob).assertConnectedVia("relay");
        bob.link(alice).assertConnectedVia("relay");
    }

    /** Every agent was freed by now, so each TURN allocation must have been deleted instead of left to expire. */
    private static void assertAllocationsDeleted(CoturnServer coturn) throws Exception {
        CoturnServer.AllocationCounts counts = coturn.awaitAllocationsDeleted(Duration.ofSeconds(15));
        assertThat(counts.allocated()).as("TURN allocations granted").isPositive();
        assertThat(counts.deleted())
                .as("TURN allocations deleted again by a zero-lifetime refresh, of " + counts.allocated() + " granted")
                .isEqualTo(counts.allocated());
    }
}

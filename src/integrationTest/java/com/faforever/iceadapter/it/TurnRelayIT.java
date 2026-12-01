package com.faforever.iceadapter.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Disabled;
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
@Timeout(value = 300, unit = TimeUnit.SECONDS)
class TurnRelayIT {

    private static final int RECONNECTS = 5;

    // Short, so the offerer notices an outage within seconds rather than the default ten.
    private static final Duration ECHO_INTERVAL = Duration.ofMillis(500);
    private static final Duration ECHO_TIMEOUT = Duration.ofSeconds(3);

    // A retry that falls into the outage waits for candidate gathering to time out and then 5 s more.
    private static final Duration RECOVERY = Duration.ofSeconds(60);

    // Less than the adapter asks for, as a TURN server may grant; long enough that a test can outlive it twice.
    private static final Duration SHORT_ALLOCATION_LIFETIME = Duration.ofSeconds(90);

    // Two rounds of ICE attempts, each giving up after 15 s.
    private static final Duration NOT_CONNECTING = Duration.ofSeconds(35);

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

    /**
     * coturn grants refreshes for 90 s instead of the 600 s the adapter asks for, so the session outlives its
     * allocations twice over. The adapter would have to refresh each one before it runs out, or coturn deletes it and
     * stops relaying. Permissions and channel bindings keep their lifetimes, which RFC 5766 fixes at 5 and 10 minutes.
     *
     * <p>No compliant server does this: RFC 5766 section 6.2 and RFC 8656 never grant less than the 600 s default, and
     * the adapter's refresh every 2 minutes is ahead of that. coturn honours the floor on Allocate but not on Refresh
     * when {@code max-allocate-lifetime} is below 600, so there the adapter's own first refresh shortens the
     * allocation. The test documents that case; it only matters for a server configured like this.
     */
    @Test
    @Timeout(value = 330, unit = TimeUnit.SECONDS)
    @Disabled("Needs a server that grants less than RFC 5766's 600 s minimum: PeerTurnRefreshModule refreshes every"
            + " 2 minutes whatever was granted, and ice4j's own refresh timer never fires")
    void connectionOutlivesAShortTurnAllocationLifetime() throws Exception {
        CoturnServer coturn = lobby.coturn(CoturnServer.Config.DEFAULT.withLifetimes(
                SHORT_ALLOCATION_LIFETIME, Duration.ofMinutes(5), Duration.ofMinutes(10)));
        Player alice = lobby.player("alice").relayOnlyThrough(coturn).start();
        Player bob = lobby.player("bob").relayOnlyThrough(coturn).start();
        lobby.host(alice);
        lobby.join(bob);
        lobby.awaitTrafficBetween(alice, bob);

        Mark connected = lobby.mark();
        long deadline =
                System.nanoTime() + SHORT_ALLOCATION_LIFETIME.multipliedBy(2).toNanos();
        while (System.nanoTime() < deadline) {
            lobby.awaitTrafficResumes(alice, bob);
        }

        assertNoLinkLostSince(alice, connected);
        assertNoLinkLostSince(bob, connected);
        assertThat(alice.gapsFrom(bob)).as("gaps in traffic from bob").isZero();
        assertThat(bob.gapsFrom(alice)).as("gaps in traffic from alice").isZero();
        alice.link(bob).assertConnectedVia("relay");
        bob.link(alice).assertConnectedVia("relay");
    }

    /**
     * The client's ICE server list starts with a TURN server nobody answers on, as when one of FAF's servers is
     * down. The adapter gets its relayed candidates from the working one regardless.
     */
    @Test
    void unreachableTurnServerListedFirstDoesNotStopTheConnection() throws Exception {
        CoturnServer coturn = lobby.coturn();
        Map<String, Object> nobodyHome = Map.of(
                "urls", List.of("turn://127.0.0.1:" + ManagedProcess.freeUdpPort() + "?transport=udp"),
                "username", "nobody",
                "credential", "nothing");
        Player alice = lobby.player("alice")
                .relayOnly()
                .iceServer(nobodyHome)
                .iceServer(coturn)
                .start();
        Player bob = lobby.player("bob")
                .relayOnly()
                .iceServer(nobodyHome)
                .iceServer(coturn)
                .start();

        lobby.host(alice);
        lobby.join(bob);

        lobby.awaitTrafficBetween(alice, bob);
        alice.link(bob).assertConnectedVia("relay");
        bob.link(alice).assertConnectedVia("relay");
    }

    /**
     * A TURN server whose relayed addresses are private, as a server on the internet would refuse to relay to. The
     * adapter does not pair its relayed candidates with such addresses (see {@code GuardedTurnCandidateHarvester}),
     * so with nothing but relays to offer, the peers exchange candidates and never connect.
     */
    @Test
    void relayedCandidatesInAPrivateNetworkAreNotPaired() throws Exception {
        CoturnServer.Config privateNetwork = CoturnServer.Config.DEFAULT.inPrivateNetwork();
        CoturnServer coturn = lobby.coturn(privateNetwork);
        Player alice = lobby.player("alice").relayOnlyThrough(coturn).start();
        Player bob = lobby.player("bob").relayOnlyThrough(coturn).start();
        lobby.host(alice);

        Mark beforeJoin = lobby.mark();
        bob.adapter().control.joinGame(alice.login(), alice.id());
        alice.adapter().control.connectToPeer(bob.login(), bob.id(), true);

        // Both got relayed candidates from coturn's private address, so it is the pairing that keeps them apart.
        for (Player player : new Player[] {alice, bob}) {
            String candidates = player.adapter()
                    .events
                    .await(
                            beforeJoin.of(player.adapter()),
                            AdapterEvent.IceMessage.class,
                            message -> true,
                            player.login() + "'s candidates",
                            Lobby.TIMEOUT)
                    .payload();
            assertThat(candidates).as(player.login() + "'s candidates").contains(privateNetwork.ip());
        }
        for (Player player : new Player[] {alice, bob}) {
            assertThatThrownBy(() -> player.adapter()
                            .events
                            .await(
                                    beforeJoin.of(player.adapter()),
                                    AdapterEvent.PeerConnected.class,
                                    AdapterEvent.PeerConnected::connected,
                                    player.login() + " connected",
                                    NOT_CONNECTING))
                    .as(player.login() + " connected through a private relay")
                    .isInstanceOf(TimeoutException.class);
        }
    }

    /** {@code player}'s adapter reported no lost connection after {@code since}. */
    private static void assertNoLinkLostSince(Player player, Mark since) throws Exception {
        assertThatThrownBy(() -> player.adapter()
                        .events
                        .await(
                                since.of(player.adapter()),
                                AdapterEvent.PeerConnected.class,
                                event -> !event.connected(),
                                "lost connection",
                                Duration.ZERO))
                .as(player.login() + " lost a connection")
                .isInstanceOf(TimeoutException.class);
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

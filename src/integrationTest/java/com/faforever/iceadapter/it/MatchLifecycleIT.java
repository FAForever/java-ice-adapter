package com.faforever.iceadapter.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.faforever.iceadapter.it.GpgNetMessage.GameEnded;
import com.faforever.iceadapter.it.GpgNetMessage.GameState;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * Two players who leave the lobby and play a match: each game launches on its own timer, reports {@code GameState
 * Launching}, plays for twice the launch delay, reports its results, {@code GameEnded} and {@code GameState Ended},
 * and exits.
 *
 * <p>The delay has to leave time for the joiner to connect before the host launches: from then on the host's adapter
 * refuses to connect to anyone.
 */
@Timeout(value = 150, unit = TimeUnit.SECONDS)
class MatchLifecycleIT {

    private static final Duration LAUNCH_DELAY = Duration.ofSeconds(10);

    // Both launch delays, the match of twice the delay, and some slack.
    private static final Duration MATCH = Duration.ofSeconds(60);

    @RegisterExtension
    final Lobby lobby = new Lobby(4717);

    @Test
    void matchPlaysOutAndTheAdapterDropsItsPeersOnceTheGameHasExited() throws Exception {
        Player alice = lobby.player("alice").launchAfter(LAUNCH_DELAY).start();
        Player bob = lobby.player("bob").launchAfter(LAUNCH_DELAY).start();
        Mark beforeMatch = lobby.mark();
        lobby.host(alice);
        lobby.join(bob);

        alice.awaitFromGame(beforeMatch, GameState.LAUNCHING);
        bob.awaitFromGame(beforeMatch, GameState.LAUNCHING);
        // Traffic flows on through the match, not only in the lobby.
        lobby.awaitTrafficResumes(alice, bob);

        for (Player player : new Player[] {alice, bob}) {
            player.awaitFromGame(beforeMatch, new GameEnded());
            player.awaitFromGame(beforeMatch, GameState.ENDED);
            assertThat(player.game().awaitExit(MATCH))
                    .as(player.login() + "'s game exit code")
                    .isZero();
            player.awaitGameConnection(beforeMatch, false);
            player.link(player == alice ? bob : alice).awaitGone();
            // The adapter stays up for the client to quit it, or to start the next game.
            assertThat(player.adapter().process.isAlive())
                    .as(player.login() + "'s adapter after the match")
                    .isTrue();
        }
    }

    /**
     * Once the game is launching, the adapter keeps a connection it has even when told to connect again: a match in
     * progress has no lobby to rejoin.
     */
    @Test
    void connectToPeerDuringTheMatchLeavesTheConnectionAlone() throws Exception {
        Player alice = lobby.player("alice").launchAfter(LAUNCH_DELAY).start();
        Player bob = lobby.player("bob").launchAfter(LAUNCH_DELAY).start();
        Mark beforeMatch = lobby.mark();
        lobby.host(alice);
        lobby.join(bob);
        alice.awaitFromGame(beforeMatch, GameState.LAUNCHING);

        Mark beforeConnect = lobby.mark();
        alice.adapter().control.connectToPeer(bob.login(), bob.id(), true);

        alice.awaitLog("Not connecting: the game is Launching");
        lobby.awaitTrafficResumes(alice, bob);
        alice.link(bob).assertConnectedVia("host");
        bob.link(alice).assertConnectedVia("host");
        assertNoPeerEventsSince(alice, beforeConnect);
    }

    /**
     * The client goes away while the match runs, as when the FAF client crashes. The adapter must not take the match
     * down with it: it stays up, and the games play the match to the end through it.
     */
    @Test
    void adapterKeepsTheMatchRunningWhenTheClientConnectionDrops() throws Exception {
        Player alice = lobby.player("alice").launchAfter(LAUNCH_DELAY).start();
        Player bob = lobby.player("bob").launchAfter(LAUNCH_DELAY).start();
        Mark beforeMatch = lobby.mark();
        lobby.host(alice);
        lobby.join(bob);
        alice.awaitFromGame(beforeMatch, GameState.LAUNCHING);

        alice.adapter().rpc.abort();

        alice.awaitLog("Lost the connection to the FAF client while the game runs, so the adapter keeps running");
        // It shows its info window instead, to tell the player it stays. The jar CI builds has no JavaFX, and
        // without a display JavaFX can't start, so here the attempt ends in one of these two lines.
        alice.awaitLog("Could not create debug window, no JavaFX found|DebugWindows stopped");
        lobby.awaitTrafficResumes(alice, bob);
        assertThat(alice.game().awaitExit(MATCH)).as("alice's game exit code").isZero();
        assertThat(alice.adapter().process.isAlive())
                .as("alice's adapter after the match")
                .isTrue();
        // Checked last, long after the window attempt, so an exception it threw has made it into the log.
        assertThat(alice.adapter().process.findLine(Pattern.compile("Exception in thread")))
                .as("uncaught exception in alice's adapter")
                .isEmpty();
    }

    /** {@code player}'s adapter reported no peer going up or down after {@code since}. */
    private static void assertNoPeerEventsSince(Player player, Mark since) throws Exception {
        try {
            AdapterEvent.PeerConnected event = player.adapter()
                    .events
                    .await(
                            since.of(player.adapter()),
                            AdapterEvent.PeerConnected.class,
                            e -> true,
                            "peer event",
                            Duration.ZERO);
            throw new AssertionError(player.login() + "'s adapter reported " + event);
        } catch (TimeoutException expected) {
            // None, as it should be.
        }
    }
}

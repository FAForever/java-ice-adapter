package com.faforever.iceadapter.it;

import com.faforever.iceadapter.it.NetworkLab.Nat;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * A process that does not run for a while, rather than a network that fails: a PC that stalls while the game loads,
 * a long GC pause, a laptop that sleeps. Issue #57 reports disconnects 5–10 s after launch, suspected CPU or thread
 * starvation. The adapter or game is stopped with {@code SIGSTOP} and resumed with {@code SIGCONT} during a running
 * match, two players behind home routers; alice hosts and offers. Each run writes the pairs selected after the freeze
 * to {@code pairs.txt}. Runs in the network lab ({@link NetworkLab}).
 */
@Tag("netlab")
@Timeout(value = 6, unit = TimeUnit.MINUTES)
class FreezeIT {

    /** Lobby wait before the match; the mock game then plays twice that, 90 s. */
    private static final Duration LAUNCH_DELAY = Duration.ofSeconds(45);

    /** The adapter's default echo timeout. */
    private static final Duration ECHO_TIMEOUT = Duration.ofSeconds(10);

    private static final Duration RECOVERY = Duration.ofSeconds(60);

    @RegisterExtension
    final Lobby lobby = new Lobby(4726);

    @Test
    void offerersAdapterFrozenLongerThanTheEchoTimeoutRecovers() throws Exception {
        List<Player> players = launch();

        players.get(0).adapter().process.freeze(ECHO_TIMEOUT.plusSeconds(3));

        awaitTrafficBothWays(players, RECOVERY);
        writePairs(players, "after freezing alice's adapter for 13 s");
    }

    @Test
    void answerersAdapterFrozenLongerThanTheEchoTimeoutRecovers() throws Exception {
        List<Player> players = launch();

        players.get(1).adapter().process.freeze(ECHO_TIMEOUT.plusSeconds(3));

        awaitTrafficBothWays(players, RECOVERY);
        writePairs(players, "after freezing bob's adapter for 13 s");
    }

    @Test
    void adapterFrozenShorterThanTheEchoTimeoutLeavesTheConnectionAlone() throws Exception {
        List<Player> players = launch();

        Mark before = lobby.mark();
        players.get(0).adapter().process.freeze(ECHO_TIMEOUT.dividedBy(2));

        awaitTrafficBothWays(players, Lobby.TIMEOUT);
        for (Player player : players) {
            player.assertNoConnectionLostSince(before);
        }
    }

    /** The game itself stalls (loading, a hitch); the adapter runs on. The game's traffic has to resume after. */
    @Test
    void gameFrozenForFifteenSecondsCarriesOnAfterwards() throws Exception {
        List<Player> players = launch();

        Mark before = lobby.mark();
        players.get(1).game().process.freeze(Duration.ofSeconds(15));

        awaitTrafficBothWays(players, Lobby.TIMEOUT);
        for (Player player : players) {
            player.assertNoConnectionLostSince(before);
        }
    }

    /** Both adapters stall at once, as on two PCs when the match starts. */
    @Test
    void bothAdaptersFrozenAtOnceRecover() throws Exception {
        List<Player> players = launch();

        FutureTask<Void> other = new FutureTask<>(() -> {
            players.get(1).adapter().process.freeze(ECHO_TIMEOUT.plusSeconds(3));
            return null;
        });
        Thread.ofVirtual().start(other);
        players.get(0).adapter().process.freeze(ECHO_TIMEOUT.plusSeconds(3));
        // Fails the test if bob's freeze did.
        other.get();

        awaitTrafficBothWays(players, RECOVERY);
        writePairs(players, "after freezing both adapters for 13 s");
    }

    /** alice hosts, bob joins, both behind home routers; returns once the match runs and traffic flows. */
    private List<Player> launch() throws Exception {
        NetworkLab lab = lobby.networkLab();
        Player alice = lobby.player("alice")
                .at(lab.site("alice", Nat.HOME_ROUTER))
                .iceServer(lab.iceServer())
                .launchAfter(LAUNCH_DELAY)
                .start();
        Player bob = lobby.player("bob")
                .at(lab.site("bob", Nat.HOME_ROUTER))
                .iceServer(lab.iceServer())
                .launchAfter(LAUNCH_DELAY)
                .start();
        Mark beforeMatch = lobby.mark();
        lobby.host(alice);
        lobby.join(bob, Duration.ofSeconds(60));
        for (Player player : List.of(alice, bob)) {
            player.awaitFromGame(beforeMatch, GpgNetMessage.GameState.LAUNCHING, LAUNCH_DELAY.plus(Lobby.TIMEOUT));
        }
        awaitTrafficBothWays(List.of(alice, bob), Lobby.TIMEOUT);
        return List.of(alice, bob);
    }

    private static void awaitTrafficBothWays(List<Player> players, Duration timeout) throws Exception {
        Player a = players.get(0);
        Player b = players.get(1);
        long aHad = a.game().trafficFrom(b.id());
        long bHad = b.game().trafficFrom(a.id());
        a.game().awaitTrafficFrom(b.id(), aHad + 20, timeout);
        b.game().awaitTrafficFrom(a.id(), bHad + 20, timeout);
    }

    private void writePairs(List<Player> players, String when) throws Exception {
        Files.writeString(
                lobby.logDir().resolve("pairs.txt"),
                when + ": alice " + players.get(0).link(players.get(1)).selectedPair() + "\n",
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND);
    }
}

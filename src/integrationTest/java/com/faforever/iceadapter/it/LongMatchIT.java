package com.faforever.iceadapter.it;

import com.faforever.iceadapter.it.NetworkLab.Impairment;
import com.faforever.iceadapter.it.NetworkLab.Nat;
import com.faforever.iceadapter.it.NetworkLab.Site;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.LocalTime;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * A match as long as real ones, on links that lose a little: everything that only happens every few minutes gets its
 * turn, above all the TURN refreshes a relayed link needs (permissions every 5 minutes, channel bindings and the
 * allocation every 10, coturn's defaults), and each can be lost. Two players, checked every 30 s for traffic both ways
 * and no lost connection; {@code -Pit.longMatch.minutes=N} sets the length (default 15). Each check is logged to
 * {@code checks.txt}. Runs in the network lab ({@link NetworkLab}), and only with {@code -PnetlabSlow}.
 */
@Tag("netlab")
@Tag("slow")
@Timeout(value = 3, unit = TimeUnit.HOURS)
class LongMatchIT {

    private static final Duration LENGTH = Duration.ofMinutes(Long.getLong("longMatch.minutes", 15));

    @RegisterExtension
    final Lobby lobby = new Lobby(4727);

    /** Both behind symmetric NATs, so the link is relayed; 2 % loss on both players and on the TURN server. */
    @Test
    void relayedLinkHoldsForAWholeMatchOverLossyLinks() throws Exception {
        NetworkLab lab = lobby.networkLab();
        Site alice = lab.site("alice", Nat.SYMMETRIC);
        Site bob = lab.site("bob", Nat.SYMMETRIC);
        Impairment lossy = Impairment.of(Duration.ofMillis(80), 2);
        alice.impair(lossy);
        bob.impair(lossy);
        lab.turnUplink().impair(Impairment.of(Duration.ofMillis(20), 2));

        holdFor(lab, alice, bob, true);
    }

    /**
     * Both behind home routers, which can connect directly; 2 % loss and some jitter. Which pair ICE ends up with
     * varies (a lost direct check lets the relayed pair win), so it is only logged.
     */
    @Test
    void directLinkHoldsForAWholeMatchOverLossyLinks() throws Exception {
        NetworkLab lab = lobby.networkLab();
        Site alice = lab.site("alice", Nat.HOME_ROUTER);
        Site bob = lab.site("bob", Nat.HOME_ROUTER);
        Impairment lossy = new Impairment(Duration.ofMillis(80), Duration.ofMillis(10), 2);
        alice.impair(lossy);
        bob.impair(lossy);

        holdFor(lab, alice, bob, null);
    }

    /** {@code relayed}: whether the link must be relayed, or {@code null} for either. */
    private void holdFor(NetworkLab lab, Site aliceSite, Site bobSite, Boolean relayed) throws Exception {
        Player alice =
                lobby.player("alice").at(aliceSite).iceServer(lab.iceServer()).start();
        Player bob = lobby.player("bob").at(bobSite).iceServer(lab.iceServer()).start();
        lobby.host(alice);
        lobby.join(bob, Duration.ofSeconds(60));
        lobby.awaitTrafficBetween(alice, bob);
        Link.SelectedPair pair = alice.link(bob).selectedPair();
        log("connected: " + pair);
        if (relayed != null && pair.relayed() != relayed) {
            throw new AssertionError("expected " + (relayed ? "a relayed" : "a direct") + " link, got " + pair);
        }

        Mark start = lobby.mark();
        long deadline = System.nanoTime() + LENGTH.toNanos();
        while (System.nanoTime() < deadline) {
            Thread.sleep(30_000);
            new Mesh(lobby, List.of(alice, bob)).awaitMoreTrafficOnEveryLink();
            alice.assertNoConnectionLostSince(start);
            bob.assertNoConnectionLostSince(start);
            log("ok, gaps alice<-bob " + alice.gapsFrom(bob) + ", bob<-alice " + bob.gapsFrom(alice));
        }
    }

    private void log(String line) throws Exception {
        Files.writeString(
                lobby.logDir().resolve("checks.txt"),
                LocalTime.now() + "  " + line + "\n",
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND);
    }
}

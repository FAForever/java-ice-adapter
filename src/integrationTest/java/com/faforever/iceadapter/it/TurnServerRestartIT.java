package com.faforever.iceadapter.it;

import com.faforever.iceadapter.it.NetworkLab.Nat;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * FAF's TURN server restarts (maintenance, a deploy, a crash) while a game runs: every allocation is gone, so a
 * relayed link's relay addresses no longer exist. The adapters have to notice and build a new relayed link. Two
 * players behind symmetric NATs, so they can only connect through TURN. Runs in the network lab ({@link NetworkLab}).
 */
@Tag("netlab")
@Timeout(value = 5, unit = TimeUnit.MINUTES)
class TurnServerRestartIT {

    private static final Duration RECOVERY = Duration.ofSeconds(90);

    @RegisterExtension
    final Lobby lobby = new Lobby(4729);

    @Test
    void relayedLinkComesBackAfterTheTurnServerRestarts() throws Exception {
        NetworkLab lab = lobby.networkLab();
        List<Player> players = connect(lab);

        lab.restartTurnServer(Duration.ofSeconds(5));

        awaitTrafficBothWays(players, RECOVERY);
    }

    /** Restarted quicker than the echo timeout: the adapters may not even notice before the relay is back. */
    @Test
    void relayedLinkComesBackAfterAQuickTurnServerRestart() throws Exception {
        NetworkLab lab = lobby.networkLab();
        List<Player> players = connect(lab);

        lab.restartTurnServer(Duration.ofMillis(500));

        awaitTrafficBothWays(players, RECOVERY);
    }

    private List<Player> connect(NetworkLab lab) throws Exception {
        Player alice = lobby.player("alice")
                .at(lab.site("alice", Nat.SYMMETRIC))
                .iceServer(lab.iceServer())
                .start();
        Player bob = lobby.player("bob")
                .at(lab.site("bob", Nat.SYMMETRIC))
                .iceServer(lab.iceServer())
                .start();
        lobby.host(alice);
        lobby.join(bob, Duration.ofSeconds(60));
        lobby.awaitTrafficBetween(alice, bob);
        if (!alice.link(bob).selectedPair().relayed()) {
            throw new AssertionError("expected a relayed link between two symmetric NATs");
        }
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
}

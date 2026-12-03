package com.faforever.iceadapter.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.faforever.iceadapter.it.NetworkLab.Impairment;
import com.faforever.iceadapter.it.NetworkLab.Nat;
import com.faforever.iceadapter.it.NetworkLab.Site;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * Two players on bad lines: slow and lossy, jittery enough to reorder packets, or with trouble at the TURN server.
 * They stay connected. Runs only in the network lab container: {@code src/integrationTest/netlab/run.sh}.
 */
@Tag("netlab")
@Timeout(value = 5, unit = TimeUnit.MINUTES)
class DegradedLinkIT {

    @RegisterExtension
    final Lobby lobby = new Lobby(4734);

    private final LabPair pair = new LabPair(lobby);

    /** A symmetric NAT on a slow, lossy link, facing a home router. */
    @Test
    void symmetricNatOnASlowLossyLinkStaysConnectedToAHomeRouter() throws Exception {
        NetworkLab lab = lobby.networkLab();
        Site alice = lab.site("alice", Nat.SYMMETRIC);
        alice.impair(Impairment.of(Duration.ofMillis(200), 3));
        List<Player> players = pair.connect(lab, alice, lab.site("bob", Nat.HOME_ROUTER));

        Mark connected = lobby.mark();
        pair.keepForwarding(players, Duration.ofSeconds(60));
        for (Player player : players) {
            player.assertNoConnectionLostSince(connected);
        }
    }

    @Test
    void jitterThatReordersPacketsLeavesTheConnectionAlone() throws Exception {
        NetworkLab lab = lobby.networkLab();
        Site alice = lab.site("alice", Nat.HOME_ROUTER);
        Site bob = lab.site("bob", Nat.HOME_ROUTER);
        Impairment jittery = new Impairment(Duration.ofMillis(100), Duration.ofMillis(80), 0);
        alice.impair(jittery);
        bob.impair(jittery);
        List<Player> players = pair.connect(lab, alice, bob);

        Mark connected = lobby.mark();
        pair.keepForwarding(players, Duration.ofSeconds(60));
        for (Player player : players) {
            player.assertNoConnectionLostSince(connected);
        }
    }

    /** A pair that does not need TURN must not notice when TURN goes away. */
    @Test
    void directConnectionSurvivesATurnOutage() throws Exception {
        NetworkLab lab = lobby.networkLab();
        List<Player> players = pair.connect(lab, lab.site("alice", Nat.HOME_ROUTER), lab.site("bob", Nat.HOME_ROUTER));
        assertThat(players.get(0).link(players.get(1)).selectedPair().relayed())
                .as("relayed")
                .isFalse();

        Mark beforeOutage = lobby.mark();
        lab.turnUplink().cut();
        pair.keepForwarding(players, LabPair.ECHO_TIMEOUT.multipliedBy(2));
        lab.turnUplink().restore();

        for (Player player : players) {
            player.assertNoConnectionLostSince(beforeOutage);
        }
    }

    @Test
    void relayedConnectionStaysUpOverASlowLossyTurnLink() throws Exception {
        NetworkLab lab = lobby.networkLab();
        lab.turnUplink().impair(Impairment.of(Duration.ofMillis(100), 3));
        List<Player> players = pair.connect(lab, lab.site("alice", Nat.SYMMETRIC), lab.site("bob", Nat.SYMMETRIC));
        assertThat(players.get(0).link(players.get(1)).selectedPair().relayed())
                .as("relayed")
                .isTrue();

        Mark connected = lobby.mark();
        pair.keepForwarding(players, Duration.ofSeconds(60));
        for (Player player : players) {
            player.assertNoConnectionLostSince(connected);
        }
    }
}

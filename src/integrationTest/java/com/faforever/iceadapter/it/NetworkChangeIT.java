package com.faforever.iceadapter.it;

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
 * Two connected players whose network changes under them: outages shorter and longer than the echo timeout, in the
 * lobby and in the match, and new public or LAN addresses. Runs only in the network lab container:
 * {@code src/integrationTest/netlab/run.sh}.
 */
@Tag("netlab")
@Timeout(value = 5, unit = TimeUnit.MINUTES)
class NetworkChangeIT {

    @RegisterExtension
    final Lobby lobby = new Lobby(4733);

    private final LabPair pair = new LabPair(lobby);

    @Test
    void outageShorterThanTheEchoTimeoutLeavesTheConnectionAlone() throws Exception {
        NetworkLab lab = lobby.networkLab();
        Site alice = lab.site("alice", Nat.HOME_ROUTER);
        List<Player> players = pair.connect(lab, alice, lab.site("bob", Nat.HOME_ROUTER));

        Mark beforeOutage = lobby.mark();
        alice.cut();
        Thread.sleep(LabPair.ECHO_TIMEOUT.dividedBy(2).toMillis());
        alice.restore();

        lobby.awaitTrafficResumes(players.get(0), players.get(1));
        for (Player player : players) {
            player.assertNoConnectionLostSince(beforeOutage);
        }
    }

    @Test
    void outageLongerThanTheEchoTimeoutIsRecoveredByReconnecting() throws Exception {
        NetworkLab lab = lobby.networkLab();
        Site alice = lab.site("alice", Nat.HOME_ROUTER);
        List<Player> players = pair.connect(lab, alice, lab.site("bob", Nat.HOME_ROUTER));
        Player host = players.get(0);
        Player joiner = players.get(1);

        Mark beforeOutage = lobby.mark();
        alice.cut();
        // Both sides notice within the echo timeout; the outage lasts twice that.
        host.link(joiner).awaitDown(beforeOutage, LabPair.ECHO_TIMEOUT.multipliedBy(2));
        joiner.link(host).awaitDown(beforeOutage, LabPair.ECHO_TIMEOUT.multipliedBy(2));
        Thread.sleep(LabPair.ECHO_TIMEOUT.toMillis());
        Mark restored = lobby.mark();
        alice.restore();

        // The offerer reconnects on its own; nobody tells it to.
        Duration recovery = Duration.ofSeconds(90);
        host.link(joiner).awaitUp(restored, recovery);
        joiner.link(host).awaitUp(restored, recovery);
        lobby.awaitTrafficResumes(host, joiner);
    }

    /** A drop that hurts: in the match, not in the lobby. */
    @Test
    void outageDuringTheMatchIsRecoveredByReconnecting() throws Exception {
        NetworkLab lab = lobby.networkLab();
        Site alice = lab.site("alice", Nat.HOME_ROUTER);
        List<Player> players = pair.connectAndLaunch(lab, alice, lab.site("bob", Nat.HOME_ROUTER));

        Mark beforeOutage = lobby.mark();
        alice.cut();
        Thread.sleep(LabPair.ECHO_TIMEOUT.multipliedBy(2).toMillis());
        // Restore only once both sides declared the link lost, so a late echo check cannot skip the reconnect.
        players.get(0).link(players.get(1)).awaitDown(beforeOutage, LabPair.ECHO_TIMEOUT);
        players.get(1).link(players.get(0)).awaitDown(beforeOutage, LabPair.ECHO_TIMEOUT);
        alice.restore();

        pair.awaitReconnected(players, beforeOutage);
    }

    @Test
    void newPublicAddressDuringTheMatchIsRecoveredByReconnecting() throws Exception {
        NetworkLab lab = lobby.networkLab();
        Site alice = lab.site("alice", Nat.HOME_ROUTER);
        List<Player> players = pair.connectAndLaunch(lab, alice, lab.site("bob", Nat.HOME_ROUTER));

        Mark changed = lobby.mark();
        alice.changePublicAddress();

        pair.awaitReconnected(players, changed);
    }

    /** alice, the offerer, gets a new public address, as after a DSL reconnect. */
    @Test
    void newPublicAddressMidGameIsRecoveredByReconnecting() throws Exception {
        NetworkLab lab = lobby.networkLab();
        Site alice = lab.site("alice", Nat.HOME_ROUTER);
        List<Player> players = pair.connect(lab, alice, lab.site("bob", Nat.HOME_ROUTER));

        Mark changed = lobby.mark();
        alice.changePublicAddress();

        pair.awaitReconnected(players, changed);
    }

    /** bob, the answerer, gets a new address on his LAN, as after a new DHCP lease or a switch of access point. */
    @Test
    void newLocalAddressMidGameIsRecoveredByReconnecting() throws Exception {
        NetworkLab lab = lobby.networkLab();
        Site bob = lab.site("bob", Nat.HOME_ROUTER);
        List<Player> players = pair.connect(lab, lab.site("alice", Nat.HOME_ROUTER), bob);

        Mark changed = lobby.mark();
        bob.changeLocalAddress();

        pair.awaitReconnected(players, changed);
    }
}

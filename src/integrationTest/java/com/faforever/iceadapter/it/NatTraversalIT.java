package com.faforever.iceadapter.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.faforever.iceadapter.it.NetworkLab.Nat;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * Two players behind the NATs players really have (home routers, symmetric NATs, full cone, carrier-grade NAT, the
 * same LAN subnet) and with IPv6: they connect, and directly wherever their NATs allow it. Runs only in the network
 * lab container: {@code src/integrationTest/netlab/run.sh}, which runs {@code ./gradlew netlabIntegrationTest} inside
 * it.
 */
@Tag("netlab")
@Timeout(value = 5, unit = TimeUnit.MINUTES)
class NatTraversalIT {

    @RegisterExtension
    final Lobby lobby = new Lobby(4719);

    private final LabPair pair = new LabPair(lobby);

    /**
     * Two dual-stack players have an IPv4 and an IPv6 host candidate each, which ice4j gives the same priority
     * (jitsi/ice4j#328), so a second pair can be nominated. Repeated, as that race is rare.
     */
    @RepeatedTest(5)
    void dualStackPeersBehindHomeRoutersConnectWithoutLoss() throws Exception {
        NetworkLab lab = lobby.networkLab();
        List<Player> players = pair.connect(
                lab, lab.dualStackSite("alice", Nat.HOME_ROUTER), lab.dualStackSite("bob", Nat.HOME_ROUTER));

        LabPair.assertForwardingWithoutLoss(players);
        assertThat(players.get(0).link(players.get(1)).selectedPair().relayed())
                .as("relayed")
                .isFalse();
    }

    @Test
    void dualStackPeerConnectsToAnIpv4OnlyPeerWithoutTurn() throws Exception {
        NetworkLab lab = lobby.networkLab();
        List<Player> players =
                pair.connect(lab, lab.dualStackSite("alice", Nat.HOME_ROUTER), lab.site("bob", Nat.HOME_ROUTER));

        LabPair.assertForwardingWithoutLoss(players);
        Link.SelectedPair pair = players.get(0).link(players.get(1)).selectedPair();
        assertThat(pair.relayed()).as("relayed: " + pair).isFalse();
        assertThat(pair.ipv6()).as("IPv6 to a peer without it: " + pair).isFalse();
    }

    /**
     * Mobile and some fixed-line providers put IPv4 behind a NAT that needs TURN but route IPv6 natively. Two such
     * players can connect directly over IPv6.
     */
    @Test
    void ipv6ConnectsPeersWhoseIpv4NeedsTurn() throws Exception {
        NetworkLab lab = lobby.networkLab();
        List<Player> players =
                pair.connect(lab, lab.dualStackSite("alice", Nat.SYMMETRIC), lab.dualStackSite("bob", Nat.SYMMETRIC));

        LabPair.assertForwardingWithoutLoss(players);
        Link.SelectedPair pair = players.get(0).link(players.get(1)).selectedPair();
        assertThat(pair.relayed()).as("relayed: " + pair).isFalse();
        assertThat(pair.ipv6()).as("over IPv6: " + pair).isTrue();
    }

    @Test
    void symmetricNatReachesAPublicPeerWithoutTurn() throws Exception {
        NetworkLab lab = lobby.networkLab();
        List<Player> players = pair.connect(lab, lab.publicSite("alice"), lab.site("bob", Nat.SYMMETRIC));

        LabPair.assertForwardingWithoutLoss(players);
        assertThat(players.get(0).link(players.get(1)).selectedPair().relayed())
                .as("relayed, though alice is public")
                .isFalse();
    }

    @Test
    void peersBehindHomeRoutersConnectWithoutTurn() throws Exception {
        NetworkLab lab = lobby.networkLab();
        List<Player> players = pair.connect(lab, lab.site("alice", Nat.HOME_ROUTER), lab.site("bob", Nat.HOME_ROUTER));

        LabPair.assertForwardingWithoutLoss(players);
        assertThat(players.get(0).link(players.get(1)).selectedPair().relayed())
                .as("relayed, though both home routers allow hole punching")
                .isFalse();
    }

    @Test
    void peersBehindSymmetricNatsConnectThroughTurn() throws Exception {
        NetworkLab lab = lobby.networkLab();
        List<Player> players = pair.connect(lab, lab.site("alice", Nat.SYMMETRIC), lab.site("bob", Nat.SYMMETRIC));

        LabPair.assertForwardingWithoutLoss(players);
        assertThat(players.get(0).link(players.get(1)).selectedPair().relayed())
                .as("relayed")
                .isTrue();
    }

    /**
     * Whether hole punching survives depends on whose packet reaches the other router first, so only the outcome is
     * asserted: they connect, directly or through TURN.
     */
    @Test
    void peersBehindRoutersWithoutAFirewallConnect() throws Exception {
        NetworkLab lab = lobby.networkLab();
        List<Player> players = pair.connect(lab, lab.site("alice", Nat.OPEN_ROUTER), lab.site("bob", Nat.OPEN_ROUTER));

        LabPair.assertForwardingWithoutLoss(players);
        players.get(0).link(players.get(1)).selectedPair();
    }

    @Test
    void fullConeReachesASymmetricNatWithoutTurn() throws Exception {
        NetworkLab lab = lobby.networkLab();
        List<Player> players = pair.connect(lab, lab.site("alice", Nat.FULL_CONE), lab.site("bob", Nat.SYMMETRIC));

        LabPair.assertForwardingWithoutLoss(players);
        assertThat(players.get(0).link(players.get(1)).selectedPair().relayed())
                .as("relayed, though alice's full cone lets anything in")
                .isFalse();
    }

    @Test
    void peersBehindCarrierGradeNatsConnectWithoutTurn() throws Exception {
        NetworkLab lab = lobby.networkLab();
        List<Player> players =
                pair.connect(lab, lab.site("alice", Nat.CARRIER_GRADE), lab.site("bob", Nat.CARRIER_GRADE));

        LabPair.assertForwardingWithoutLoss(players);
        assertThat(players.get(0).link(players.get(1)).selectedPair().relayed())
                .as("relayed, though both carrier NATs map independently of the endpoint")
                .isFalse();
    }

    @Test
    void homeRouterBehindACarrierGradeNatConnectsToAHomeRouterWithoutTurn() throws Exception {
        NetworkLab lab = lobby.networkLab();
        List<Player> players = pair.connect(
                lab, lab.site("alice", Nat.HOME_ROUTER, Nat.CARRIER_GRADE), lab.site("bob", Nat.HOME_ROUTER));

        LabPair.assertForwardingWithoutLoss(players);
        assertThat(players.get(0).link(players.get(1)).selectedPair().relayed())
                .as("relayed, though every NAT on the way maps independently of the endpoint")
                .isFalse();
    }

    /** Most players' LAN is 192.168.1.0/24 or the like, so their host candidates are the same address. */
    @Test
    void peersOnTheSameLanAddressBehindDifferentRoutersConnectWithoutTurn() throws Exception {
        NetworkLab lab = lobby.networkLab();
        List<Player> players = pair.connect(
                lab, lab.site("alice", "192.168.1", Nat.HOME_ROUTER), lab.site("bob", "192.168.1", Nat.HOME_ROUTER));

        LabPair.assertForwardingWithoutLoss(players);
        assertThat(players.get(0).link(players.get(1)).selectedPair().relayed())
                .as("relayed")
                .isFalse();
    }
}

package com.faforever.iceadapter.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.faforever.iceadapter.it.NetworkLab.Nat;
import com.faforever.iceadapter.it.NetworkLab.Site;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * PCs with many network adapters (VirtualBox, VMware, Hyper-V/WSL, Docker): each address is a host candidate, and the
 * adapter gathers reflexive and relayed candidates per host candidate, so gathering, TURN allocations and
 * connectivity checks multiply. The adapter skips such adapters by name, unless started with
 * {@code --all-network-adapters}. Old issues #23 (allow/block interfaces) and #34 (WireGuard) point here. Two players
 * behind home routers, both with {@code n} extra adapters; each run writes how long the link took and how many offers
 * it needed to {@code connect-time.txt}. Runs in the network lab ({@link NetworkLab}).
 */
@Tag("netlab")
@Timeout(value = 4, unit = TimeUnit.MINUTES)
class VirtualAdaptersIT {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(90);

    @RegisterExtension
    final Lobby lobby = new Lobby(4731);

    /**
     * 16 extra adapters each, skipped: the link comes up as quickly as with none. With all of them, 17 × 17 host pairs
     * were checked before the pairs that connect, and the link took 11 s.
     */
    @Test
    void manyAdaptersConnectQuickly() throws Exception {
        NetworkLab lab = lobby.networkLab();
        Site aliceSite = lab.site("alice", Nat.HOME_ROUTER);
        Site bobSite = lab.site("bob", Nat.HOME_ROUTER);
        aliceSite.addVirtualAdapters(16);
        bobSite.addVirtualAdapters(16);
        Player alice =
                lobby.player("alice").at(aliceSite).iceServer(lab.iceServer()).start();
        Player bob = lobby.player("bob").at(bobSite).iceServer(lab.iceServer()).start();
        lobby.host(alice);

        lobby.join(bob, Duration.ofSeconds(8));
        lobby.awaitTrafficBetween(alice, bob);
    }

    /**
     * The default route goes through an adapter named like a Docker bridge, as on a PC whose internet goes through a
     * Hyper-V external switch or a Linux bridge: the adapter must gather on it, or there is nothing to connect with.
     */
    @Test
    void anAdapterNamedLikeAContainerBridgeIsUsedWhenTheDefaultRouteGoesThroughIt() throws Exception {
        NetworkLab lab = lobby.networkLab();
        Site aliceSite = lab.site("alice", Nat.HOME_ROUTER);
        Site bobSite = lab.site("bob", Nat.HOME_ROUTER);
        aliceSite.renameLanAdapter("br-0123456789ab");
        Player alice =
                lobby.player("alice").at(aliceSite).iceServer(lab.iceServer()).start();
        Player bob = lobby.player("bob").at(bobSite).iceServer(lab.iceServer()).start();
        lobby.host(alice);

        lobby.join(bob, CONNECT_TIMEOUT);
        lobby.awaitTrafficBetween(alice, bob);
    }

    /** Extra adapters per player, and signalling delay each way in ms; skipped by name, or not. */
    @ParameterizedTest(name = "{0} extra adapters, signalling {1} ms each way, all adapters used: {2}")
    @CsvSource({
        "0, 0, false",
        "8, 0, false",
        "8, 1500, false",
        "24, 0, false",
        "4, 0, true",
        "8, 0, true",
        "16, 0, true"
    })
    void playersWithManyAdaptersConnect(int adapters, int signallingMillis, boolean allAdapters) throws Exception {
        NetworkLab lab = lobby.networkLab();
        Site aliceSite = lab.site("alice", Nat.HOME_ROUTER);
        Site bobSite = lab.site("bob", Nat.HOME_ROUTER);
        aliceSite.addVirtualAdapters(adapters);
        bobSite.addVirtualAdapters(adapters);
        Player alice = player("alice", aliceSite, lab, allAdapters);
        Player bob = player("bob", bobSite, lab, allAdapters);
        lobby.signallingFaults().latencyBetween(alice, bob, Duration.ofMillis(signallingMillis));
        lobby.host(alice);

        long start = System.nanoTime();
        try {
            lobby.join(bob, CONNECT_TIMEOUT);
        } finally {
            Files.writeString(
                    lobby.logDir().resolve("connect-time.txt"),
                    adapters + " extra adapters, signalling " + signallingMillis + " ms each way, all adapters used: "
                            + allAdapters + ": link up after "
                            + Duration.ofNanos(System.nanoTime() - start).toMillis() + " ms (or gave up), offers: "
                            + lobby.signallingFaults().sent(alice, bob) + "\n",
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        }
        lobby.awaitTrafficBetween(alice, bob);
        assertThat(lobby.signallingFaults().sent(alice, bob))
                .as("offers from alice: the first attempt must connect")
                .isEqualTo(1);
    }

    private Player player(String login, Site site, NetworkLab lab, boolean allAdapters) throws Exception {
        Player.Builder player = lobby.player(login).at(site).iceServer(lab.iceServer());
        if (allAdapters) {
            player.adapterOption("--all-network-adapters");
        }
        return player.start();
    }
}

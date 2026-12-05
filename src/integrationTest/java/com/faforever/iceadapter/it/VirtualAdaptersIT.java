package com.faforever.iceadapter.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.faforever.iceadapter.it.NetworkLab.Nat;
import com.faforever.iceadapter.it.NetworkLab.Site;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * PCs with many network adapters (VirtualBox, VMware, Hyper-V/WSL, Docker, VPN clients): each address is a host
 * candidate, and the adapter gathers reflexive and relayed candidates per host candidate, so gathering, TURN
 * allocations and connectivity checks multiply. Old issues #23 (allow/block interfaces) and #34 (WireGuard) point
 * here. Two players behind home routers, both with {@code n} extra adapters; each run writes how long the link took
 * and how many candidates were offered to {@code connect-time.txt}. Runs in the network lab ({@link NetworkLab}).
 */
@Tag("netlab")
@Timeout(value = 4, unit = TimeUnit.MINUTES)
class VirtualAdaptersIT {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(90);

    @RegisterExtension
    final Lobby lobby = new Lobby(4731);

    /** Extra adapters per player, and signalling delay each way in ms. */
    @ParameterizedTest(name = "{0} extra adapters, signalling {1} ms each way")
    @CsvSource({"0, 0", "4, 0", "8, 0", "8, 1500", "16, 0"})
    void playersWithManyAdaptersConnect(int adapters, int signallingMillis) throws Exception {
        NetworkLab lab = lobby.networkLab();
        Site aliceSite = lab.site("alice", Nat.HOME_ROUTER);
        Site bobSite = lab.site("bob", Nat.HOME_ROUTER);
        aliceSite.addVirtualAdapters(adapters);
        bobSite.addVirtualAdapters(adapters);
        Player alice =
                lobby.player("alice").at(aliceSite).iceServer(lab.iceServer()).start();
        Player bob = lobby.player("bob").at(bobSite).iceServer(lab.iceServer()).start();
        lobby.signallingFaults().latencyBetween(alice, bob, Duration.ofMillis(signallingMillis));
        lobby.host(alice);

        long start = System.nanoTime();
        try {
            lobby.join(bob, CONNECT_TIMEOUT);
        } finally {
            Files.writeString(
                    lobby.logDir().resolve("connect-time.txt"),
                    adapters + " extra adapters, signalling " + signallingMillis + " ms each way: link up after "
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
}

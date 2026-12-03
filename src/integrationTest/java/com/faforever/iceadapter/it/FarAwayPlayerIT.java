package com.faforever.iceadapter.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.faforever.iceadapter.it.NetworkLab.Impairment;
import com.faforever.iceadapter.it.NetworkLab.Nat;
import com.faforever.iceadapter.it.NetworkLab.PublicStun;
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
 * Players far from the servers: every STUN and TURN exchange during gathering costs their round trip, and the
 * answerer's gathering counts against the offerer's wait for an answer (6 s for the first offer), together with the signalling round
 * trip through the lobby server. Two players behind home routers, public STUN servers reachable, each run writes how
 * long the link took to {@code connect-time.txt}. Runs in the network lab ({@link NetworkLab}).
 */
@Tag("netlab")
@Timeout(value = 5, unit = TimeUnit.MINUTES)
class FarAwayPlayerIT {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(90);

    @RegisterExtension
    final Lobby lobby = new Lobby(4724);

    /** Round trip of each player's uplink, and signalling delay each way, both in milliseconds. */
    @ParameterizedTest(name = "uplink RTT {0} ms, signalling {1} ms each way")
    @CsvSource({"300, 0", "300, 2000", "300, 2500", "600, 0", "600, 1500", "600, 2000"})
    void farAwayPlayersConnect(int uplinkRoundTripMillis, int signallingMillis) throws Exception {
        connect(uplinkRoundTripMillis, signallingMillis);
    }

    /**
     * 600 ms on the answerer's uplink and a 5 s signalling round trip: the answerer's gathering plus the round trip
     * exceed the offerer's first 6 s wait for an answer; the next offer waits 12 s and connects. With a fixed 6 s
     * wait, this pair never connected.
     */
    @Test
    void farAwayAnswererConnectsDespiteSlowSignalling() throws Exception {
        assertThat(connect(600, 2500))
                .as("offers from alice: the first wait must have expired, or this tests nothing")
                .isGreaterThanOrEqualTo(2);
    }

    /** Connects alice (host) and bob, the far-away one; returns how many offers alice sent. */
    private int connect(int uplinkRoundTripMillis, int signallingMillis) throws Exception {
        NetworkLab lab = lobby.networkLab();
        lab.publicStunServers(PublicStun.REACHABLE);
        Site aliceSite = lab.site("alice", Nat.HOME_ROUTER);
        Site bobSite = lab.site("bob", Nat.HOME_ROUTER);
        // The far-away player is bob, the answerer, whose gathering counts against alice's wait.
        bobSite.impair(Impairment.of(Duration.ofMillis(uplinkRoundTripMillis), 0));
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
                    "bob's uplink RTT " + uplinkRoundTripMillis + " ms, signalling " + signallingMillis
                            + " ms each way: link up after "
                            + Duration.ofNanos(System.nanoTime() - start).toMillis()
                            + " ms (or gave up), offers sent: "
                            + lobby.signallingFaults().sent(alice, bob) + "\n",
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        }
        lobby.awaitTrafficBetween(alice, bob);
        return lobby.signallingFaults().sent(alice, bob);
    }
}

package com.faforever.iceadapter.it;

import com.faforever.iceadapter.it.NetworkLab.Nat;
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
 * The adapter pings each TURN server once when the client hands them over ({@code setIceServers}, at adapter start),
 * and gathering waits for that ping, but at most {@code IceServer.LATENCY_WAIT}. Where ICMP is blocked, the system
 * {@code ping} only gives up after its timeout (Windows: 4 s); a joiner's adapter starts as the player joins, so its
 * first gathering, which as the answerer counts against the offerer's 6 s wait, must not sit behind that ping. Two players behind home routers; bob starts and joins at
 * once; each run writes how long the link took to {@code connect-time.txt}. Runs in the network lab ({@link
 * NetworkLab}).
 */
@Tag("netlab")
@Timeout(value = 4, unit = TimeUnit.MINUTES)
class IcmpBlockedIT {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(90);

    @RegisterExtension
    final Lobby lobby = new Lobby(4730);

    /** ICMP blocked or not (ping timeout in ms, 0 for a working ping), and signalling delay each way in ms. */
    @ParameterizedTest(name = "ping timeout {0} ms, signalling {1} ms each way")
    @CsvSource({"0, 0", "4000, 0", "0, 1500", "4000, 1500", "10000, 0"})
    void joinerConnects(int pingTimeoutMillis, int signallingMillis) throws Exception {
        NetworkLab lab = lobby.networkLab();
        if (pingTimeoutMillis > 0) {
            lab.icmpBlocked(Duration.ofMillis(pingTimeoutMillis));
        } else {
            lab.realPing();
        }
        Player alice = lobby.player("alice")
                .at(lab.site("alice", Nat.HOME_ROUTER))
                .iceServer(lab.iceServer())
                .start();
        lobby.host(alice);
        Player bob = lobby.player("bob")
                .at(lab.site("bob", Nat.HOME_ROUTER))
                .iceServer(lab.iceServer())
                .start();
        lobby.signallingFaults().latencyBetween(alice, bob, Duration.ofMillis(signallingMillis));

        long start = System.nanoTime();
        try {
            lobby.join(bob, CONNECT_TIMEOUT);
        } finally {
            Files.writeString(
                    lobby.logDir().resolve("connect-time.txt"),
                    "ping timeout " + pingTimeoutMillis + " ms, signalling " + signallingMillis
                            + " ms each way: link up after "
                            + Duration.ofNanos(System.nanoTime() - start).toMillis() + " ms (or gave up), offers: "
                            + lobby.signallingFaults().sent(alice, bob) + "\n",
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        }
        lobby.awaitTrafficBetween(alice, bob);
    }

    /**
     * A ping that does not answer until the join is over: gathering waits for it at most
     * {@code IceServer.LATENCY_WAIT} (1 s), so the joiner is connected within a few seconds. Held by the lab, the pings
     * are certain to still run during the whole join, however long starting the players took.
     */
    @Test
    void joinerConnectsQuicklyDespiteBlockedIcmp() throws Exception {
        NetworkLab lab = lobby.networkLab();
        Player alice;
        Player bob;
        try (AutoCloseable ping = lab.heldPing()) {
            alice = lobby.player("alice")
                    .at(lab.site("alice", Nat.HOME_ROUTER))
                    .iceServer(lab.iceServer())
                    .start();
            lobby.host(alice);
            bob = lobby.player("bob")
                    .at(lab.site("bob", Nat.HOME_ROUTER))
                    .iceServer(lab.iceServer())
                    .start();

            lobby.join(bob, Duration.ofSeconds(4));
        }
        lobby.awaitTrafficBetween(alice, bob);
    }
}

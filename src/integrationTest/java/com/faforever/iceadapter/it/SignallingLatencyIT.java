package com.faforever.iceadapter.it;

import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A lobby server that relays ICE messages slowly, every message, not just one: when a full lobby launches at a busy
 * hour, or for a player far from the server. The offerer waits 6 s for an answer to its offer, and that includes
 * the round trip through the server both ways and the answerer's gathering. Two players on this machine; each run
 * writes how long the link took to {@code connect-time.txt}.
 */
@Timeout(value = 4, unit = TimeUnit.MINUTES)
class SignallingLatencyIT {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(90);

    @RegisterExtension
    final Lobby lobby = new Lobby(4723);

    /**
     * One way, in milliseconds: round trips of 2 s and 4 s. (5.5 s is on the edge of the offerer's 6 s and passes or
     * fails with a few hundred milliseconds of startup and gathering time, so it is no regression check.)
     */
    @ParameterizedTest(name = "{0} ms each way")
    @ValueSource(ints = {1000, 2000})
    void connectsDespiteSlowSignalling(int oneWayMillis) throws Exception {
        connectWithSignallingDelay(oneWayMillis);
    }

    /**
     * A 7 s round trip: the offerer gives up on every offer after 6 s, drops each answer that arrives after that, and
     * offers again 5 s later, forever. Kept as the reproduction; enable it to check a fix.
     */
    @Test
    @Disabled("Reproduces a known limit: the offerer waits only 6 s for an answer, so a signalling round trip of 7 s"
            + " never connects")
    void connectsDespiteSignallingSlowerThanTheOffersTimeout() throws Exception {
        connectWithSignallingDelay(3500);
    }

    private void connectWithSignallingDelay(int oneWayMillis) throws Exception {
        Player alice = lobby.player("alice").start();
        Player bob = lobby.player("bob").start();
        lobby.signallingFaults().latencyBetween(alice, bob, Duration.ofMillis(oneWayMillis));
        lobby.host(alice);

        long start = System.nanoTime();
        try {
            lobby.join(bob, CONNECT_TIMEOUT);
        } finally {
            Files.writeString(
                    lobby.logDir().resolve("connect-time.txt"),
                    oneWayMillis + " ms each way: link up after "
                            + Duration.ofNanos(System.nanoTime() - start).toMillis() + " ms (or gave up), offers sent: "
                            + lobby.signallingFaults().sent(alice, bob) + "\n",
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        }
        lobby.awaitTrafficBetween(alice, bob);
    }
}

package com.faforever.iceadapter.it;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A lobby server that relays ICE messages slowly, every message, not just one: when a full lobby launches at a busy
 * hour, or for a player far from the server. The offerer waits 6 s for the answer to its first offer, and that
 * includes the round trip through the server both ways and the answerer's gathering; each wait that expires doubles
 * the next one, up to 24 s. Two players on this machine; each run writes how long the link took to
 * {@code connect-time.txt}.
 */
@Timeout(value = 4, unit = TimeUnit.MINUTES)
class SignallingLatencyIT {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(90);

    @RegisterExtension
    final Lobby lobby = new Lobby(4723);

    /**
     * One way, in milliseconds: round trips of 2 s, 4 s, 5.5 s (the edge of the first wait) and 8 s (beyond it, but
     * short enough that the late answer to the first offer arrives before the second offer goes out).
     */
    @ParameterizedTest(name = "{0} ms each way")
    @ValueSource(ints = {1000, 2000, 2750, 4000})
    void connectsDespiteSlowSignalling(int oneWayMillis) throws Exception {
        connectWithSignallingDelay(oneWayMillis);
    }

    /**
     * A 7 s round trip: the answer to the first offer comes after the 6 s wait; the second offer waits 12 s and
     * connects. With a fixed 6 s wait, the offerer once offered again every 11 s, forever.
     */
    @Test
    void connectsWithinTwoOffersDespiteSignallingSlowerThanTheFirstWait() throws Exception {
        Connection connection = connectWithSignallingDelay(3500);

        // 6 s wait, 5 s pause, 7 s round trip, connecting: about 20 s; a first wait of 24 s would take 30 s or more.
        assertThat(connection.linkUp()).as("link up after joining").isLessThan(Duration.ofSeconds(25));
        assertThat(lobby.signallingFaults().sent(connection.alice(), connection.bob()))
                .as("offers from alice")
                .isEqualTo(2);
    }

    /** alice (host) and bob, and how long the link took to come up once bob joined. */
    private record Connection(Player alice, Player bob, Duration linkUp) {}

    /** Connects alice (host) and bob through signalling that takes {@code oneWayMillis} each way. */
    private Connection connectWithSignallingDelay(int oneWayMillis) throws Exception {
        Player alice = lobby.player("alice").start();
        Player bob = lobby.player("bob").start();
        lobby.signallingFaults().latencyBetween(alice, bob, Duration.ofMillis(oneWayMillis));
        lobby.host(alice);

        long start = System.nanoTime();
        Duration linkUp;
        try {
            lobby.join(bob, CONNECT_TIMEOUT);
        } finally {
            linkUp = Duration.ofNanos(System.nanoTime() - start);
            Files.writeString(
                    lobby.logDir().resolve("connect-time.txt"),
                    oneWayMillis + " ms each way: link up after " + linkUp.toMillis()
                            + " ms (or gave up), offers sent: "
                            + lobby.signallingFaults().sent(alice, bob) + "\n",
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        }
        lobby.awaitTrafficBetween(alice, bob);
        return new Connection(alice, bob, linkUp);
    }
}

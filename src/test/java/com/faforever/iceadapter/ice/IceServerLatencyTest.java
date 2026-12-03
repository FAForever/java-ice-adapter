package com.faforever.iceadapter.ice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.OptionalDouble;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.ice4j.Transport;
import org.ice4j.TransportAddress;
import org.junit.jupiter.api.Test;

class IceServerLatencyTest {

    private static final double ACCEPTABLE_LATENCY = 250;

    @Test
    void pendingPingCountsAsAcceptableAfterTheWait() {
        IceServer server = turn(new CompletableFuture<>());

        long start = System.nanoTime();
        boolean acceptable =
                server.hasAcceptableLatency(ACCEPTABLE_LATENCY, Instant.now().plusSeconds(1));
        Duration waited = Duration.ofNanos(System.nanoTime() - start);

        assertTrue(acceptable);
        assertTrue(waited.toMillis() >= 900, "waited " + waited);
        assertTrue(waited.toMillis() < 1500, "waited " + waited);
    }

    @Test
    void slowAnswerWithinTheWaitIsJudgedOnItsValue() {
        IceServer server = turn(CompletableFuture.supplyAsync(
                () -> OptionalDouble.of(300), CompletableFuture.delayedExecutor(200, TimeUnit.MILLISECONDS)));

        assertFalse(
                server.hasAcceptableLatency(ACCEPTABLE_LATENCY, Instant.now().plusSeconds(1)));
    }

    @Test
    void threePendingServersWaitOnceNotThreeTimes() {
        List<IceServer> servers = List.of(
                turn(new CompletableFuture<>()), turn(new CompletableFuture<>()), turn(new CompletableFuture<>()));

        long start = System.nanoTime();
        TurnServerSelection.Selection selection = TurnServerSelection.forGathering(servers, ACCEPTABLE_LATENCY);
        Duration waited = Duration.ofNanos(System.nanoTime() - start);

        assertEquals(servers, selection.servers());
        assertTrue(waited.toMillis() < 1500, "waited " + waited);
    }

    @Test
    void interruptDuringTheWaitIsKept() {
        IceServer server = turn(new CompletableFuture<>());

        Thread.currentThread().interrupt();
        try {
            server.hasAcceptableLatency(ACCEPTABLE_LATENCY, Instant.now().plusSeconds(1));

            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    private static IceServer turn(CompletableFuture<OptionalDouble> roundTripTime) {
        IceServer server = new IceServer();
        server.getTurnAddresses().add(new TransportAddress("203.0.113.2", 3478, Transport.UDP));
        server.setRoundTripTime(roundTripTime);
        return server;
    }
}

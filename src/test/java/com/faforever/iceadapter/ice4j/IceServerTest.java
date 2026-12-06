package com.faforever.iceadapter.ice4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.concurrent.CompletableFuture;
import org.ice4j.Transport;
import org.ice4j.TransportAddress;
import org.junit.jupiter.api.Test;

class IceServerTest {

    /** Hands out one future per host it is asked about and remembers who asked for what. */
    private static class RecordingProbe implements LatencyProbe {
        final List<String> hosts = new ArrayList<>();
        final List<CompletableFuture<OptionalDouble>> futures = new ArrayList<>();

        @Override
        public CompletableFuture<OptionalDouble> roundTrip(String host) {
            hosts.add(host);
            CompletableFuture<OptionalDouble> future = new CompletableFuture<>();
            futures.add(future);
            return future;
        }
    }

    @Test
    void parsesStunAndTurnUrlsWithPortsAndTransports() {
        IceServer server = IceServer.fromClient(
                Map.of(
                        "urls",
                        List.of(
                                "stun://203.0.113.2:3478",
                                "turn://203.0.113.2:3479?transport=tcp",
                                "turn://203.0.113.2"),
                        "username",
                        "1700000000:42",
                        "credential",
                        "secret"),
                new RecordingProbe());

        assertEquals(List.of(udp("203.0.113.2", 3478)), server.stunAddresses());
        assertEquals(
                List.of(new TransportAddress("203.0.113.2", 3479, Transport.TCP), udp("203.0.113.2", 3478)),
                server.turnAddresses());
        assertEquals("1700000000:42", server.turnUsername());
        assertEquals("secret", server.turnCredential());
    }

    @Test
    void measuresTheHostOfItsFirstTurnUrlOnly() {
        RecordingProbe probe = new RecordingProbe();

        IceServer server = IceServer.fromClient(
                Map.of("urls", List.of("stun://203.0.113.9", "turn://203.0.113.2", "turn://203.0.113.3")), probe);

        assertEquals(List.of("203.0.113.2"), probe.hosts);
        assertSame(probe.futures.getFirst(), server.roundTripTime());
    }

    @Test
    void stunOnlyEntryIsNotMeasured() {
        RecordingProbe probe = new RecordingProbe();

        IceServer server = IceServer.fromClient(Map.of("urls", List.of("stun://203.0.113.9")), probe);

        assertEquals(List.of(), probe.hosts);
        assertEquals(OptionalDouble.empty(), server.roundTripTime().join());
    }

    @Test
    void skipsInvalidUrlsAndUnknownSchemes() {
        IceServer server = IceServer.fromClient(
                Map.of("urls", List.of("turns://203.0.113.2:5349?transport=tcp", "not a uri", "turn://203.0.113.2")),
                new RecordingProbe());

        assertEquals(List.of(), server.stunAddresses());
        assertEquals(List.of(udp("203.0.113.2", 3478)), server.turnAddresses());
    }

    @Test
    void skipsUrlsWithoutAHost() {
        IceServer server = IceServer.fromClient(
                Map.of("urls", List.of("turn:203.0.113.2:3478", "turn://203.0.113.3")), new RecordingProbe());

        assertEquals(List.of(udp("203.0.113.3", 3478)), server.turnAddresses());
    }

    @Test
    void skipsUrlsWithAnUnknownTransport() {
        IceServer server = IceServer.fromClient(
                Map.of("urls", List.of("turn://203.0.113.2?transport=carrier-pigeon", "turn://203.0.113.3")),
                new RecordingProbe());

        assertEquals(List.of(udp("203.0.113.3", 3478)), server.turnAddresses());
    }

    @Test
    void measuresTheFirstTurnHostItCanUse() {
        RecordingProbe probe = new RecordingProbe();

        IceServer.fromClient(
                Map.of("urls", List.of("turns://203.0.113.9:5349?transport=tcp", "turn://203.0.113.2")), probe);

        assertEquals(List.of("203.0.113.2"), probe.hosts);
    }

    @Test
    void acceptsASingleUrlString() {
        IceServer server = IceServer.fromClient(Map.of("urls", "turn://203.0.113.2"), new RecordingProbe());

        assertEquals(List.of(udp("203.0.113.2", 3478)), server.turnAddresses());
    }

    @Test
    void missingCredentialsAreEmpty() {
        IceServer server = IceServer.fromClient(Map.of("urls", List.of("turn://203.0.113.2")), new RecordingProbe());

        assertEquals("", server.turnUsername());
        assertEquals("", server.turnCredential());
    }

    @Test
    void publicStunServerHasNoTurnAndNoLatency() {
        IceServer server = IceServer.stunOnly(udp("203.0.113.3", 3478));

        assertEquals(List.of(udp("203.0.113.3", 3478)), server.stunAddresses());
        assertTrue(server.turnAddresses().isEmpty());
        assertEquals(OptionalDouble.empty(), server.roundTripTime().join());
    }

    private static TransportAddress udp(String ip, int port) {
        return new TransportAddress(ip, port, Transport.UDP);
    }
}

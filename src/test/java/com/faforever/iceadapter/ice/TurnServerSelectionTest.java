package com.faforever.iceadapter.ice;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.faforever.iceadapter.ice.TurnServerSelection.Selection;
import java.util.List;
import java.util.OptionalDouble;
import java.util.concurrent.CompletableFuture;
import org.ice4j.Transport;
import org.ice4j.TransportAddress;
import org.junit.jupiter.api.Test;

class TurnServerSelectionTest {

    private static final double ACCEPTABLE_LATENCY = 250;

    @Test
    void keepsTheOnlyTurnServerWhenItsPingIsTooSlow() {
        IceServer slow = turn(300);

        assertEquals(
                new Selection(List.of(slow), false),
                TurnServerSelection.forGathering(
                        List.of(stunOnly(), stunOnly(), stunOnly(), slow), ACCEPTABLE_LATENCY));
    }

    @Test
    void dropsASlowTurnServerWhenAFastOneExists() {
        IceServer slow = turn(300);
        IceServer fast = turn(100);

        assertEquals(
                new Selection(List.of(fast), true),
                TurnServerSelection.forGathering(List.of(slow, fast), ACCEPTABLE_LATENCY));
    }

    @Test
    void unmeasuredTurnServerCountsAsAcceptable() {
        IceServer unmeasured = turn(Double.NaN);
        IceServer slow = turn(300);

        assertEquals(
                new Selection(List.of(unmeasured), true),
                TurnServerSelection.forGathering(List.of(unmeasured, slow), ACCEPTABLE_LATENCY));
    }

    @Test
    void neverReturnsStunOnlyServers() {
        assertEquals(
                new Selection(List.of(), false),
                TurnServerSelection.forGathering(List.of(stunOnly()), ACCEPTABLE_LATENCY));
    }

    @Test
    void noServersGivesNoServers() {
        assertEquals(new Selection(List.of(), false), TurnServerSelection.forGathering(List.of(), ACCEPTABLE_LATENCY));
    }

    private static IceServer turn(double roundTripMillis) {
        IceServer server = new IceServer();
        server.getTurnAddresses().add(new TransportAddress("203.0.113.2", 3478, Transport.UDP));
        server.setRoundTripTime(CompletableFuture.completedFuture(
                Double.isNaN(roundTripMillis) ? OptionalDouble.empty() : OptionalDouble.of(roundTripMillis)));
        return server;
    }

    private static IceServer stunOnly() {
        IceServer server = new IceServer();
        server.getStunAddresses().add(new TransportAddress("203.0.113.3", 3478, Transport.UDP));
        return server;
    }
}

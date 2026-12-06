package com.faforever.iceadapter.ice4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalDouble;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

class PingLatencyProbeTest {

    @Test
    void pingsEachHostOnce() {
        List<String> pinged = new ArrayList<>();
        PingLatencyProbe probe = new PingLatencyProbe(host -> {
            pinged.add(host);
            return CompletableFuture.completedFuture(80.0);
        });

        CompletableFuture<OptionalDouble> first = probe.roundTrip("turn.example");
        CompletableFuture<OptionalDouble> second = probe.roundTrip("turn.example");
        probe.roundTrip("other.example");

        assertSame(first, second);
        assertEquals(List.of("turn.example", "other.example"), pinged);
        assertEquals(OptionalDouble.of(80.0), first.join());
    }

    @Test
    void failedPingMeansUnknownLatency() {
        PingLatencyProbe probe =
                new PingLatencyProbe(host -> CompletableFuture.failedFuture(new RuntimeException("no reply")));

        assertEquals(OptionalDouble.empty(), probe.roundTrip("turn.example").join());
    }
}

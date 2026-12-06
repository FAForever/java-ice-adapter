package com.faforever.iceadapter.ice4j;

import java.util.OptionalDouble;
import java.util.concurrent.CompletableFuture;

/** Measures the round trip to a host, for choosing between TURN servers. */
@FunctionalInterface
interface LatencyProbe {

    /** Measures nothing: every latency is unknown, which counts as acceptable ({@code --ping-count 0}). */
    LatencyProbe NONE = host -> CompletableFuture.completedFuture(OptionalDouble.empty());

    /** The round trip to {@code host} in milliseconds once measured, or empty if it could not be measured. */
    CompletableFuture<OptionalDouble> roundTrip(String host);
}

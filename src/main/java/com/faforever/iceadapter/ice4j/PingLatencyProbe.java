package com.faforever.iceadapter.ice4j;

import com.faforever.iceadapter.util.PingWrapper;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.Function;

/**
 * Measures round trips with the system {@code ping}, once per host: the TURN URLs of several ICE servers can name
 * the same host. A ping that fails, e.g. because ICMP is blocked, means the latency is unknown.
 */
final class PingLatencyProbe implements LatencyProbe {

    private final Function<String, CompletableFuture<Double>> ping;
    private final Map<String, CompletableFuture<OptionalDouble>> roundTrips = new ConcurrentHashMap<>();

    /** Sends {@code pingCount} echo requests per host ({@code --ping-count}). */
    PingLatencyProbe(int pingCount, Executor executor) {
        this(host -> PingWrapper.getLatency(host, pingCount, executor));
    }

    PingLatencyProbe(Function<String, CompletableFuture<Double>> ping) {
        this.ping = ping;
    }

    @Override
    public CompletableFuture<OptionalDouble> roundTrip(String host) {
        return roundTrips.computeIfAbsent(
                host, it -> ping.apply(it).thenApply(OptionalDouble::of).exceptionally(e -> OptionalDouble.empty()));
    }
}

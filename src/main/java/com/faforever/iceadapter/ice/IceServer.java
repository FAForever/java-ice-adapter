package com.faforever.iceadapter.ice;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalDouble;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import lombok.Data;
import org.ice4j.TransportAddress;

@Data
public class IceServer {
    /**
     * How long gathering waits for the latency ping at most. Where ICMP is blocked, {@code ping} only returns after its
     * own timeout (4 s per echo on Windows), and gathering must not wait for that.
     */
    public static final Duration LATENCY_WAIT = Duration.ofSeconds(1);

    private List<TransportAddress> stunAddresses = new ArrayList<>();
    private List<TransportAddress> turnAddresses = new ArrayList<>();
    private String turnUsername = "";
    private String turnCredential = "";
    private CompletableFuture<OptionalDouble> roundTripTime = CompletableFuture.completedFuture(OptionalDouble.empty());

    public static final Pattern urlPattern = Pattern.compile(
            "(?<protocol>stun|turn):(?<host>(\\w|\\.)+)(:(?<port>\\d+))?(\\?transport=(?<transport>(tcp|udp)))?");

    /**
     * Whether the measured round trip is below the given latency, waiting for the ping until {@code deadline} at most.
     * An unmeasured, failed or not yet answered ping counts as acceptable. A ping still running is left running, so
     * later checks use its result once it arrives.
     */
    public boolean hasAcceptableLatency(double acceptableLatencyMs, Instant deadline) {
        OptionalDouble rtt;
        try {
            long remainingMillis =
                    Math.max(0, Duration.between(Instant.now(), deadline).toMillis());
            rtt = this.getRoundTripTime().get(remainingMillis, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            // Not answered yet means unknown, not slow: ICMP may be blocked (the ping then fails, and a failed ping
            // counts as acceptable), or ping itself started slowly; only an RTT above the wait is misjudged, and only
            // until the ping finishes. Calling the server acceptable costs at most an extra, slow relay candidate;
            // calling it unacceptable could drop the closest TURN server because its ICMP is filtered. With no TURN
            // server acceptable, all are used anyway (TurnServerSelection).
            return true;
        } catch (ExecutionException e) {
            // A failed ping says nothing about the server's latency.
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return true;
        }
        return rtt.isEmpty() || rtt.getAsDouble() < acceptableLatencyMs;
    }
}

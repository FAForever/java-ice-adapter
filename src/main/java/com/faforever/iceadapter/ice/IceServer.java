package com.faforever.iceadapter.ice;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalDouble;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;
import lombok.Data;
import org.ice4j.TransportAddress;

@Data
public class IceServer {
    private List<TransportAddress> stunAddresses = new ArrayList<>();
    private List<TransportAddress> turnAddresses = new ArrayList<>();
    private String turnUsername = "";
    private String turnCredential = "";
    private CompletableFuture<OptionalDouble> roundTripTime = CompletableFuture.completedFuture(OptionalDouble.empty());

    public static final Pattern urlPattern = Pattern.compile(
            "(?<protocol>stun|turn):(?<host>(\\w|\\.)+)(:(?<port>\\d+))?(\\?transport=(?<transport>(tcp|udp)))?");

    /** Whether the measured round trip is below the given latency; an unmeasured or failed ping counts as acceptable. */
    public boolean hasAcceptableLatency(double acceptableLatencyMs) {
        OptionalDouble rtt = this.getRoundTripTime().join();
        return rtt.isEmpty() || rtt.getAsDouble() < acceptableLatencyMs;
    }
}

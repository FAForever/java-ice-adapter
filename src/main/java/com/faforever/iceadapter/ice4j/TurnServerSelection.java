package com.faforever.iceadapter.ice4j;

import java.time.Instant;
import java.util.List;

/**
 * Picks the TURN servers to gather relayed candidates from. Only servers with a TURN address take part: the public
 * STUN servers the adapter always adds have no latency and must not count as fast TURN servers, or a player whose
 * every TURN server pinged slowly would end up with none.
 */
public final class TurnServerSelection {

    /**
     * The TURN servers to use, and whether they are only those with acceptable latency ({@code false}: none was, so
     * these are all TURN servers).
     */
    public record Selection(List<IceServer> servers, boolean onlyAcceptable) {}

    private TurnServerSelection() {}

    /**
     * The TURN servers whose latency is acceptable, or all TURN servers if none is: a slow relay beats no relay.
     */
    public static Selection forGathering(List<IceServer> iceServers, double acceptableLatencyMs) {
        List<IceServer> turnServers = iceServers.stream()
                .filter(server -> !server.turnAddresses().isEmpty())
                .toList();
        // One deadline for all servers: their pings run in parallel, so waiting must not add up.
        Instant deadline = Instant.now().plus(IceServer.LATENCY_WAIT);
        List<IceServer> acceptable = turnServers.stream()
                .filter(server -> server.hasAcceptableLatency(acceptableLatencyMs, deadline))
                .toList();
        return acceptable.isEmpty() ? new Selection(turnServers, false) : new Selection(acceptable, true);
    }
}

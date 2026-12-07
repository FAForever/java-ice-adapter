package com.faforever.iceadapter.model;

import org.ice4j.ice.CandidateType;

/**
 * Represents a candidate to be sent/received via IceMessage
 */
public record CandidatePacket(
        String foundation,
        String protocol,
        long priority,
        String ip,
        int port,
        CandidateType type,
        int generation,
        String id,
        String relAddr,
        int relPort)
        implements Comparable<CandidatePacket> {
    @Override
    public int compareTo(CandidatePacket o) {
        return (int) (o.priority - this.priority);
    }

    /** Without the addresses, which are where the player is: logs end up in public bug reports. */
    @Override
    public String toString() {
        return type + "/" + protocol + " port " + port;
    }
}

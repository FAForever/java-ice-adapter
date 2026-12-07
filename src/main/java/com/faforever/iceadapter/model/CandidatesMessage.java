package com.faforever.iceadapter.model;

import java.util.List;

/**
 * Represents and IceMessage, consists out of candidates and ufrag aswell as password
 */
public record CandidatesMessage(
        int srcId, int destId, String password, String ufrag, List<CandidatePacket> candidates) {
    public CandidatesMessage {
        candidates = List.copyOf(candidates);
    }

    /**
     * Without the ICE password and ufrag, and without the candidates' addresses (see {@link CandidatePacket#toString}):
     * logs end up in public bug reports.
     */
    @Override
    public String toString() {
        return "CandidatesMessage[srcId=" + srcId + ", destId=" + destId + ", candidates=" + candidates + "]";
    }
}

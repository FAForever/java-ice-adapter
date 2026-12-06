package com.faforever.iceadapter.ice4j;

import org.ice4j.ice.CandidateType;

/** Which kinds of candidates the adapter offers and accepts. */
public record CandidatePolicy(boolean allowHost, boolean allowReflexive, boolean allowRelay) {

    public static final CandidatePolicy ALL = new CandidatePolicy(true, true, true);
    public static final CandidatePolicy RELAY_ONLY = new CandidatePolicy(false, false, true);

    /** Relayed candidates only if the player chose {@code --force-relay}, otherwise all of them. */
    public static CandidatePolicy forForceRelay(boolean forceRelay) {
        return forceRelay ? RELAY_ONLY : ALL;
    }

    /** Whether the player chose relayed connections only ({@code --force-relay}). */
    public boolean isForceRelay() {
        return !allowHost && !allowReflexive;
    }

    public boolean allows(CandidateType candidateType) {
        // Candidate types LOCAL and STUN can never occur as they are deprecated and not used
        return switch (candidateType) {
            case HOST_CANDIDATE -> allowHost;
            case SERVER_REFLEXIVE_CANDIDATE, PEER_REFLEXIVE_CANDIDATE -> allowReflexive;
            case RELAYED_CANDIDATE -> allowRelay;
            default -> false;
        };
    }
}

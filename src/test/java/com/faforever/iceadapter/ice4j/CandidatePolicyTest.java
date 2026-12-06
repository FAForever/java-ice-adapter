package com.faforever.iceadapter.ice4j;

import static org.ice4j.ice.CandidateType.HOST_CANDIDATE;
import static org.ice4j.ice.CandidateType.PEER_REFLEXIVE_CANDIDATE;
import static org.ice4j.ice.CandidateType.RELAYED_CANDIDATE;
import static org.ice4j.ice.CandidateType.SERVER_REFLEXIVE_CANDIDATE;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class CandidatePolicyTest {

    @Test
    void forceRelayAllowsRelayedCandidatesOnly() {
        CandidatePolicy policy = CandidatePolicy.forForceRelay(true);

        assertSame(CandidatePolicy.RELAY_ONLY, policy);
        assertTrue(policy.isForceRelay());
        assertTrue(policy.allows(RELAYED_CANDIDATE));
        assertFalse(policy.allows(HOST_CANDIDATE));
        assertFalse(policy.allows(SERVER_REFLEXIVE_CANDIDATE));
        assertFalse(policy.allows(PEER_REFLEXIVE_CANDIDATE));
    }

    @Test
    void withoutForceRelayEveryKindIsAllowed() {
        CandidatePolicy policy = CandidatePolicy.forForceRelay(false);

        assertSame(CandidatePolicy.ALL, policy);
        assertFalse(policy.isForceRelay());
        assertTrue(policy.allows(HOST_CANDIDATE));
        assertTrue(policy.allows(SERVER_REFLEXIVE_CANDIDATE));
        assertTrue(policy.allows(PEER_REFLEXIVE_CANDIDATE));
        assertTrue(policy.allows(RELAYED_CANDIDATE));
    }
}

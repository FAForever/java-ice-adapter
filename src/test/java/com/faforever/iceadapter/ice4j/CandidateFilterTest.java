package com.faforever.iceadapter.ice4j;

import static org.ice4j.ice.CandidateType.HOST_CANDIDATE;
import static org.ice4j.ice.CandidateType.RELAYED_CANDIDATE;
import static org.ice4j.ice.CandidateType.SERVER_REFLEXIVE_CANDIDATE;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CandidateFilterTest {

    @Test
    void escalationThatLeavesSomethingIsApplied() {
        assertEquals(
                Set.of(SERVER_REFLEXIVE_CANDIDATE),
                CandidateUtil.usableTypes(
                        List.of(HOST_CANDIDATE, SERVER_REFLEXIVE_CANDIDATE),
                        new CandidatePolicy(false, true, true),
                        true,
                        "test",
                        "our"));
    }

    @Test
    void escalationThatLeavesNothingFallsBackToAllGathered() {
        assertEquals(
                Set.of(HOST_CANDIDATE),
                CandidateUtil.usableTypes(
                        List.of(HOST_CANDIDATE), new CandidatePolicy(false, false, true), true, "test", "our"));
    }

    @Test
    void forcedRelayNeverFallsBack() {
        assertEquals(
                Set.of(),
                CandidateUtil.usableTypes(
                        List.of(HOST_CANDIDATE, SERVER_REFLEXIVE_CANDIDATE),
                        new CandidatePolicy(false, false, true),
                        false,
                        "test",
                        "our"));
    }

    @Test
    void nothingGatheredStaysNothing() {
        assertEquals(
                Set.of(),
                CandidateUtil.usableTypes(List.of(), new CandidatePolicy(false, false, true), true, "test", "our"));
    }

    @Test
    void relayIsKeptWhenItIsAllowed() {
        assertEquals(
                Set.of(RELAYED_CANDIDATE),
                CandidateUtil.usableTypes(
                        List.of(HOST_CANDIDATE, RELAYED_CANDIDATE),
                        new CandidatePolicy(false, false, true),
                        true,
                        "test",
                        "our"));
    }
}

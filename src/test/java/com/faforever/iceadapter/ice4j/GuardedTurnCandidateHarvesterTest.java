package com.faforever.iceadapter.ice4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.ice4j.message.MessageFactory;
import org.ice4j.message.Request;
import org.ice4j.message.Response;
import org.junit.jupiter.api.Test;

class GuardedTurnCandidateHarvesterTest {

    @Test
    void describesAnErrorResponseByItsCodeAndReason() {
        Request allocate = MessageFactory.createAllocateRequest();
        Response quota = MessageFactory.createRefreshErrorResponse((char) 486, "Allocation Quota Reached");

        assertEquals(
                "ALLOCATE-REQUEST refused with 486 Allocation Quota Reached",
                GuardedTurnCandidateHarvester.describeFailure(allocate, quota));
    }

    @Test
    void describesAMissingResponseAsATimeout() {
        Request refresh = MessageFactory.createRefreshRequest(600);

        assertEquals("REFRESH-REQUEST got no response", GuardedTurnCandidateHarvester.describeFailure(refresh, null));
    }

    @Test
    void aRefreshWithLifetimeZeroIsADeletion() {
        assertTrue(GuardedTurnCandidateHarvester.isDeletion(MessageFactory.createRefreshRequest(0)));
        assertFalse(GuardedTurnCandidateHarvester.isDeletion(MessageFactory.createRefreshRequest(600)));
        assertFalse(GuardedTurnCandidateHarvester.isDeletion(MessageFactory.createRefreshRequest()));
        assertFalse(GuardedTurnCandidateHarvester.isDeletion(MessageFactory.createAllocateRequest()));
        assertFalse(GuardedTurnCandidateHarvester.isDeletion(null));
    }
}

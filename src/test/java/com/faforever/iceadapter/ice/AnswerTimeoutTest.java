package com.faforever.iceadapter.ice;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class AnswerTimeoutTest {

    @Test
    void waitsGrowPerLevelUpToTheCap() {
        assertEquals(6000, PeerIceModule.answerTimeoutMillis(0));
        assertEquals(12000, PeerIceModule.answerTimeoutMillis(1));
        assertEquals(24000, PeerIceModule.answerTimeoutMillis(2));
        assertEquals(24000, PeerIceModule.answerTimeoutMillis(7));
        assertEquals(24000, PeerIceModule.answerTimeoutMillis(Integer.MAX_VALUE));
    }

    @Test
    void aLevelBelowZeroWaitsTheFirstWait() {
        assertEquals(6000, PeerIceModule.answerTimeoutMillis(-1));
    }

    @Test
    void fastAnswersGoBackToTheFirstWait() {
        assertEquals(0, PeerIceModule.answerWaitLevelFor(0));
        assertEquals(0, PeerIceModule.answerWaitLevelFor(1000));
        // 1.5 times the answer fits the 6 s wait just so
        assertEquals(0, PeerIceModule.answerWaitLevelFor(4000));
    }

    @Test
    void slowAnswersKeepAWaitWithRoomToSpare() {
        assertEquals(1, PeerIceModule.answerWaitLevelFor(4001));
        assertEquals(1, PeerIceModule.answerWaitLevelFor(8000));
        assertEquals(2, PeerIceModule.answerWaitLevelFor(8001));
        assertEquals(2, PeerIceModule.answerWaitLevelFor(60000));
    }
}

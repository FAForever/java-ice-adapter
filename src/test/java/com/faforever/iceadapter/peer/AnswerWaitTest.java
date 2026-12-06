package com.faforever.iceadapter.peer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.OptionalLong;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class AnswerWaitTest {

    @Test
    void waitsGrowPerLevelUpToTheCap() {
        assertEquals(6000, AnswerWait.timeoutMillis(0));
        assertEquals(12000, AnswerWait.timeoutMillis(1));
        assertEquals(24000, AnswerWait.timeoutMillis(2));
        assertEquals(24000, AnswerWait.timeoutMillis(7));
        assertEquals(24000, AnswerWait.timeoutMillis(Integer.MAX_VALUE));
    }

    @Test
    void aLevelBelowZeroWaitsTheFirstWait() {
        assertEquals(6000, AnswerWait.timeoutMillis(-1));
    }

    @Test
    void fastAnswersGoBackToTheFirstWait() {
        assertEquals(0, AnswerWait.levelFor(0));
        assertEquals(0, AnswerWait.levelFor(1000));
        // 1.5 times the answer fits the 6 s wait just so
        assertEquals(0, AnswerWait.levelFor(4000));
    }

    @Test
    void slowAnswersKeepAWaitWithRoomToSpare() {
        assertEquals(1, AnswerWait.levelFor(4001));
        assertEquals(1, AnswerWait.levelFor(8000));
        assertEquals(2, AnswerWait.levelFor(8001));
        assertEquals(2, AnswerWait.levelFor(60000));
    }

    private final AtomicLong nanos = new AtomicLong(0);
    private final AnswerWait wait = new AnswerWait(nanos::get);

    private void advanceMillis(long millis) {
        nanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(millis));
    }

    @Test
    void theFirstOfferWaitsTheFirstWait() {
        assertEquals(6000, wait.offerSent().timeoutMillis());
    }

    @Test
    void everyExpiredWaitDoublesTheNextUpToTheCap() {
        wait.offerSent();
        assertEquals(12000, wait.expired());
        assertEquals(12000, wait.offerSent().timeoutMillis());
        assertEquals(24000, wait.expired());
        assertEquals(24000, wait.expired());
        assertEquals(24000, wait.offerSent().timeoutMillis());
    }

    @Test
    void onlyTheLatestOfferCounts() {
        AnswerWait.Offer first = wait.offerSent();
        AnswerWait.Offer second = wait.offerSent();

        assertFalse(wait.isLatest(first));
        assertTrue(wait.isLatest(second));
    }

    @Test
    void aConnectionSetsTheWaitFromHowLongItsAnswerTook() {
        wait.offerSent();
        wait.expired();
        wait.expired();
        wait.offerSent();
        advanceMillis(1500);
        wait.answerReceived();

        assertEquals(OptionalLong.of(1500), wait.connected());
        assertEquals(6000, wait.nextTimeoutMillis());
    }

    @Test
    void aSlowAnswerKeepsALongerWait() {
        wait.offerSent();
        advanceMillis(7000);
        wait.answerReceived();

        assertEquals(OptionalLong.of(7000), wait.connected());
        assertEquals(12000, wait.nextTimeoutMillis());
    }

    @Test
    void aConnectionWithoutAnAnswerToTheLatestOfferKeepsTheWait() {
        wait.offerSent();
        advanceMillis(1000);
        wait.answerReceived();
        wait.expired();
        // The next offer forgets the earlier answer
        wait.offerSent();

        assertEquals(OptionalLong.empty(), wait.connected());
        assertEquals(12000, wait.nextTimeoutMillis());
    }
}

package com.faforever.iceadapter.peer;

import java.util.OptionalLong;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;

/**
 * How long a peer waits for the answer to its offer. The answer takes the signalling round trip through the lobby
 * server plus the answerer's gathering, so a slow server or a far-away answerer can need more than the first wait.
 * Every wait that expires doubles the next one, up to a cap; once a connection comes up, the wait is set from how long
 * its answer really took, so it follows the signalling as it is now. Thread-safe.
 */
final class AnswerWait {
    private static final long FIRST_TIMEOUT_MILLIS = 6000;
    private static final long MAX_TIMEOUT_MILLIS = 24000;
    private static final int MAX_LEVEL = 2;

    /** One offer and how long it waits for its answer. */
    record Offer(int id, long timeoutMillis) {}

    private final LongSupplier nanoClock;
    private final AtomicInteger level = new AtomicInteger(0);
    private final AtomicInteger latestOfferId = new AtomicInteger(0);
    // When the latest offer was sent, and how long its answer took to arrive, -1 until it has
    private volatile long offerSentAtNanos;
    private volatile long lastAnswerMillis = -1;

    AnswerWait() {
        this(System::nanoTime);
    }

    AnswerWait(LongSupplier nanoClock) {
        this.nanoClock = nanoClock;
    }

    /** How an offer waits for its answer at {@code level}: 6 s, doubling per level, up to 24 s. */
    static long timeoutMillis(int level) {
        return Math.min(FIRST_TIMEOUT_MILLIS << Math.clamp(level, 0, MAX_LEVEL), MAX_TIMEOUT_MILLIS);
    }

    /** The lowest level whose wait is half as long again as an answer that took {@code answerMillis}. */
    static int levelFor(long answerMillis) {
        int level = 0;
        while (level < MAX_LEVEL && timeoutMillis(level) * 2 < answerMillis * 3) {
            level++;
        }
        return level;
    }

    /** An offer is being sent now: it becomes the latest, and waits as long as the current level says. */
    Offer offerSent() {
        offerSentAtNanos = nanoClock.getAsLong();
        lastAnswerMillis = -1;
        return new Offer(latestOfferId.incrementAndGet(), timeoutMillis(level.get()));
    }

    /** Whether no offer was sent after {@code offer}. */
    boolean isLatest(Offer offer) {
        return offer.id() == latestOfferId.get();
    }

    /** The answer to the latest offer arrived. */
    void answerReceived() {
        lastAnswerMillis = TimeUnit.NANOSECONDS.toMillis(nanoClock.getAsLong() - offerSentAtNanos);
    }

    /** A wait expired without an answer: the next offer waits longer. Returns how long it waits. */
    long expired() {
        return timeoutMillis(level.updateAndGet(it -> Math.min(it + 1, MAX_LEVEL)));
    }

    /**
     * A connection came up: the next offer waits as the latest answer needs. Only now, as an answer to an earlier offer
     * can arrive while the next one waits, and it never connects. Returns how long that answer took, if one arrived.
     */
    OptionalLong connected() {
        long answerMillis = lastAnswerMillis;
        if (answerMillis < 0) {
            return OptionalLong.empty();
        }
        level.set(levelFor(answerMillis));
        return OptionalLong.of(answerMillis);
    }

    /** How long the next offer waits. */
    long nextTimeoutMillis() {
        return timeoutMillis(level.get());
    }
}

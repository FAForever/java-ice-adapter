package com.faforever.iceadapter.util;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class BackgroundStepTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    @Test
    void awaitReturnsOnlyAfterTheStepRan() throws InterruptedException {
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean ran = new AtomicBoolean();
        BackgroundStep step = BackgroundStep.start("test step", () -> {
            await(release);
            ran.set(true);
        });

        Thread waiter = Thread.ofPlatform().start(() -> step.await("The test"));
        waiter.join(100);
        assertTrue(waiter.isAlive(), "await returned before the step finished");
        assertFalse(step.isDone());

        release.countDown();
        waiter.join(TIMEOUT.toMillis());
        assertFalse(waiter.isAlive());
        assertTrue(ran.get());
    }

    @Test
    void aFailedStepCountsAsDone() {
        BackgroundStep step = BackgroundStep.start("failing step", () -> {
            throw new IllegalStateException("expected by the test");
        });

        assertTimeoutPreemptively(TIMEOUT, () -> step.await("The test"));
        assertTrue(step.isDone());
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}

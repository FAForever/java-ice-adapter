package com.faforever.iceadapter.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class SerialExecutorTest {

    private final ExecutorService pool = Executors.newFixedThreadPool(8);
    private final SerialExecutor serial = new SerialExecutor(pool, "test");

    @AfterEach
    void stop() {
        pool.shutdownNow();
    }

    @Test
    void runsTasksInTheOrderTheyWereSubmitted() throws Exception {
        List<Integer> order = Collections.synchronizedList(new ArrayList<>());
        for (int i = 0; i < 1000; i++) {
            int n = i;
            serial.execute(() -> order.add(n));
        }
        CompletableFuture.runAsync(() -> {}, serial).get(5, TimeUnit.SECONDS);

        for (int i = 0; i < 1000; i++) {
            assertEquals(i, order.get(i));
        }
    }

    @Test
    void neverRunsTwoTasksAtOnceEvenWhenSubmittedFromManyThreads() throws Exception {
        AtomicInteger running = new AtomicInteger();
        AtomicInteger overlaps = new AtomicInteger();
        CountDownLatch done = new CountDownLatch(2000);
        for (int i = 0; i < 2000; i++) {
            pool.execute(() -> serial.execute(() -> {
                if (running.incrementAndGet() > 1) {
                    overlaps.incrementAndGet();
                }
                Thread.onSpinWait();
                running.decrementAndGet();
                done.countDown();
            }));
        }

        assertTrue(done.await(10, TimeUnit.SECONDS));
        assertEquals(0, overlaps.get());
    }

    @Test
    void aFailingTaskDoesNotStopTheOnesAfterIt() throws Exception {
        serial.execute(() -> {
            throw new IllegalStateException("expected by the test");
        });

        assertTrue(CompletableFuture.supplyAsync(() -> true, serial).get(5, TimeUnit.SECONDS));
    }

    @Test
    void anErrorInATaskDoesNotStrandTheOnesQueuedBehindIt() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        serial.execute(() -> {
            started.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            throw new AssertionError("expected by the test");
        });
        assertTrue(started.await(5, TimeUnit.SECONDS));
        CompletableFuture<Boolean> queued = CompletableFuture.supplyAsync(() -> true, serial);

        release.countDown();

        assertTrue(queued.get(5, TimeUnit.SECONDS));
    }

    @Test
    void knowsWhetherTheCallerIsOneOfItsTasks() throws Exception {
        assertFalse(serial.isCurrentThread());
        assertTrue(
                CompletableFuture.supplyAsync(serial::isCurrentThread, serial).get(5, TimeUnit.SECONDS));
    }
}

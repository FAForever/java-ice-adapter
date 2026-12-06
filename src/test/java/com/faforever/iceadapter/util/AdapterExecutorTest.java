package com.faforever.iceadapter.util;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class AdapterExecutorTest {

    private final AdapterExecutor executor = new AdapterExecutor();

    @AfterEach
    void stop() {
        executor.shutdownNow();
    }

    @Test
    void runsADelayedTaskAfterItsDelayOnATaskThread() throws Exception {
        long start = System.nanoTime();

        String thread = CompletableFuture.supplyAsync(
                        () -> Thread.currentThread().getName(), executor.after(100, TimeUnit.MILLISECONDS))
                .get(5, TimeUnit.SECONDS);

        assertTrue(System.nanoTime() - start >= TimeUnit.MILLISECONDS.toNanos(100));
        assertNotEquals("adapter-scheduler", thread);
    }

    @Test
    void rejectsNewTasksOnceShutDown() {
        executor.shutdown();

        assertThrows(RejectedExecutionException.class, () -> executor.execute(() -> {}));
    }

    @Test
    void dropsDelayedTasksOnShutdownNow() throws Exception {
        CompletableFuture<Void> delayed =
                CompletableFuture.runAsync(() -> {}, executor.after(200, TimeUnit.MILLISECONDS));

        executor.shutdownNow();
        Thread.sleep(400);

        assertFalse(delayed.isDone());
    }
}

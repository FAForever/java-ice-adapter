package com.faforever.iceadapter.util;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;

/**
 * A startup step that runs on its own thread while the startup goes on, for the code that needs its result to wait
 * for. A step that fails is logged and counts as done: waiting for it never fails.
 */
@Slf4j
public final class BackgroundStep {

    private final String name;
    private final CompletableFuture<Void> done = new CompletableFuture<>();

    private BackgroundStep(String name) {
        this.name = name;
    }

    /** Starts {@code action} on a new thread named after the step, and logs how long it took. */
    public static BackgroundStep start(String name, Runnable action) {
        BackgroundStep step = new BackgroundStep(name);
        Thread.ofPlatform().name(name).daemon().start(() -> step.run(action));
        return step;
    }

    private void run(Runnable action) {
        long start = System.nanoTime();
        try {
            action.run();
            log.info("Startup: {} took {} ms (in the background)", name, millisSince(start));
        } catch (RuntimeException | Error e) {
            log.error("Startup: {} failed after {} ms, going on without it", name, millisSince(start), e);
        } finally {
            done.complete(null);
        }
    }

    /** Waits until the step is done; logs how long {@code waiter} waited, if it had to. */
    public void await(String waiter) {
        if (done.isDone()) {
            return;
        }
        long start = System.nanoTime();
        done.join();
        log.info("{} waited {} ms for the {}", waiter, millisSince(start), name);
    }

    public boolean isDone() {
        return done.isDone();
    }

    private static long millisSince(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }
}

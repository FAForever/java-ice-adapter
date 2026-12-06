package com.faforever.iceadapter.util;

import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Runs the adapter's background tasks, each on a thread of its own, now or after a delay. The adapter owns it and
 * stops it when it closes.
 */
public final class AdapterExecutor implements Executor {

    private final ExecutorService executor = Executors.newThreadPerTaskExecutor(Executors.defaultThreadFactory());

    /** Only waits out delays, then hands each task to {@link #executor}. A daemon, like the JDK's delay scheduler. */
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "adapter-scheduler");
        thread.setDaemon(true);
        return thread;
    });

    @Override
    public void execute(Runnable task) {
        executor.execute(task);
    }

    /** An executor that runs each task it is given on this one after {@code delay}. */
    public Executor after(long delay, TimeUnit unit) {
        return task -> scheduler.schedule(() -> execute(task), delay, unit);
    }

    /** Accepts no new tasks; tasks still waiting for their delay are rejected when it is over. */
    public void shutdown() {
        executor.shutdown();
    }

    /** Interrupts the running tasks and drops the delayed ones. */
    public void shutdownNow() {
        executor.shutdownNow();
        scheduler.shutdownNow();
    }
}

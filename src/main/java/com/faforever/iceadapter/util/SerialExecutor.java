package com.faforever.iceadapter.util;

import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.extern.slf4j.Slf4j;

/**
 * Runs its tasks one after another, in the order they were submitted, on threads of another executor. Code
 * that only runs as its tasks needs no locks, and every task sees what the ones before it did.
 */
@Slf4j
public final class SerialExecutor implements Executor {
    private final Executor executor;
    private final String name;
    private final Queue<Runnable> tasks = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean scheduled = new AtomicBoolean(false);
    private volatile Thread runner;

    /** {@code name} identifies this executor in the log when one of its tasks fails. */
    public SerialExecutor(Executor executor, String name) {
        this.executor = executor;
        this.name = name;
    }

    @Override
    public void execute(Runnable task) {
        tasks.add(task);
        schedule();
    }

    /** Whether the calling thread is running one of this executor's tasks right now. */
    public boolean isCurrentThread() {
        return runner == Thread.currentThread();
    }

    private void schedule() {
        if (!scheduled.compareAndSet(false, true)) {
            return;
        }
        try {
            executor.execute(this::drain);
        } catch (RejectedExecutionException e) {
            scheduled.set(false);
            throw e;
        }
    }

    private void drain() {
        runner = Thread.currentThread();
        try {
            Runnable task;
            while ((task = tasks.poll()) != null) {
                try {
                    task.run();
                } catch (RuntimeException e) {
                    // One failing task must not stop the ones queued after it
                    log.error("{}: a task failed", name, e);
                }
            }
        } finally {
            runner = null;
            scheduled.set(false);
            // Tasks submitted meanwhile, or left behind by an Error escaping a task, would otherwise wait for the
            // next submit
            if (!tasks.isEmpty()) {
                try {
                    schedule();
                } catch (RejectedExecutionException e) {
                    log.debug("{}: the executor no longer runs tasks, {} left", name, tasks.size());
                }
            }
        }
    }
}

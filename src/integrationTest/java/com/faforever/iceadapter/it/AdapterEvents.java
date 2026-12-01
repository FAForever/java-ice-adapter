package com.faforever.iceadapter.it;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Every event one adapter has reported, in order. All of them are kept, so a test can await one that arrived
 * before it started waiting; {@link #mark()} lets it ignore the older ones.
 */
final class AdapterEvents {

    private final List<AdapterEvent> events = new ArrayList<>();
    private final List<Consumer<AdapterEvent>> listeners = new CopyOnWriteArrayList<>();

    /** Called by the transport for each event as it arrives. */
    void record(AdapterEvent event) {
        synchronized (events) {
            events.add(event);
            events.notifyAll();
        }
        listeners.forEach(listener -> listener.accept(event));
    }

    /** Registers a listener for events arriving from now on. */
    void onEvent(Consumer<AdapterEvent> listener) {
        listeners.add(listener);
    }

    /** The number of events received so far, to await only those that arrive after this point. */
    int mark() {
        synchronized (events) {
            return events.size();
        }
    }

    /** Waits for an event of {@code type} matching {@code condition} that arrived after {@code mark}. */
    <T extends AdapterEvent> T await(
            int mark, Class<T> type, Predicate<? super T> condition, String description, Duration timeout)
            throws InterruptedException, TimeoutException {
        long deadline = System.nanoTime() + timeout.toNanos();
        synchronized (events) {
            while (true) {
                for (AdapterEvent event : events.subList(mark, events.size())) {
                    if (type.isInstance(event) && condition.test(type.cast(event))) {
                        return type.cast(event);
                    }
                }
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    throw new TimeoutException("No " + description + " within " + timeout + "; received "
                            + events.subList(mark, events.size()));
                }
                TimeUnit.NANOSECONDS.timedWait(events, remaining);
            }
        }
    }
}

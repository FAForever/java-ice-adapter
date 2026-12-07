package com.faforever.iceadapter.util;

import java.time.Duration;
import java.time.Instant;

/**
 * How long ago the operating system started this process. It includes the JVM's own startup, which no log line before
 * {@code main} can show, and is what the FAF client's connect timeout counts against.
 */
public final class ProcessUptime {
    private ProcessUptime() {}

    /** The milliseconds since the process started, or "?" where the operating system does not tell. */
    public static String millis() {
        return ProcessHandle.current()
                .info()
                .startInstant()
                .map(start ->
                        String.valueOf(Duration.between(start, Instant.now()).toMillis()))
                .orElse("?");
    }
}

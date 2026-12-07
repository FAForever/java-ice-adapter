package com.faforever.iceadapter.util;

import java.util.Arrays;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;
import org.slf4j.spi.LoggingEventBuilder;

/**
 * A logger that adds one key-value pair to every event, e.g. {@code peer=bob(2)}, which the log pattern prints in
 * front of the message. Explicit on every event instead of in the MDC: the work for a peer hops between executors,
 * virtual threads and ice4j's threads, and the MDC stays behind on the first of them.
 *
 * <p>As with {@link Logger}, a {@link Throwable} as the last argument is logged with its stack trace.
 */
public final class ContextLogger {

    /** The key that names the remote player a log line is about, as {@code login(id)}. */
    public static final String PEER = "peer";

    private final Logger logger;
    private final String key;
    private final Object value;

    private ContextLogger(Logger logger, String key, Object value) {
        this.logger = logger;
        this.key = key;
        this.value = value;
    }

    /** Logs as {@code type}'s logger, with {@code peer} under {@link #PEER}. */
    public static ContextLogger forPeer(Class<?> type, String peer) {
        return new ContextLogger(LoggerFactory.getLogger(type), PEER, peer);
    }

    public void trace(String format, Object... args) {
        log(Level.TRACE, format, args);
    }

    public void debug(String format, Object... args) {
        log(Level.DEBUG, format, args);
    }

    public void info(String format, Object... args) {
        log(Level.INFO, format, args);
    }

    public void warn(String format, Object... args) {
        log(Level.WARN, format, args);
    }

    public void error(String format, Object... args) {
        log(Level.ERROR, format, args);
    }

    private void log(Level level, String format, Object[] args) {
        if (!logger.isEnabledForLevel(level)) {
            return;
        }
        LoggingEventBuilder event = logger.atLevel(level).addKeyValue(key, value);
        if (args.length > 0 && args[args.length - 1] instanceof Throwable cause) {
            event = event.setCause(cause);
            args = Arrays.copyOf(args, args.length - 1);
        }
        event.log(format, args);
    }
}

package com.faforever.iceadapter.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.event.KeyValuePair;

class ContextLoggerTest {

    private final Logger logger = (Logger) LoggerFactory.getLogger(ContextLoggerTest.class);
    private final ListAppender<ILoggingEvent> events = new ListAppender<>();
    private final ContextLogger log = ContextLogger.forPeer(ContextLoggerTest.class, "bob(2)");

    @BeforeEach
    void attach() {
        events.start();
        logger.addAppender(events);
        logger.setLevel(Level.DEBUG);
    }

    @AfterEach
    void detach() {
        logger.detachAppender(events);
        logger.setLevel(null);
    }

    @Test
    void everyEventNamesThePeer() {
        log.info("Connected via {}", "relay");

        ILoggingEvent event = events.list.getFirst();
        assertEquals(Level.INFO, event.getLevel());
        assertEquals("Connected via relay", event.getFormattedMessage());
        assertEquals(List.of(new KeyValuePair("peer", "bob(2)")), event.getKeyValuePairs());
        assertNull(event.getThrowableProxy());
    }

    @Test
    void trailingThrowableIsTheCause() {
        log.error("Could not send to {}", "the game", new IllegalStateException("closed"));

        ILoggingEvent event = events.list.getFirst();
        assertEquals("Could not send to the game", event.getFormattedMessage());
        assertEquals(
                IllegalStateException.class.getName(), event.getThrowableProxy().getClassName());
    }

    @Test
    void throwableAloneIsTheCause() {
        log.warn("Failed", new IllegalStateException("closed"));

        ILoggingEvent event = events.list.getFirst();
        assertEquals("Failed", event.getFormattedMessage());
        assertEquals(
                IllegalStateException.class.getName(), event.getThrowableProxy().getClassName());
    }

    @Test
    void disabledLevelLogsNothing() {
        log.trace("Not logged {}", "at all");

        assertTrue(events.list.isEmpty());
    }
}

package com.faforever.iceadapter.peer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The checker against fake callbacks, with an echo every 50 ms and a timeout of 300 ms. */
class PeerConnectivityCheckerModuleTest {

    private final BlockingQueue<byte[]> sent = new LinkedBlockingQueue<>();
    private final CountDownLatch timedOut = new CountDownLatch(1);
    private final PeerConnectivityCheckerModule checker =
            new PeerConnectivityCheckerModule(2, "bob", 50, 300, new PeerConnectivityCheckerModule.Callbacks() {
                @Override
                public void sendEcho(byte[] echo) {
                    sent.add(echo);
                }

                @Override
                public void onEchoTimeout() {
                    timedOut.countDown();
                }

                @Override
                public void onStatisticsChanged() {}
            });

    @AfterEach
    void stop() {
        checker.stop();
    }

    @Test
    void sendsEchoesCarryingItsClock() throws Exception {
        long before = System.currentTimeMillis();
        checker.start();

        byte[] echo = sent.poll(5, TimeUnit.SECONDS);

        assertNotNull(echo);
        assertEquals(WireProtocol.PacketType.ECHO, WireProtocol.typeOf(echo));
        assertTrue(WireProtocol.isValidEcho(echo.length));
        assertTrue(WireProtocol.echoSentAtMillis(echo, 0) >= before);
    }

    @Test
    void reportsAnEchoTimeoutWhenNoEchoComesBack() throws Exception {
        checker.start();

        assertTrue(timedOut.await(5, TimeUnit.SECONDS));
    }

    @Test
    void echoesThatComeBackKeepTheConnectionAndMeasureTheRoundTrip() throws Exception {
        checker.start();
        long until = System.currentTimeMillis() + 1000;
        while (System.currentTimeMillis() < until) {
            byte[] echo = sent.poll(1, TimeUnit.SECONDS);
            if (echo != null) {
                checker.echoReceived(echo, 0, echo.length);
            }
        }

        assertFalse(timedOut.await(0, TimeUnit.MILLISECONDS));
        assertTrue(checker.getEchosReceived() > 5);
        assertEquals(0, checker.getInvalidEchosReceived());
        assertTrue(checker.getAverageRTT() >= 0);
    }

    @Test
    void countsAnEchoOfTheWrongLengthAsInvalid() {
        checker.echoReceived(new byte[] {'e', 1, 2}, 0, 3);

        assertEquals(1, checker.getInvalidEchosReceived());
    }

    @Test
    void stopsSendingOnceStopped() throws Exception {
        checker.start();
        assertNotNull(sent.poll(5, TimeUnit.SECONDS));

        checker.stop();
        Thread.sleep(100);
        sent.clear();

        assertNull(sent.poll(300, TimeUnit.MILLISECONDS));
        assertFalse(timedOut.await(0, TimeUnit.MILLISECONDS));
    }
}

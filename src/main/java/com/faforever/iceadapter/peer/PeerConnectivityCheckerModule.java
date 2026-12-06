package com.faforever.iceadapter.peer;

import com.faforever.iceadapter.util.LockUtil;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

/**
 * Periodically sends echo requests via the ICE data channel and initiates a reconnect after timeout
 * ONLY THE OFFERING ADAPTER of a connection will send echos and reoffer.
 */
@Slf4j
public class PeerConnectivityCheckerModule {

    /** What the checker calls on the peer it checks. */
    interface Callbacks {
        /** Sends {@code echo} to the peer. */
        void sendEcho(byte[] echo);

        /** No echo came back within the timeout; what that means for the connection is for the caller to decide. */
        void onEchoTimeout();

        /** The round trip time or the time of the last answer changed. */
        void onStatisticsChanged();
    }

    private final int remoteId;
    private final String remoteLogin;
    private final int echoIntervalMs;
    private final int echoTimeoutMs;
    private final Callbacks callbacks;
    private final Lock lockIce = new ReentrantLock();
    private volatile boolean running = false;
    private volatile Thread checkerThread;

    @Getter
    private float averageRTT = 0.0f;

    @Getter
    private long lastPacketReceived;

    @Getter
    private long echosReceived = 0;

    @Getter
    private long invalidEchosReceived = 0;

    PeerConnectivityCheckerModule(
            int remoteId, String remoteLogin, int echoIntervalMs, int echoTimeoutMs, Callbacks callbacks) {
        this.remoteId = remoteId;
        this.remoteLogin = remoteLogin;
        this.echoIntervalMs = echoIntervalMs;
        this.echoTimeoutMs = echoTimeoutMs;
        this.callbacks = callbacks;
    }

    void start() {
        LockUtil.executeWithLock(lockIce, () -> {
            if (running) {
                return;
            }

            running = true;
            log.debug("Starting connectivity checker for peer {}", remoteId);

            averageRTT = 0.0f;
            lastPacketReceived = System.currentTimeMillis();

            checkerThread = Thread.ofVirtual()
                    .name(getThreadName())
                    .uncaughtExceptionHandler((t, e) -> log.error("Thread {} crashed unexpectedly", t.getName(), e))
                    .start(this::checkerThread);
        });
    }

    private String getThreadName() {
        return "connectivityChecker-" + remoteId;
    }

    void stop() {
        LockUtil.executeWithLock(lockIce, () -> {
            if (!running) {
                return;
            }

            running = false;

            if (checkerThread != null) {
                checkerThread.interrupt();
                checkerThread = null;
            }
        });
    }

    /**
     * an echo has been received, RTT and last_received will be updated
     * @param data
     * @param offset
     * @param length
     */
    void echoReceived(byte[] data, int offset, int length) {
        echosReceived++;

        if (!WireProtocol.isValidEcho(length)) {
            log.trace("Received echo of wrong length, length: {}", length);
            invalidEchosReceived++;
            return;
        }

        int rtt = (int) (System.currentTimeMillis() - WireProtocol.echoSentAtMillis(data, offset));
        if (averageRTT == 0) {
            averageRTT = rtt;
        } else {
            averageRTT = (float) averageRTT * 0.8f + (float) rtt * 0.2f;
        }

        lastPacketReceived = System.currentTimeMillis();

        callbacks.onStatisticsChanged();
    }

    private void checkerThread() {
        while (!Thread.currentThread().isInterrupted() && running) {
            log.trace("Running connectivity checker");

            callbacks.sendEcho(WireProtocol.encodeEcho(System.currentTimeMillis()));

            callbacks.onStatisticsChanged();

            try {
                Thread.sleep(echoIntervalMs);
            } catch (InterruptedException e) {
                log.warn(
                        "{} (sleeping checkerThread) was interrupted",
                        Thread.currentThread().getName());
                return;
            }

            if (System.currentTimeMillis() - lastPacketReceived > echoTimeoutMs) {
                log.warn(
                        "Didn't receive any answer to echo requests for the past {}ms from {}, aborting connection",
                        echoTimeoutMs,
                        remoteLogin);
                callbacks.onEchoTimeout();
                return;
            }
        }

        log.info("{} stopped gracefully", Thread.currentThread().getName());
    }
}

package com.faforever.iceadapter.ice;

import static com.faforever.iceadapter.debug.Debug.debug;

import com.faforever.iceadapter.util.LockUtil;
import java.util.concurrent.CompletableFuture;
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

    private final PeerIceModule ice;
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

    public PeerConnectivityCheckerModule(PeerIceModule ice) {
        this.ice = ice;
    }

    void start() {
        LockUtil.executeWithLock(lockIce, () -> {
            if (running) {
                return;
            }

            running = true;
            log.debug("Starting connectivity checker for peer {}", ice.getPeer().getRemoteId());

            averageRTT = 0.0f;
            lastPacketReceived = System.currentTimeMillis();

            checkerThread = Thread.ofVirtual()
                    .name(getThreadName())
                    .uncaughtExceptionHandler((t, e) -> log.error("Thread {} crashed unexpectedly", t.getName(), e))
                    .start(this::checkerThread);
        });
    }

    private String getThreadName() {
        return "connectivityChecker-" + ice.getPeer().getRemoteId();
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

        debug().peerConnectivityUpdate(ice.getPeer());
        //      System.out.printf("Received echo from %d after %d ms, averageRTT: %d ms", ice.getPeer().getRemoteId(),
        // rtt, (int) averageRTT);
    }

    private void checkerThread() {
        while (!Thread.currentThread().isInterrupted() && running) {
            log.trace("Running connectivity checker");

            Peer peer = ice.getPeer();
            byte[] data = WireProtocol.encodeEcho(System.currentTimeMillis());

            ice.sendViaIce(data, 0, data.length);

            debug().peerConnectivityUpdate(peer);

            try {
                Thread.sleep(ice.getPeer().getConfig().echoIntervalMs());
            } catch (InterruptedException e) {
                log.warn(
                        "{} (sleeping checkerThread) was interrupted",
                        Thread.currentThread().getName());
                return;
            }

            int timeoutMs = ice.getPeer().getConfig().echoTimeoutMs();
            if (System.currentTimeMillis() - lastPacketReceived > timeoutMs) {
                log.warn(
                        "Didn't receive any answer to echo requests for the past {}ms from {}, aborting connection",
                        timeoutMs,
                        peer.getRemoteLogin());
                CompletableFuture.runAsync(ice::onConnectionLost, ice.getExecutor());
                return;
            }
        }

        log.info("{} stopped gracefully", Thread.currentThread().getName());
    }
}

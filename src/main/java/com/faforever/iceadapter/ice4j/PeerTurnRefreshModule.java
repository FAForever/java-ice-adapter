package com.faforever.iceadapter.ice4j;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.time.Duration;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.ice4j.ice.RelayedCandidate;
import org.ice4j.ice.harvest.StunCandidateHarvest;
import org.ice4j.ice.harvest.TurnCandidateHarvest;
import org.ice4j.message.MessageFactory;
import org.ice4j.message.Request;
import org.ice4j.stack.TransactionID;

/**
 * Sends continuous refresh requests to the turn server
 */
@Slf4j
public class PeerTurnRefreshModule {

    private static final int REFRESH_INTERVAL = (int) Duration.ofMinutes(2).toMillis();

    private static Field harvestField;
    private static Method sendRequestMethod;

    static {
        try {
            harvestField = RelayedCandidate.class.getDeclaredField("turnCandidateHarvest");
            harvestField.setAccessible(true);
            sendRequestMethod = StunCandidateHarvest.class.getDeclaredMethod(
                    "sendRequest", Request.class, boolean.class, TransactionID.class);
            sendRequestMethod.setAccessible(true);
        } catch (NoSuchFieldException | NoSuchMethodException e) {
            log.error("Could not initialize harvestField for turn refreshing.", e);
        }
    }

    private final String remoteLogin;

    @Getter
    private final RelayedCandidate candidate;

    private TurnCandidateHarvest harvest = null;

    private Thread refreshThread;
    private volatile boolean running = true;

    /** Keeps the allocation behind {@code candidate} alive; {@code remoteLogin} names the peer in the log. */
    public PeerTurnRefreshModule(String remoteLogin, RelayedCandidate candidate) {
        this.remoteLogin = remoteLogin;
        this.candidate = candidate;

        try {
            harvest = (TurnCandidateHarvest) harvestField.get(candidate);
        } catch (IllegalAccessException e) {
            log.error("Could not get harvest from candidate.", e);
        }

        if (harvest != null) {
            refreshThread = Thread.startVirtualThread(this::refreshThread);

            log.info("Started turn refresh module for peer {}", remoteLogin);
        }
    }

    private void refreshThread() {
        while (!Thread.currentThread().isInterrupted() && running) {

            Request refreshRequest = MessageFactory.createRefreshRequest(
                    600); // Maximum lifetime of turn is 600 seconds (10 minutes), server may limit this even further

            try {
                TransactionID transactionID =
                        (TransactionID) sendRequestMethod.invoke(harvest, refreshRequest, false, null);

                log.info("Sent turn refresh request.");
            } catch (IllegalAccessException | InvocationTargetException e) {
                log.error("Could not send turn refresh request!", e);
            }

            try {
                Thread.sleep(REFRESH_INTERVAL);
            } catch (InterruptedException e) {
                log.warn("Sleeping refreshThread was interrupted");
                return;
            }
        }
    }

    public void close() {
        running = false;
        if (refreshThread != null) {
            refreshThread.interrupt();
            refreshThread = null;
        }
    }
}

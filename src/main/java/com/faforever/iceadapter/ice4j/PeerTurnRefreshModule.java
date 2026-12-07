package com.faforever.iceadapter.ice4j;

import com.faforever.iceadapter.util.ContextLogger;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.time.Duration;
import lombok.Getter;
import org.ice4j.ice.RelayedCandidate;
import org.ice4j.ice.harvest.StunCandidateHarvest;
import org.ice4j.ice.harvest.TurnCandidateHarvest;
import org.ice4j.message.MessageFactory;
import org.ice4j.message.Request;
import org.ice4j.stack.TransactionID;
import org.slf4j.LoggerFactory;

/**
 * Sends continuous refresh requests to the turn server
 */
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
            LoggerFactory.getLogger(PeerTurnRefreshModule.class)
                    .error("Cannot refresh TURN allocations: ice4j has changed", e);
        }
    }

    private final ContextLogger log;

    @Getter
    private final RelayedCandidate candidate;

    private TurnCandidateHarvest harvest = null;

    private Thread refreshThread;
    private volatile boolean running = true;

    /** Keeps the allocation behind {@code candidate} alive; {@code peer} names the remote player in the log. */
    public PeerTurnRefreshModule(String peer, RelayedCandidate candidate) {
        this.log = ContextLogger.forPeer(PeerTurnRefreshModule.class, peer);
        this.candidate = candidate;

        try {
            harvest = (TurnCandidateHarvest) harvestField.get(candidate);
        } catch (IllegalAccessException e) {
            log.error("Cannot refresh the TURN allocation: could not get its harvest", e);
        }

        if (harvest != null) {
            refreshThread = Thread.startVirtualThread(this::refreshThread);

            log.info("Refreshing the TURN allocation every {} s", REFRESH_INTERVAL / 1000);
        }
    }

    private void refreshThread() {
        while (!Thread.currentThread().isInterrupted() && running) {

            Request refreshRequest = MessageFactory.createRefreshRequest(
                    600); // Maximum lifetime of turn is 600 seconds (10 minutes), server may limit this even further

            try {
                TransactionID transactionID =
                        (TransactionID) sendRequestMethod.invoke(harvest, refreshRequest, false, null);

                log.debug("Sent a TURN refresh request");
            } catch (IllegalAccessException | InvocationTargetException e) {
                log.error("Could not send a TURN refresh request", e);
            }

            try {
                Thread.sleep(REFRESH_INTERVAL);
            } catch (InterruptedException e) {
                log.debug("TURN refresh stopped");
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

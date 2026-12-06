package com.faforever.iceadapter.peer;

import com.faforever.iceadapter.model.IceState;
import java.time.Duration;
import java.util.Optional;

/**
 * When a peer tries to connect again after its connection was lost or an attempt failed. Only the offerer starts a new
 * attempt; the answerer waits for its next offer, so the two never offer at the same time.
 */
final class ReconnectPolicy {
    /** After a failed attempt, so that a peer that cannot be reached is not flooded with offers. */
    static final Duration AFTER_FAILED_ATTEMPT = Duration.ofSeconds(5);

    private ReconnectPolicy() {}

    /**
     * How long to wait before the next attempt, empty if this side does not start one.
     *
     * @param previousState the state the connection was in when it was lost
     * @param localOffer whether this side is the offerer
     */
    static Optional<Duration> delayAfterLoss(IceState previousState, boolean localOffer) {
        if (!localOffer) {
            return Optional.empty();
        }
        // A connection that worked is retried at once; an attempt that never connected only after a pause
        return Optional.of(previousState == IceState.CONNECTED ? Duration.ZERO : AFTER_FAILED_ATTEMPT);
    }
}

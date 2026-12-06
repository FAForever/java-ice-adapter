package com.faforever.iceadapter.ice;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ReconnectPolicyTest {

    @Test
    void theOffererRetriesALostConnectionAtOnce() {
        assertEquals(Optional.of(Duration.ZERO), ReconnectPolicy.delayAfterLoss(IceState.CONNECTED, true));
    }

    @Test
    void theOffererRetriesAFailedAttemptAfterAPause() {
        for (IceState state : new IceState[] {IceState.GATHERING, IceState.AWAITING_CANDIDATES, IceState.CHECKING}) {
            assertEquals(Optional.of(Duration.ofSeconds(5)), ReconnectPolicy.delayAfterLoss(state, true), state.name());
        }
    }

    @Test
    void theAnswererNeverStartsAnAttempt() {
        for (IceState state : IceState.values()) {
            assertEquals(Optional.empty(), ReconnectPolicy.delayAfterLoss(state, false), state.name());
        }
    }
}

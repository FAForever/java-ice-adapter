package com.faforever.iceadapter.ice4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.faforever.iceadapter.model.CandidatesMessage;
import com.faforever.iceadapter.util.AdapterExecutor;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Two attempts in one process, as an offerer and an answerer, over host candidates only: no servers, no adapter. */
@Timeout(60)
class IceAttemptTest {

    private final AdapterExecutor executor = new AdapterExecutor();
    private final IceAttempt offerer = new IceAttempt(true, "offerer");
    private final IceAttempt answerer = new IceAttempt(false, "answerer");

    @AfterEach
    void close() {
        offerer.close();
        answerer.close();
        executor.shutdownNow();
    }

    private void gatherAndExchange() {
        offerer.addHarvesters(List.of(), List.of());
        answerer.addHarvesters(List.of(), List.of());
        offerer.gather(executor);
        answerer.gather(executor);

        CandidatesMessage offer = offerer.localCandidates(1, 2, CandidatePolicy.ALL);
        CandidatesMessage answer = answerer.localCandidates(2, 1, CandidatePolicy.ALL);
        answerer.addRemoteCandidates(offer, CandidatePolicy.ALL);
        offerer.addRemoteCandidates(answer, CandidatePolicy.ALL);
    }

    @Test
    void connectsToAnotherAttempt() throws Exception {
        gatherAndExchange();

        CompletableFuture<IceAttempt.Outcome> answered =
                CompletableFuture.supplyAsync(() -> answerer.connect(Duration.ofSeconds(15)), executor);
        IceAttempt.Outcome offered = offerer.connect(Duration.ofSeconds(15));

        assertEquals(IceAttempt.Outcome.CONNECTED, offered);
        assertEquals(IceAttempt.Outcome.CONNECTED, answered.get(20, TimeUnit.SECONDS));
        assertNotNull(offerer.selectedPair());
        assertNotNull(answerer.selectedPair());
    }

    @Test
    void stopsWaitingOnceClosed() throws Exception {
        gatherAndExchange();
        // Nobody answers the offerer's checks any more, so it would wait until its timeout or until they fail
        answerer.close();

        CompletableFuture<IceAttempt.Outcome> offered =
                CompletableFuture.supplyAsync(() -> offerer.connect(Duration.ofSeconds(30)), executor);
        Thread.sleep(200);
        offerer.close();

        assertEquals(IceAttempt.Outcome.CLOSED, offered.get(5, TimeUnit.SECONDS));
    }

    @Test
    void closingIsIdempotentAndFreesTheAgent() {
        assertNull(offerer.component());

        offerer.close();
        offerer.close();

        assertTrue(offerer.isClosed());
        assertFalse(answerer.isClosed());
    }
}

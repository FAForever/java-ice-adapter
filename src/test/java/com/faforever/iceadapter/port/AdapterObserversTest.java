package com.faforever.iceadapter.port;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.faforever.iceadapter.model.GameState;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class AdapterObserversTest {

    @Test
    void aFailingObserverNeitherStopsTheOthersNorReachesTheCaller() {
        List<AdapterObserver> observers = new ArrayList<>();
        AdapterObserver all = new AdapterObservers.Broadcast(observers);
        RecordingObserver before = new RecordingObserver(false);
        RecordingObserver failing = new RecordingObserver(true);
        RecordingObserver after = new RecordingObserver(false);
        observers.add(before);
        observers.add(failing);
        observers.add(after);

        assertDoesNotThrow(() -> all.gameStateChanged(GameState.LOBBY, GameState.LOBBY));

        assertEquals(List.of(GameState.LOBBY), before.states);
        assertEquals(List.of(GameState.LOBBY), after.states);
    }

    private static final class RecordingObserver implements AdapterObserver {
        private final boolean fail;
        private final List<GameState> states = new ArrayList<>();

        private RecordingObserver(boolean fail) {
            this.fail = fail;
        }

        @Override
        public void gameStateChanged(GameState gameState, GameState currentGameState) {
            if (fail) {
                throw new IllegalStateException("observer broke");
            }
            states.add(gameState);
        }
    }
}

package com.faforever.iceadapter.debug;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.faforever.iceadapter.gpgnet.GameState;
import com.faforever.iceadapter.ice.PeerSnapshot;
import com.faforever.iceadapter.rpc.JsonRpcConnection;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

class DebugFacadeTest {

    @Test
    void aFailingDebuggerNeitherStopsTheOthersNorReachesTheCaller() {
        DebugFacade facade = new DebugFacade();
        RecordingDebugger before = new RecordingDebugger(false);
        RecordingDebugger failing = new RecordingDebugger(true);
        RecordingDebugger after = new RecordingDebugger(false);
        facade.add(before);
        facade.add(failing);
        facade.add(after);

        assertDoesNotThrow(() -> facade.gameStateChanged(GameState.LOBBY, GameState.LOBBY));

        assertEquals(List.of(GameState.LOBBY), before.states);
        assertEquals(List.of(GameState.LOBBY), after.states);
    }

    private static final class RecordingDebugger implements Debugger {
        private final boolean fail;
        private final List<GameState> states = new ArrayList<>();

        private RecordingDebugger(boolean fail) {
            this.fail = fail;
        }

        @Override
        public void gameStateChanged(GameState gameState, GameState currentGameState) {
            if (fail) {
                throw new IllegalStateException("debugger broke");
            }
            states.add(gameState);
        }

        @Override
        public void startupComplete() {}

        @Override
        public void rpcStarted(CompletableFuture<JsonRpcConnection> peerFuture) {}

        @Override
        public void gpgnetStarted() {}

        @Override
        public void gpgnetConnectedDisconnected(boolean connected, GameState gameState) {}

        @Override
        public void connectToPeer(int id, String login, boolean localOffer) {}

        @Override
        public void disconnectFromPeer(int id) {}

        @Override
        public void peerStateChanged(PeerSnapshot peer) {}

        @Override
        public void peerConnectivityUpdate(PeerSnapshot peer) {}
    }
}

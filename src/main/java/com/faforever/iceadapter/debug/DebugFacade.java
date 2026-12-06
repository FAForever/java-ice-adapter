package com.faforever.iceadapter.debug;

import com.faforever.iceadapter.gpgnet.GameState;
import com.faforever.iceadapter.ice.PeerSnapshot;
import com.faforever.iceadapter.rpc.JsonRpcConnection;
import com.faforever.iceadapter.telemetry.CoturnServer;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import lombok.extern.slf4j.Slf4j;

/**
 * Passes every event on to all registered debuggers. A debugger that throws is logged and skipped: diagnostics must
 * neither starve the other debuggers nor break the adapter code that reported the event.
 */
@Slf4j
public class DebugFacade implements Debugger {
    private final List<Debugger> debuggers = new CopyOnWriteArrayList<>();

    public void add(Debugger debugger) {
        debuggers.add(debugger);
    }

    public void remove(Debugger debugger) {
        debuggers.remove(debugger);
    }

    @Override
    public void startupComplete() {
        forEach(Debugger::startupComplete);
    }

    @Override
    public void rpcStarted(CompletableFuture<JsonRpcConnection> peerFuture) {
        forEach(d -> d.rpcStarted(peerFuture));
    }

    @Override
    public void gpgnetStarted() {
        forEach(Debugger::gpgnetStarted);
    }

    @Override
    public void gpgnetConnectedDisconnected(boolean connected, GameState gameState) {
        forEach(d -> d.gpgnetConnectedDisconnected(connected, gameState));
    }

    @Override
    public void gameStateChanged(GameState gameState, GameState currentGameState) {
        forEach(d -> d.gameStateChanged(gameState, currentGameState));
    }

    @Override
    public void connectToPeer(int id, String login, boolean localOffer) {
        forEach(d -> d.connectToPeer(id, login, localOffer));
    }

    @Override
    public void disconnectFromPeer(int id) {
        forEach(d -> d.disconnectFromPeer(id));
    }

    @Override
    public void peerStateChanged(PeerSnapshot peer) {
        forEach(d -> d.peerStateChanged(peer));
    }

    @Override
    public void peerConnectivityUpdate(PeerSnapshot peer) {
        forEach(d -> d.peerConnectivityUpdate(peer));
    }

    @Override
    public void updateCoturnList(Collection<CoturnServer> servers) {
        forEach(d -> d.updateCoturnList(servers));
    }

    private void forEach(Consumer<Debugger> event) {
        for (Debugger debugger : debuggers) {
            try {
                event.accept(debugger);
            } catch (RuntimeException e) {
                log.error(
                        "Debugger {} failed to handle an event",
                        debugger.getClass().getSimpleName(),
                        e);
            }
        }
    }
}

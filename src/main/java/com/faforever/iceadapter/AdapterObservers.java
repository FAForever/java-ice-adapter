package com.faforever.iceadapter;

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
 * The registered {@link AdapterObserver}s. {@link #all()} passes every event on to each of them; one that throws is
 * logged and skipped: watching must neither starve the other observers nor break the adapter code that reported the
 * event.
 */
@Slf4j
public final class AdapterObservers {
    private static final List<AdapterObserver> observers = new CopyOnWriteArrayList<>();
    private static final AdapterObserver ALL = new Broadcast(observers);

    private AdapterObservers() {}

    public static void register(AdapterObserver observer) {
        observers.add(observer);
    }

    public static void remove(AdapterObserver observer) {
        observers.remove(observer);
    }

    /** Reports an event to every registered observer. */
    public static AdapterObserver all() {
        return ALL;
    }

    /** Passes each event on to every observer in {@code observers}. */
    static final class Broadcast implements AdapterObserver {
        private final List<AdapterObserver> observers;

        Broadcast(List<AdapterObserver> observers) {
            this.observers = observers;
        }

        @Override
        public void startupComplete() {
            forEach(AdapterObserver::startupComplete);
        }

        @Override
        public void rpcStarted(CompletableFuture<JsonRpcConnection> peerFuture) {
            forEach(o -> o.rpcStarted(peerFuture));
        }

        @Override
        public void gpgnetStarted() {
            forEach(AdapterObserver::gpgnetStarted);
        }

        @Override
        public void gpgnetConnectedDisconnected(boolean connected, GameState gameState) {
            forEach(o -> o.gpgnetConnectedDisconnected(connected, gameState));
        }

        @Override
        public void gameStateChanged(GameState gameState, GameState currentGameState) {
            forEach(o -> o.gameStateChanged(gameState, currentGameState));
        }

        @Override
        public void connectToPeer(int id, String login, boolean localOffer) {
            forEach(o -> o.connectToPeer(id, login, localOffer));
        }

        @Override
        public void disconnectFromPeer(int id) {
            forEach(o -> o.disconnectFromPeer(id));
        }

        @Override
        public void peerStateChanged(PeerSnapshot peer) {
            forEach(o -> o.peerStateChanged(peer));
        }

        @Override
        public void peerConnectivityUpdate(PeerSnapshot peer) {
            forEach(o -> o.peerConnectivityUpdate(peer));
        }

        @Override
        public void updateCoturnList(Collection<CoturnServer> servers) {
            forEach(o -> o.updateCoturnList(servers));
        }

        @Override
        public void reconnectingAfterLoss(PeerSnapshot peer) {
            forEach(o -> o.reconnectingAfterLoss(peer));
        }

        @Override
        public void clientLostWhileGameLaunches() {
            forEach(AdapterObserver::clientLostWhileGameLaunches);
        }

        private void forEach(Consumer<AdapterObserver> event) {
            for (AdapterObserver observer : observers) {
                try {
                    event.accept(observer);
                } catch (RuntimeException e) {
                    log.error(
                            "Observer {} failed to handle an event",
                            observer.getClass().getSimpleName(),
                            e);
                }
            }
        }
    }
}

package com.faforever.iceadapter.port;

import com.faforever.iceadapter.model.CoturnServer;
import com.faforever.iceadapter.model.GameState;
import com.faforever.iceadapter.model.PeerSnapshot;
import java.util.Collection;
import java.util.concurrent.CompletableFuture;

/**
 * What the adapter reports to whoever watches it: the debug and info windows, the tray icon and telemetry. The adapter
 * only knows this interface; the watchers register with {@link AdapterObservers}. Every method does nothing unless
 * overridden, so a watcher implements only what it shows.
 */
public interface AdapterObserver {

    default void startupComplete() {}

    /** The RPC server is open; {@code clientAddress} completes with the client's address once it connects. */
    default void rpcStarted(CompletableFuture<String> clientAddress) {}

    default void gpgnetStarted() {}

    /**
     * @param connected whether a game is connected now
     * @param gameState the connected game's state, or {@code null} without a game
     */
    default void gpgnetConnectedDisconnected(boolean connected, GameState gameState) {}

    /**
     * @param gameState the state the game reported, passed in rather than read back from the GPGNetServer, which may
     *                  already have dropped or replaced the client that reported it
     * @param currentGameState the state of the game connected now, or {@code null} without a game: not the reported
     *                         one when a replaced game reported it
     */
    default void gameStateChanged(GameState gameState, GameState currentGameState) {}

    default void connectToPeer(int id, String login, boolean localOffer) {}

    default void disconnectFromPeer(int id) {}

    default void peerStateChanged(PeerSnapshot peer) {}

    default void peerConnectivityUpdate(PeerSnapshot peer) {}

    default void updateCoturnList(Collection<CoturnServer> servers) {}

    /** A working connection to {@code peer} was lost and is being rebuilt. */
    default void reconnectingAfterLoss(PeerSnapshot peer) {}

    /** The client went away while the game is launching; the adapter keeps running for the game. */
    default void clientLostWhileGameLaunches() {}
}

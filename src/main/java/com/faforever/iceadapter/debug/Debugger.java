package com.faforever.iceadapter.debug;

import com.faforever.iceadapter.gpgnet.GameState;
import com.faforever.iceadapter.ice.PeerSnapshot;
import com.faforever.iceadapter.rpc.JsonRpcConnection;
import com.faforever.iceadapter.telemetry.CoturnServer;
import java.util.Collection;
import java.util.concurrent.CompletableFuture;

public interface Debugger {

    void startupComplete();

    void rpcStarted(CompletableFuture<JsonRpcConnection> peerFuture);

    void gpgnetStarted();

    /**
     * @param connected whether a game is connected now
     * @param gameState the connected game's state, or {@code null} without a game
     */
    void gpgnetConnectedDisconnected(boolean connected, GameState gameState);

    /**
     * @param gameState the state the game reported, passed in rather than read back from the GPGNetServer, which may
     *                  already have dropped or replaced the client that reported it
     * @param currentGameState the state of the game connected now, or {@code null} without a game: not the reported
     *                         one when a replaced game reported it
     */
    void gameStateChanged(GameState gameState, GameState currentGameState);

    void connectToPeer(int id, String login, boolean localOffer);

    void disconnectFromPeer(int id);

    void peerStateChanged(PeerSnapshot peer);

    void peerConnectivityUpdate(PeerSnapshot peer);

    default void updateCoturnList(Collection<CoturnServer> servers) {}
}

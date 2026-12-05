package com.faforever.iceadapter.debug;

import com.faforever.iceadapter.gpgnet.GameState;
import com.faforever.iceadapter.ice.Peer;
import com.faforever.iceadapter.rpc.JsonRpcConnection;
import com.faforever.iceadapter.telemetry.CoturnServer;
import java.util.Collection;
import java.util.concurrent.CompletableFuture;

public interface Debugger {

    void startupComplete();

    void rpcStarted(CompletableFuture<JsonRpcConnection> peerFuture);

    void gpgnetStarted();

    void gpgnetConnectedDisconnected();

    /**
     * @param gameState the state the game reported, passed in rather than read back from the GPGNetServer, which may
     *                  already have dropped or replaced the client that reported it
     */
    void gameStateChanged(GameState gameState);

    void connectToPeer(int id, String login, boolean localOffer);

    void disconnectFromPeer(int id);

    void peerStateChanged(Peer peer);

    void peerConnectivityUpdate(Peer peer);

    default void updateCoturnList(Collection<CoturnServer> servers) {}
}

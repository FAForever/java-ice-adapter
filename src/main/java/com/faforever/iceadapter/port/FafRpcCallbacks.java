package com.faforever.iceadapter.port;

import com.faforever.iceadapter.model.CandidatesMessage;
import com.faforever.iceadapter.model.PeerSnapshot;
import java.util.List;

public interface FafRpcCallbacks {
    void onHostGame(String mapName);

    void onJoinGame(String remotePlayerLogin, int remotePlayerId);

    void onConnectToPeer(String remotePlayerLogin, int remotePlayerId, boolean offer);

    void onDisconnectFromPeer(int remotePlayerId);

    /**
     * Hands the remote's offer or answer to the peer it came from.
     *
     * @return false if there is no game session or no such peer in it
     */
    boolean onIceMsg(int remotePlayerId, CandidatesMessage message);

    /** The peers of the current game session, empty without one. */
    List<PeerSnapshot> peerSnapshots();

    void close();
}

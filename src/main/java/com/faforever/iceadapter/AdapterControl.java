package com.faforever.iceadapter;

import com.faforever.iceadapter.ice.PeerSnapshot;
import java.util.List;

/** What the debug and info windows may ask of the adapter. */
public interface AdapterControl {

    /** The peers of the current game session, empty without one. */
    List<PeerSnapshot> peerSnapshots();

    /** Drops the connection to a peer of the current game session and connects to it anew. */
    void reconnectToPeer(int remotePlayerId);

    /** Stops the adapter with the given exit status. */
    void stop(int status);
}

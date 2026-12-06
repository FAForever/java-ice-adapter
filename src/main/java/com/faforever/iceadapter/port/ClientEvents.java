package com.faforever.iceadapter.port;

import com.faforever.iceadapter.model.CandidatesMessage;
import java.util.List;

/**
 * What the adapter tells the client (the FAF client, over JSON-RPC). The game connection and the peers report through
 * this, without knowing how it reaches the client.
 */
public interface ClientEvents {

    /** The game connected to or disconnected from the GPGNet server: {@code "Connected"} or {@code "Disconnected"}. */
    void onConnectionStateChanged(String newState);

    /** The game sent a GPGNet message, which the client forwards to the lobby server. */
    void onGpgNetMessageReceived(String header, List<Object> chunks);

    /** Our candidates for a peer, which the client relays to that peer's adapter. */
    void onIceMsg(CandidatesMessage candidatesMessage);

    /** The ICE state of the connection to a peer changed. */
    void onIceConnectionStateChanged(long localPlayerId, long remotePlayerId, String state);

    /** The connection to a peer came up or went down. */
    void onConnected(long localPlayerId, long remotePlayerId, boolean connected);
}

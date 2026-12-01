package com.faforever.iceadapter.it;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

/**
 * What the FAF client tells an adapter, on behalf of the lobby server, independent of the transport: JSON-RPC
 * today, GPGNet messages on the client connection with faf-pioneer's model.
 */
interface AdapterControl {

    /** This player hosts a game on {@code map}. */
    void hostGame(String map) throws Exception;

    /** This player joins the game {@code hostLogin} hosts. */
    void joinGame(String hostLogin, int hostId) throws Exception;

    /** Connect to the peer for {@code remoteId}, replacing any it has; {@code offer} says which side offers. */
    void connectToPeer(String remoteLogin, int remoteId, boolean offer) throws Exception;

    /** Drop the peer for {@code remoteId}. */
    void disconnectFromPeer(int remoteId) throws Exception;

    /** Pass a GPGNet message to the game as it is. */
    void sendToGame(String header, List<?> args) throws Exception;

    /** The adapter's status document. */
    JsonNode status() throws Exception;
}

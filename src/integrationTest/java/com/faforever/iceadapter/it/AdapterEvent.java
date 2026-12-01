package com.faforever.iceadapter.it;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

/**
 * Something an adapter reported to its client, independent of how it travelled: today a JSON-RPC notification,
 * later a GPGNet message on the client connection or an icebreaker event.
 */
sealed interface AdapterEvent {

    /** The game connected to or disconnected from the adapter's GPGNet port. */
    record GameConnection(boolean connected) implements AdapterEvent {}

    /** The adapter's peer for {@code remoteId} connected or lost its connection. */
    record PeerConnected(int remoteId, boolean connected) implements AdapterEvent {}

    /** A GPGNet message the adapter forwarded from the game. */
    record GpgNetMessage(String header, List<String> args) implements AdapterEvent {

        /** The first argument, or {@code null} for a message without any. */
        String firstArg() {
            return args.isEmpty() ? null : args.getFirst();
        }
    }

    /** An ICE message the adapter wants delivered to {@code remoteId}'s adapter. */
    record IceMessage(int remoteId, String payload) implements AdapterEvent {

        @Override
        public String toString() {
            // The payload is a whole candidate list; it would drown a timeout message.
            return "IceMessage[remoteId=" + remoteId + "]";
        }
    }

    /** Anything the tests have no type for. */
    record Other(String name, JsonNode details) implements AdapterEvent {}
}

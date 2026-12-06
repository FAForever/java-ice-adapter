package com.faforever.iceadapter.gpgnet;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** A message the adapter sends to the game over GPGNet: its header and its arguments, in wire order. */
public sealed interface GpgnetMessage {

    String header();

    List<Object> args();

    /** Asks the game, once it is idle, to open its lobby on {@code lobbyPort}. */
    record CreateLobby(int lobbyInitMode, int lobbyPort, String login, int playerId) implements GpgnetMessage {
        /** The game's last argument. What it means is not known; the adapter has always sent 1. */
        private static final int UNKNOWN_LAST_ARGUMENT = 1;

        @Override
        public String header() {
            return "CreateLobby";
        }

        @Override
        public List<Object> args() {
            return List.of(lobbyInitMode, lobbyPort, login, playerId, UNKNOWN_LAST_ARGUMENT);
        }
    }

    /** Hosts a game on {@code mapName}. */
    record HostGame(String mapName) implements GpgnetMessage {
        @Override
        public String header() {
            return "HostGame";
        }

        @Override
        public List<Object> args() {
            return List.of(mapName);
        }
    }

    /** Joins the game of {@code remoteId}, whose traffic the adapter relays on the local {@code port}. */
    record JoinGame(int port, String remoteLogin, int remoteId) implements GpgnetMessage {
        @Override
        public String header() {
            return "JoinGame";
        }

        @Override
        public List<Object> args() {
            return List.of(localAddress(port), remoteLogin, remoteId);
        }
    }

    /** Connects to the peer {@code remoteId}, whose traffic the adapter relays on the local {@code port}. */
    record ConnectToPeer(int port, String remoteLogin, int remoteId) implements GpgnetMessage {
        @Override
        public String header() {
            return "ConnectToPeer";
        }

        @Override
        public List<Object> args() {
            return List.of(localAddress(port), remoteLogin, remoteId);
        }
    }

    /** Drops the peer {@code remoteId}. */
    record DisconnectFromPeer(int remoteId) implements GpgnetMessage {
        @Override
        public String header() {
            return "DisconnectFromPeer";
        }

        @Override
        public List<Object> args() {
            return List.of(remoteId);
        }
    }

    /** A message the client asked to send ({@code sendToGpgNet}), passed on as it is, {@code null}s included. */
    record FromClient(String header, List<Object> args) implements GpgnetMessage {
        public FromClient(String header, Object... args) {
            this(header, Collections.unmodifiableList(Arrays.asList(args.clone())));
        }
    }

    private static String localAddress(int port) {
        return "127.0.0.1:" + port;
    }
}

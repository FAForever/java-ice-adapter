package com.faforever.iceadapter.peer;

import com.faforever.iceadapter.util.LockUtil;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;

/**
 * The local UDP socket on which the game talks to one peer: what the game sends to it goes to the peer, and what the
 * peer sends is written from it to the game's lobby port. The game knows it as {@code 127.0.0.1:<local port>} from
 * {@code JoinGame} / {@code ConnectToPeer}.
 */
@Slf4j
final class GameDataBridge {
    private static final InetAddress LOOPBACK_ADDRESS = initLoopbackAddress();
    private static final int SOCKET_BUFFER_SIZE = 2 * 1024 * 1024;

    @SneakyThrows
    private static InetAddress initLoopbackAddress() {
        return InetAddress.getByName("127.0.0.1");
    }

    /** Takes what the game sent to the peer: the first {@code length} bytes of {@code data}. */
    @FunctionalInterface
    interface GameDataReceiver {
        void onGameData(byte[] data, int length);
    }

    private final String peerIdentifier;
    private final int lobbyPort;
    private final PeerTrafficStats traffic;
    private final DatagramSocket socket;
    private final Lock lockSend = new ReentrantLock();
    private volatile boolean closing = false;

    /** Opens the socket on {@code preferredPort}, or on any free port for 0. */
    GameDataBridge(String peerIdentifier, int preferredPort, int lobbyPort, PeerTrafficStats traffic) {
        this.peerIdentifier = peerIdentifier;
        this.lobbyPort = lobbyPort;
        this.traffic = traffic;
        this.socket = open(preferredPort);
    }

    @SneakyThrows(SocketException.class)
    private DatagramSocket open(int port) {
        try {
            DatagramSocket socket = new DatagramSocket(port);
            socket.setReceiveBufferSize(SOCKET_BUFFER_SIZE);
            socket.setSendBufferSize(SOCKET_BUFFER_SIZE);
            log.debug("Now forwarding data to peer {}", peerIdentifier);
            return socket;
        } catch (SocketException e) {
            log.error("Could not create socket for peer: {}", peerIdentifier, e);
            throw e;
        }
    }

    int getLocalPort() {
        return socket.getLocalPort();
    }

    /** Starts reading what the game sends, until closed or {@code stillCurrent} turns false. */
    void start(Executor executor, BooleanSupplier stillCurrent, GameDataReceiver receiver) {
        CompletableFuture.runAsync(() -> listen(stillCurrent, receiver), executor);
    }

    /** Writes data received from the peer to the game. */
    void sendToGame(byte[] data, int offset, int length) {
        LockUtil.executeWithLock(lockSend, () -> {
            try {
                DatagramPacket packet = new DatagramPacket(data, offset, length, LOOPBACK_ADDRESS, lobbyPort);
                socket.send(packet);
                traffic.writtenToGame(packet.getPort());
            } catch (IOException e) {
                traffic.writeToGameFailed();
                if (closing) {
                    log.debug("Ignoring error the send packet because the connection was closed {}", peerIdentifier);
                } else {
                    log.error(
                            "Error while writing to local FA as peer (probably disconnecting from peer) {}",
                            peerIdentifier,
                            e);
                }
            }
        });
    }

    private void listen(BooleanSupplier stillCurrent, GameDataReceiver receiver) {
        byte[] data = new byte
                [65536]; // 64KiB = UDP MTU, in practice due to ethernet frames being <= 1500 B, this is often not used
        DatagramPacket packet = new DatagramPacket(data, data.length);
        while (!Thread.currentThread().isInterrupted() && stillCurrent.getAsBoolean() && !closing) {
            try {
                packet.setLength(data.length);
                socket.receive(packet);
                traffic.readFromGame(socket.getLocalPort());
                receiver.onGameData(data, packet.getLength());
            } catch (IOException e) {
                if (closing) {
                    log.debug(
                            "Ignoring error the receive packet because the connection was closed as peer {}",
                            peerIdentifier);
                } else {
                    log.debug(
                            "Error while reading from local FA as peer (probably disconnecting from peer) {}",
                            peerIdentifier,
                            e);
                }
                return;
            }
        }
        log.debug(
                "No longer listening for messages from FA for peer {} (interrupted: {}, session replaced: {}, closing: {})",
                peerIdentifier,
                Thread.currentThread().isInterrupted(),
                !stillCurrent.getAsBoolean(),
                closing);
    }

    /** Closes the socket, which ends the reading. */
    void close() {
        closing = true;
        socket.close();
    }
}

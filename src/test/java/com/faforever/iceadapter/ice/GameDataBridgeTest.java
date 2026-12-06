package com.faforever.iceadapter.ice;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.Arrays;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Plays the game with a UDP socket on its "lobby port" and the peer with a queue. */
class GameDataBridgeTest {

    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final BlockingQueue<byte[]> toPeer = new LinkedBlockingQueue<>();
    private DatagramSocket game;
    private GameDataBridge bridge;

    @BeforeEach
    void open() throws Exception {
        game = new DatagramSocket(0, InetAddress.getLoopbackAddress());
        game.setSoTimeout(5000);
        bridge = new GameDataBridge("peer(1)", 0, game.getLocalPort(), new PeerTrafficStats("peer(1)"));
    }

    @AfterEach
    void close() {
        bridge.close();
        game.close();
        executor.shutdownNow();
    }

    private void start() {
        bridge.start(executor, () -> true, (data, length) -> toPeer.add(Arrays.copyOf(data, length)));
    }

    private void gameSends(byte[] data) throws Exception {
        game.send(new DatagramPacket(data, data.length, InetAddress.getLoopbackAddress(), bridge.getLocalPort()));
    }

    @Test
    void passesWhatTheGameSendsToThePeer() throws Exception {
        start();

        gameSends(new byte[] {1, 2, 3});

        assertArrayEquals(new byte[] {1, 2, 3}, toPeer.poll(5, TimeUnit.SECONDS));
    }

    @Test
    void writesWhatThePeerSendsToTheGamesLobbyPort() throws Exception {
        bridge.sendToGame(new byte[] {'d', 7, 8, 9}, 1, 3);

        byte[] buffer = new byte[16];
        DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
        game.receive(packet);
        assertArrayEquals(new byte[] {7, 8, 9}, Arrays.copyOf(buffer, packet.getLength()));
        assertEquals(bridge.getLocalPort(), packet.getPort());
    }

    @Test
    void stopsReadingOnceClosed() throws Exception {
        start();
        int port = bridge.getLocalPort();

        bridge.close();
        game.send(new DatagramPacket(new byte[] {1}, 1, InetAddress.getLoopbackAddress(), port));

        assertNull(toPeer.poll(300, TimeUnit.MILLISECONDS));
    }

    @Test
    void stopsReadingWhenItsSessionIsReplaced() throws Exception {
        bridge.start(executor, () -> false, (data, length) -> toPeer.add(Arrays.copyOf(data, length)));

        gameSends(new byte[] {1});

        assertNull(toPeer.poll(300, TimeUnit.MILLISECONDS));
        assertTrue(bridge.getLocalPort() > 0);
    }
}

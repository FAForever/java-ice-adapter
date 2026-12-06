package com.faforever.iceadapter.peer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.Arrays;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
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
        start(() -> true);
    }

    /** Starts the bridge; the returned future completes when its reader has ended. */
    private CompletableFuture<Void> start(BooleanSupplier stillCurrent) {
        CompletableFuture<Void> readerEnded = new CompletableFuture<>();
        Executor tracking = task -> executor.execute(() -> {
            try {
                task.run();
            } finally {
                readerEnded.complete(null);
            }
        });
        bridge.start(tracking, stillCurrent, (data, length) -> toPeer.add(Arrays.copyOf(data, length)));
        return readerEnded;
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
        CompletableFuture<Void> readerEnded = start(() -> true);
        // Let the reader block in receive, so closing has to wake it
        Thread.sleep(100);

        bridge.close();

        readerEnded.get(5, TimeUnit.SECONDS);
    }

    @Test
    void stopsReadingWhenItsSessionIsReplaced() throws Exception {
        CompletableFuture<Void> readerEnded = start(() -> false);

        readerEnded.get(5, TimeUnit.SECONDS);
        gameSends(new byte[] {1});
        assertNull(toPeer.poll(300, TimeUnit.MILLISECONDS));
    }
}

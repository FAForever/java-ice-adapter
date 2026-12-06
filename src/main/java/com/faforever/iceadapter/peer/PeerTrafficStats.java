package com.faforever.iceadapter.peer;

import java.util.concurrent.atomic.AtomicLong;
import lombok.extern.slf4j.Slf4j;

/**
 * Counts one peer's game datagrams at each hop between the two games: read from the local game, sent via ICE,
 * received via ICE, written to the local game. It logs the first datagram at each hop and the totals when the peer
 * closes, so a log shows where traffic stops without a line per datagram.
 */
@Slf4j
final class PeerTrafficStats {

    private final String peer;

    private final AtomicLong fromGame = new AtomicLong();
    private final AtomicLong sentViaIce = new AtomicLong();
    private final AtomicLong droppedNotConnected = new AtomicLong();
    private final AtomicLong receivedViaIce = new AtomicLong();
    private final AtomicLong toGame = new AtomicLong();
    private final AtomicLong toGameFailed = new AtomicLong();

    // Per ICE connection, so a reconnect logs its first datagrams again.
    private volatile boolean sentSinceConnected;
    private volatile boolean receivedSinceConnected;

    PeerTrafficStats(String peer) {
        this.peer = peer;
    }

    void readFromGame(int port) {
        if (fromGame.incrementAndGet() == 1) {
            log.info("{}: first datagram from the game, on port {}", peer, port);
        }
    }

    void droppedNotConnected() {
        droppedNotConnected.incrementAndGet();
    }

    void iceConnected() {
        sentSinceConnected = false;
        receivedSinceConnected = false;
    }

    void sentViaIce() {
        sentViaIce.incrementAndGet();
        if (!sentSinceConnected) {
            sentSinceConnected = true;
            log.info("{}: first game datagram sent via ICE on this connection", peer);
        }
    }

    void receivedViaIce() {
        receivedViaIce.incrementAndGet();
        if (!receivedSinceConnected) {
            receivedSinceConnected = true;
            log.info("{}: first game datagram received via ICE on this connection", peer);
        }
    }

    void writtenToGame(int lobbyPort) {
        if (toGame.incrementAndGet() == 1) {
            log.info("{}: first datagram written to the game's lobby port {}", peer, lobbyPort);
        }
    }

    void writeToGameFailed() {
        toGameFailed.incrementAndGet();
    }

    void logTotals() {
        log.info(
                "{}: game datagrams from game {}, sent via ICE {}, dropped before ICE connected {},"
                        + " received via ICE {}, written to game {}, failed to write to game {}",
                peer,
                fromGame.get(),
                sentViaIce.get(),
                droppedNotConnected.get(),
                receivedViaIce.get(),
                toGame.get(),
                toGameFailed.get());
    }
}

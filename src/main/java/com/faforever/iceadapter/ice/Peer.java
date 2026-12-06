package com.faforever.iceadapter.ice;

import com.faforever.iceadapter.AdapterConfig;
import com.faforever.iceadapter.IceAdapter;
import java.util.concurrent.CompletableFuture;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

/**
 * Represents a peer in the current game session which we are connected to
 */
@Getter
@Slf4j
public class Peer {
    private final GameSession gameSession;
    private final AdapterConfig config;

    private final int remoteId;
    private final String remoteLogin;
    private final boolean localOffer; // Do we offer or are we waiting for a remote offer
    private final int preferredPort;

    public volatile boolean closing = false;

    private final PeerIceModule ice;
    private final GameDataBridge gameData; // Socket on which we are listening for FA / sending data to FA
    private final PeerTrafficStats traffic;

    public Peer(GameSession gameSession, int remoteId, String remoteLogin, boolean localOffer, int preferredPort) {
        this.gameSession = gameSession;
        this.config = gameSession.getConfig();
        this.remoteId = remoteId;
        this.remoteLogin = remoteLogin;
        this.localOffer = localOffer;
        this.preferredPort = preferredPort;
        this.ice = new PeerIceModule(
                this,
                gameSession.getClientEvents(),
                gameSession.getCandidatePolicy(),
                gameSession.getIceServers(),
                gameSession.getExecutor());
        this.traffic = new PeerTrafficStats(getPeerIdentifier());

        log.debug(
                "Peer created: {}, localOffer: {}, preferredPort: {}", getPeerIdentifier(), localOffer, preferredPort);

        gameData = new GameDataBridge(getPeerIdentifier(), preferredPort, config.lobbyPort(), traffic);

        gameData.start(
                gameSession.getExecutor(), () -> IceAdapter.getGameSession() == gameSession, ice::onFaDataReceived);

        if (localOffer) {
            CompletableFuture.runAsync(ice::initiateIce, gameSession.getExecutor());
        }
    }

    public int getLocalPort() {
        return gameData.getLocalPort();
    }

    /** What the diagnostics show about this peer right now. */
    public PeerSnapshot snapshot() {
        return ice.snapshot(getLocalPort());
    }

    /**
     * Forwards data received on ICE to FA
     */
    void onIceDataReceived(byte[] data, int offset, int length) {
        gameData.sendToGame(data, offset, length);
    }

    public void close() {
        if (closing) {
            return;
        }

        log.info("Closing peer for player {}", getPeerIdentifier());

        closing = true;
        gameData.close();
        traffic.logTotals();

        ice.close();
    }

    /**
     * @return %username%(%id%)
     */
    public String getPeerIdentifier() {
        return "%s(%d)".formatted(this.remoteLogin, this.remoteId);
    }
}

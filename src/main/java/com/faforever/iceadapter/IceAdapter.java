package com.faforever.iceadapter;

import com.faforever.iceadapter.debug.Debug;
import com.faforever.iceadapter.gpgnet.GPGNetServer;
import com.faforever.iceadapter.gpgnet.GameConnectionListener;
import com.faforever.iceadapter.gpgnet.GameState;
import com.faforever.iceadapter.gpgnet.GpgnetMessage;
import com.faforever.iceadapter.ice.CandidatesMessage;
import com.faforever.iceadapter.ice.GameSession;
import com.faforever.iceadapter.ice.IceServerRegistry;
import com.faforever.iceadapter.ice.Peer;
import com.faforever.iceadapter.ice.PeerSnapshot;
import com.faforever.iceadapter.rpc.RPCService;
import com.faforever.iceadapter.util.AdapterExecutor;
import com.faforever.iceadapter.util.LockUtil;
import com.faforever.iceadapter.util.NetworkAdapters;
import com.faforever.iceadapter.util.TrayIcon;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.*;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import lombok.extern.slf4j.Slf4j;
import org.ice4j.ice.AgentConfig;
import org.ice4j.ice.harvest.HarvestConfig;

/**
 * The adapter: builds the servers from its settings, wires them together and reacts to the client's calls and to the
 * game's connection.
 */
@Slf4j
public class IceAdapter implements AutoCloseable, FafRpcCallbacks, GameConnectionListener, AdapterControl {
    private static final String VERSION = Optional.ofNullable(
                    IceAdapter.class.getPackage().getImplementationVersion())
            .orElse("SNAPSHOT");

    /**
     * ice4j drops every candidate pair beyond this from the check list. Its default of 100 is full of host pairs once
     * both players have about ten addresses (virtual adapters, VPNs, IPv6 temporary addresses), and then the reflexive
     * and relayed pairs that could connect are never checked.
     */
    static final int MAX_CHECK_LIST_SIZE = 500;

    private final AdapterConfig config;
    private final GPGNetServer gpgNetServer = new GPGNetServer();
    private final RPCService rpcService = new RPCService();
    private final IceServerRegistry iceServers;
    private final AdapterExecutor executor = new AdapterExecutor();

    // The current game session, from HostGame or JoinGame until the game disconnects; null outside one
    private volatile GameSession gameSession;
    private final Lock lockGameSession = new ReentrantLock();

    public IceAdapter(AdapterConfig config) {
        this.config = config;
        this.iceServers = new IceServerRegistry(config.pingCount(), executor);
    }

    /** Before anything else touches ice4j: it reads its configuration once. */
    private void configureIce4j() {
        System.setProperty("ice4j.ice.max-check-list-size", String.valueOf(MAX_CHECK_LIST_SIZE));
        List<String> skipped = NetworkAdapters.logAndChooseSkipped(config.allNetworkAdapters());
        if (!skipped.isEmpty()) {
            // The legacy key takes a list in one string; ice4j matches each name exactly
            System.setProperty("org.ice4j.ice.harvest.BLOCKED_INTERFACES", String.join(";", skipped));
        }
        log.info(
                "ice4j: check list size {}, adapters not gathered on {}",
                AgentConfig.config.getMaxCheckListSize(),
                HarvestConfig.config.getBlockedInterfaces());
    }

    public void start() {
        configureIce4j();

        Debug.init(config, executor, this);

        TrayIcon.create(executor);

        gpgNetServer.init(config, rpcService, executor, this);
        rpcService.init(config, gpgNetServer, iceServers, this);

        AdapterObservers.all().startupComplete();
    }

    @Override
    public void onHostGame(String mapName) {
        log.info("onHostGame");
        createGameSession();
        gpgNetServer.send(new GpgnetMessage.HostGame(mapName));
    }

    @Override
    public void onJoinGame(String remotePlayerLogin, int remotePlayerId) {
        log.info("onJoinGame {} {}", remotePlayerId, remotePlayerLogin);
        createGameSession();
        int port = gameSession.connectToPeer(remotePlayerLogin, remotePlayerId, false, 0);

        gpgNetServer.send(new GpgnetMessage.JoinGame(port, remotePlayerLogin, remotePlayerId));
    }

    @Override
    public void onConnectToPeer(String remotePlayerLogin, int remotePlayerId, boolean offer) {
        if (gpgNetServer.isConnected()
                && gpgNetServer.getGameState().isPresent()
                && (gpgNetServer.getGameState().get() == GameState.LAUNCHING
                        || gpgNetServer.getGameState().get() == GameState.ENDED)) {
            log.warn("Game ended or in progress, ABORTING connectToPeer");
            return;
        }

        log.info("onConnectToPeer {} {}, offer: {}", remotePlayerId, remotePlayerLogin, offer);
        int port = gameSession.connectToPeer(remotePlayerLogin, remotePlayerId, offer, 0);

        gpgNetServer.send(new GpgnetMessage.ConnectToPeer(port, remotePlayerLogin, remotePlayerId));
    }

    @Override
    public void onDisconnectFromPeer(int remotePlayerId) {
        log.info("onDisconnectFromPeer {}", remotePlayerId);
        gameSession.disconnectFromPeer(remotePlayerId);

        gpgNetServer.send(new GpgnetMessage.DisconnectFromPeer(remotePlayerId));
    }

    private void createGameSession() {
        LockUtil.executeWithLock(lockGameSession, () -> {
            if (gameSession != null) {
                gameSession.close();
                gameSession = null;
            }

            gameSession = new GameSession(config, rpcService, iceServers, executor);
        });
    }

    /**
     * Triggered by losing gpgnet connection to FA.
     * Closes the active Game/ICE session
     */
    @Override
    public void onGameConnectionLost() {
        LockUtil.executeWithLock(lockGameSession, () -> {
            if (gameSession != null) {
                log.info("FA SHUTDOWN, closing everything");
                gameSession.close();
                gameSession = null;
                // Do not put code outside of this if clause, else it will be executed multiple times
            }
        });
    }

    @Override
    public void onGameEnded() {
        GameSession current = gameSession;
        if (current != null) {
            current.setGameEnded(true);
            log.info("GameEnded received, stopping reconnects...");
        }
    }

    @Override
    public void onServerFailed() {
        close(-1);
    }

    @Override
    public void close() {
        this.close(0);
    }

    /**
     * Stop the ICE adapter
     */
    public void close(int status) {
        log.info("close() - stopping the adapter. Status: {}", status);

        onGameConnectionLost(); // will close gameSession aswell
        gpgNetServer.close();
        rpcService.close();
        Debug.close();
        TrayIcon.close();

        executor.shutdown();
        // On the JDK's delay scheduler, not the adapter's, which this stops
        CompletableFuture.runAsync(executor::shutdownNow, CompletableFuture.delayedExecutor(250, TimeUnit.MILLISECONDS))
                .thenRunAsync(() -> System.exit(status), CompletableFuture.delayedExecutor(250, TimeUnit.MILLISECONDS));
    }

    public static String getVersion() {
        return VERSION;
    }

    @Override
    public boolean onIceMsg(int remotePlayerId, CandidatesMessage message) {
        GameSession current = gameSession;
        // Unlikely to be missing: the session comes with HostGame/JoinGame, the peer with ConnectToPeer
        Peer peer = current == null ? null : current.getPeers().get(remotePlayerId);
        if (peer == null) {
            return false;
        }
        peer.getIce().onIceMessageReceived(message);
        return true;
    }

    @Override
    public List<PeerSnapshot> peerSnapshots() {
        GameSession current = gameSession;
        return current == null
                ? List.of()
                : current.getPeers().values().stream().map(Peer::snapshot).toList();
    }

    @Override
    public void reconnectToPeer(int remotePlayerId) {
        GameSession current = gameSession;
        if (current != null) {
            current.reconnectToPeer(remotePlayerId);
        }
    }

    @Override
    public void stop(int status) {
        close(status);
    }
}

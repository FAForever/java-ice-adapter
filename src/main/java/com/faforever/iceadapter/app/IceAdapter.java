package com.faforever.iceadapter.app;

import com.faforever.iceadapter.client.RPCService;
import com.faforever.iceadapter.config.AdapterConfig;
import com.faforever.iceadapter.diagnostics.Debug;
import com.faforever.iceadapter.diagnostics.TrayIcon;
import com.faforever.iceadapter.game.GPGNetServer;
import com.faforever.iceadapter.ice4j.IceServerRegistry;
import com.faforever.iceadapter.model.CandidatesMessage;
import com.faforever.iceadapter.model.GameState;
import com.faforever.iceadapter.model.GpgnetMessage;
import com.faforever.iceadapter.model.PeerSnapshot;
import com.faforever.iceadapter.peer.GameSession;
import com.faforever.iceadapter.peer.Peer;
import com.faforever.iceadapter.port.AdapterControl;
import com.faforever.iceadapter.port.AdapterObservers;
import com.faforever.iceadapter.port.FafRpcCallbacks;
import com.faforever.iceadapter.port.GameConnectionListener;
import com.faforever.iceadapter.util.AdapterExecutor;
import com.faforever.iceadapter.util.BackgroundStep;
import com.faforever.iceadapter.util.ContextLogger;
import com.faforever.iceadapter.util.LockUtil;
import com.faforever.iceadapter.util.NetworkAdapters;
import com.faforever.iceadapter.util.ProcessUptime;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.ice4j.ice.AgentConfig;
import org.ice4j.ice.harvest.HarvestConfig;

/**
 * The adapter: builds the servers from its settings, wires them together and reacts to the client's calls and to the
 * game's connection.
 */
@Slf4j
public class IceAdapter implements AutoCloseable, FafRpcCallbacks, GameConnectionListener, AdapterControl {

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

    /** Set from {@link #start()}; a game session waits for it, because ice4j reads its configuration only once. */
    private volatile BackgroundStep ice4jConfiguration;

    // The current game session, from HostGame or JoinGame until the game disconnects; null outside one
    private volatile GameSession gameSession;
    private final Lock lockGameSession = new ReentrantLock();

    public IceAdapter(AdapterConfig config) {
        this.config = config;
        this.iceServers = new IceServerRegistry(config.pingCount(), executor);
    }

    /**
     * Sets ice4j's configuration, before ice4j reads it once, when the first game session builds an agent. Off the
     * way to the RPC server: listing the network adapters and loading ice4j's configuration library (Kotlin reflection
     * and Typesafe Config, about 1400 classes) took 0.2 s on a fast machine, and slow ones are many times slower.
     */
    private void configureIce4j() {
        System.setProperty("ice4j.ice.max-check-list-size", String.valueOf(MAX_CHECK_LIST_SIZE));
        // ice4j prints the remote addresses in its log lines, and players post their logs in public bug reports
        System.setProperty("ice4j.redact-remote-addresses", "true");
        List<String> skipped = NetworkAdapters.logAndChooseSkipped(config.allNetworkAdapters());
        if (!skipped.isEmpty()) {
            // The legacy key takes a list in one string; ice4j matches each name exactly
            System.setProperty("org.ice4j.ice.harvest.BLOCKED_INTERFACES", String.join(";", skipped));
        }
        log.info(
                "ice4j: check list size {}, remote addresses redacted {}, adapters not gathered on {}",
                AgentConfig.config.getMaxCheckListSize(),
                AgentConfig.config.getRedactRemoteAddresses(),
                HarvestConfig.config.getBlockedInterfaces());
    }

    /**
     * Opens the servers before the tray icon: the FAF client stops trying to connect after about 12 s, and creating
     * the tray icon took up to 6 s on a slow machine. The client then started the game without an adapter it could
     * talk to, and the game hung in the lobby.
     */
    public void start() {
        ice4jConfiguration = BackgroundStep.start("ice4j configuration", this::configureIce4j);

        // Before the servers: telemetry registers here, and must see them start
        timed("telemetry", () -> Debug.init(config, executor, this));

        timed("GPGNet server", () -> gpgNetServer.init(config, rpcService, executor, this));
        boolean rpcOpen = timed("RPC server", () -> rpcService.init(config, gpgNetServer, iceServers, this));
        if (rpcOpen) {
            log.info("Ready for the FAF client, the process started {} ms ago", ProcessUptime.millis());
        } else {
            log.error(
                    "The FAF client cannot connect: the RPC server did not open. The process started {} ms ago",
                    ProcessUptime.millis());
        }

        AdapterObservers.all().startupComplete();

        timed("tray icon", () -> TrayIcon.create(executor));
    }

    /** Runs one step of the startup and logs how long it took, to tell from a log where a slow start lost its time. */
    private static void timed(String step, Runnable action) {
        timed(step, () -> {
            action.run();
            return null;
        });
    }

    private static <T> T timed(String step, Supplier<T> action) {
        long start = System.nanoTime();
        T result = action.get();
        log.info("Startup: {} took {} ms", step, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
        return result;
    }

    @Override
    public void onHostGame(String mapName) {
        log.info("Hosting a game on {}", mapName);
        createGameSession();
        gpgNetServer.send(new GpgnetMessage.HostGame(mapName));
    }

    @Override
    public void onJoinGame(String remotePlayerLogin, int remotePlayerId) {
        log.atInfo()
                .addKeyValue(ContextLogger.PEER, Peer.identifier(remotePlayerLogin, remotePlayerId))
                .log("Joining the game of this player");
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
            log.atWarn()
                    .addKeyValue(ContextLogger.PEER, Peer.identifier(remotePlayerLogin, remotePlayerId))
                    .log("Not connecting: the game is {}", gpgNetServer.getGameStateString());
            return;
        }

        log.atInfo()
                .addKeyValue(ContextLogger.PEER, Peer.identifier(remotePlayerLogin, remotePlayerId))
                .log(offer ? "Connecting, we offer" : "Connecting, they offer");
        int port = gameSession.connectToPeer(remotePlayerLogin, remotePlayerId, offer, 0);

        gpgNetServer.send(new GpgnetMessage.ConnectToPeer(port, remotePlayerLogin, remotePlayerId));
    }

    @Override
    public void onDisconnectFromPeer(int remotePlayerId) {
        log.info("Disconnecting from player {}", remotePlayerId);
        gameSession.disconnectFromPeer(remotePlayerId);

        gpgNetServer.send(new GpgnetMessage.DisconnectFromPeer(remotePlayerId));
    }

    private void createGameSession() {
        ice4jConfiguration.await("The game session");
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
                log.info("Lost the game, closing every connection");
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
            log.info("The game has ended, no more reconnects");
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
        log.info("Stopping the adapter, exit status {}", status);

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

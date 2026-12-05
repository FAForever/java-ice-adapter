package com.faforever.iceadapter;

import static com.faforever.iceadapter.debug.Debug.debug;

import com.faforever.iceadapter.debug.Debug;
import com.faforever.iceadapter.gpgnet.GPGNetServer;
import com.faforever.iceadapter.gpgnet.GameState;
import com.faforever.iceadapter.ice.GameSession;
import com.faforever.iceadapter.ice.PeerIceModule;
import com.faforever.iceadapter.rpc.RPCService;
import com.faforever.iceadapter.util.ExecutorHolder;
import com.faforever.iceadapter.util.LockUtil;
import com.faforever.iceadapter.util.NetworkAdapters;
import com.faforever.iceadapter.util.TrayIcon;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import lombok.extern.slf4j.Slf4j;
import org.ice4j.ice.AgentConfig;
import org.ice4j.ice.harvest.HarvestConfig;
import picocli.CommandLine;

@CommandLine.Command(
        name = "faf-ice-adapter",
        mixinStandardHelpOptions = true,
        usageHelpAutoWidth = true,
        description = "An ice (RFC 5245) based network bridge between FAF client and ForgedAlliance.exe")
@Slf4j
public class IceAdapter implements Callable<Integer>, AutoCloseable, FafRpcCallbacks {
    private static IceAdapter INSTANCE;
    private static String VERSION = "SNAPSHOT";
    private static volatile GameSession GAME_SESSION;

    @CommandLine.ArgGroup(exclusive = false)
    private IceOptions iceOptions;

    private AdapterConfig config;
    private GPGNetServer gpgNetServer;
    private RPCService rpcService;

    private final ExecutorService executor = ExecutorHolder.getExecutor();
    private static final Lock lockGameSession = new ReentrantLock();

    /**
     * ice4j drops every candidate pair beyond this from the check list. Its default of 100 is full of host pairs once
     * both players have about ten addresses (virtual adapters, VPNs, IPv6 temporary addresses), and then the reflexive
     * and relayed pairs that could connect are never checked.
     */
    static final int MAX_CHECK_LIST_SIZE = 500;

    public static void main(String[] args) {
        new CommandLine(new IceAdapter()).setUnmatchedArgumentsAllowed(true).execute(args);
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

    @Override
    public Integer call() {
        INSTANCE = this;

        start();
        return 0;
    }

    public void start() {
        determineVersion();
        log.info("Version: {}", VERSION);
        config = AdapterConfig.from(iceOptions);
        configureIce4j();

        Debug.DELAY_UI_MS = config.delayUiMs();
        Debug.ENABLE_DEBUG_WINDOW = config.debugWindow();
        Debug.ENABLE_INFO_WINDOW = config.infoWindow();
        Debug.init(config);

        TrayIcon.create();

        PeerIceModule.setForceRelay(config.forceRelay());
        gpgNetServer = new GPGNetServer();
        rpcService = new RPCService();
        gpgNetServer.init(config, rpcService);
        rpcService.init(config, gpgNetServer, this);

        PeerIceModule.setRpcService(rpcService);

        debug().startupComplete();
    }

    @Override
    public void onHostGame(String mapName) {
        log.info("onHostGame");
        createGameSession();
        sendToGpgNet("HostGame", mapName);
    }

    @Override
    public void onJoinGame(String remotePlayerLogin, int remotePlayerId) {
        log.info("onJoinGame {} {}", remotePlayerId, remotePlayerLogin);
        createGameSession();
        int port = GAME_SESSION.connectToPeer(remotePlayerLogin, remotePlayerId, false, 0);

        sendToGpgNet("JoinGame", "127.0.0.1:" + port, remotePlayerLogin, remotePlayerId);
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
        int port = GAME_SESSION.connectToPeer(remotePlayerLogin, remotePlayerId, offer, 0);

        sendToGpgNet("ConnectToPeer", "127.0.0.1:" + port, remotePlayerLogin, remotePlayerId);
    }

    @Override
    public void onDisconnectFromPeer(int remotePlayerId) {
        log.info("onDisconnectFromPeer {}", remotePlayerId);
        GAME_SESSION.disconnectFromPeer(remotePlayerId);

        sendToGpgNet("DisconnectFromPeer", remotePlayerId);
    }

    private void createGameSession() {
        LockUtil.executeWithLock(lockGameSession, () -> {
            if (GAME_SESSION != null) {
                GAME_SESSION.close();
                GAME_SESSION = null;
            }

            GAME_SESSION = new GameSession(config);
        });
    }

    /**
     * Triggered by losing gpgnet connection to FA.
     * Closes the active Game/ICE session
     */
    public static void onFAShutdown() {
        LockUtil.executeWithLock(lockGameSession, () -> {
            if (GAME_SESSION != null) {
                log.info("FA SHUTDOWN, closing everything");
                GAME_SESSION.close();
                GAME_SESSION = null;
                // Do not put code outside of this if clause, else it will be executed multiple times
            }
        });
    }

    @Override
    public void close() {
        this.close(0);
    }

    /**
     * Stop the ICE adapter
     */
    public static void close(int status) {
        log.info("close() - stopping the adapter. Status: {}", status);

        onFAShutdown(); // will close gameSession aswell
        // Not there yet when finding a free port fails while the configuration is read
        if (INSTANCE.gpgNetServer != null) {
            INSTANCE.gpgNetServer.close();
        }
        if (INSTANCE.rpcService != null) {
            INSTANCE.rpcService.close();
        }
        Debug.close();
        TrayIcon.close();

        INSTANCE.executor.shutdown();
        CompletableFuture.runAsync(
                        INSTANCE.executor::shutdownNow, CompletableFuture.delayedExecutor(250, TimeUnit.MILLISECONDS))
                .thenRunAsync(() -> System.exit(status), CompletableFuture.delayedExecutor(250, TimeUnit.MILLISECONDS));
    }

    @Override
    public void sendToGpgNet(String header, Object... args) {
        gpgNetServer.sendToGpgNet(header, args);
    }

    public static String getVersion() {
        return VERSION;
    }

    public static Executor getExecutor() {
        return INSTANCE.executor;
    }

    public static GameSession getGameSession() {
        return GAME_SESSION;
    }

    private void determineVersion() {
        String versionFromGradle = getClass().getPackage().getImplementationVersion();
        if (versionFromGradle != null) {
            VERSION = versionFromGradle;
        }
    }
}

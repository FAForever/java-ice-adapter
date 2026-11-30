package com.faforever.iceadapter.it;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The adapter jar under test, started the way the FAF client starts it, with an RPC client attached. */
final class IceAdapterProcess implements AutoCloseable {

    final int playerId;
    final String login;
    final int rpcPort;
    final int gpgNetPort;
    final int lobbyPort;
    final ManagedProcess process;
    final RpcClient rpc;

    /**
     * Forwards this adapter's ICE messages one at a time, in the order it sent them, as the lobby server's
     * single connection does. A reconnect sends a new candidates message, and an older one overtaking it
     * would hand the remote ICE agent stale candidates.
     */
    private final ExecutorService iceRelay;

    private final List<Exception> relayFailures = new CopyOnWriteArrayList<>();

    private IceAdapterProcess(
            int playerId,
            String login,
            int rpcPort,
            int gpgNetPort,
            int lobbyPort,
            ManagedProcess process,
            RpcClient rpc) {
        this.playerId = playerId;
        this.login = login;
        this.rpcPort = rpcPort;
        this.gpgNetPort = gpgNetPort;
        this.lobbyPort = lobbyPort;
        this.process = process;
        this.rpc = rpc;
        this.iceRelay = Executors.newSingleThreadExecutor(
                Thread.ofVirtual().name("ice-relay-" + login).factory());
    }

    static IceAdapterProcess start(int playerId, String login, int gameId, Path logDir) throws Exception {
        return start(playerId, login, gameId, logDir, List.of());
    }

    /** Like {@link #start(int, String, int, Path)}, with extra command line options such as {@code --force-turn-relay}. */
    static IceAdapterProcess start(int playerId, String login, int gameId, Path logDir, List<String> extraOptions)
            throws Exception {
        Files.createDirectories(logDir);
        Path logbackConfig = logDir.resolve("logback-headless.xml");
        try (InputStream config = IceAdapterProcess.class.getResourceAsStream("/logback-headless.xml")) {
            Files.copy(config, logbackConfig, StandardCopyOption.REPLACE_EXISTING);
        }

        int rpcPort = ManagedProcess.freeTcpPort();
        int gpgNetPort = ManagedProcess.freeTcpPort();
        int lobbyPort = ManagedProcess.freeUdpPort();
        // Nothing listens here, so telemetry fails fast and the run stays off the network.
        int telemetryPort = ManagedProcess.freeTcpPort();

        List<String> command = new ArrayList<>(List.of(
                "-Djava.awt.headless=true",
                "-Dlogback.configurationFile=" + logbackConfig.toUri(),
                "-jar",
                IntegrationTestSupport.iceAdapterJar().toString(),
                "--id=" + playerId,
                "--login=" + login,
                "--game-id=" + gameId,
                "--rpc-port=" + rpcPort,
                "--gpgnet-port=" + gpgNetPort,
                "--lobby-port=" + lobbyPort,
                "--telemetry-server=ws://127.0.0.1:" + telemetryPort));
        command.addAll(extraOptions);

        ManagedProcess process = new ManagedProcess(
                "ice-adapter-" + login,
                command,
                // One directory per adapter: two adapters of a session would otherwise share ice-adapter.log.
                Map.of("LOG_DIR", logDir.resolve("ice-adapter-" + login).toString()),
                logDir);
        try {
            RpcClient rpc = RpcClient.connect(rpcPort, Duration.ofSeconds(30));
            // An adapter that cannot bind its RPC port logs the error and runs on, so make sure the port
            // answers as this adapter rather than as something else that holds it.
            int answeringId = rpc.status().path("options").path("player_id").asInt();
            if (answeringId != playerId) {
                rpc.close();
                throw new IllegalStateException("RPC port " + rpcPort + " answered as player " + answeringId + ", not "
                        + playerId + "; see " + process.logFile());
            }
            return new IceAdapterProcess(playerId, login, rpcPort, gpgNetPort, lobbyPort, process, rpc);
        } catch (Exception e) {
            // Includes the interrupt of a JUnit timeout: start() never returned, so no caller can close it.
            process.close();
            throw e;
        }
    }

    /** Runs {@code task} after every relay submitted before it; a failure is kept for {@link #relayFailures()}. */
    void relay(String description, Callable<?> task) {
        iceRelay.execute(() -> {
            try {
                task.call();
            } catch (Exception e) {
                relayFailures.add(new IllegalStateException(description, e));
            }
        });
    }

    /** Relays from this adapter that failed, so a test that then times out can say why. */
    List<Exception> relayFailures() {
        return List.copyOf(relayFailures);
    }

    /** Starts a mock game connected to this adapter's GPGNet port. */
    MockGameProcess startGame(Path logDir) throws IOException {
        return MockGameProcess.start(this, logDir);
    }

    @Override
    public void close() throws Exception {
        iceRelay.shutdownNow();
        try {
            rpc.close();
        } finally {
            process.close();
        }
    }
}

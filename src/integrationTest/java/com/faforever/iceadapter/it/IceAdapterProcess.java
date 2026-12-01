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

/**
 * The adapter jar under test, started the way the FAF client starts it, with the client's connection attached:
 * {@link #control} to tell it what to do, {@link #events} for what it reported.
 */
final class IceAdapterProcess implements AutoCloseable {

    final int playerId;
    final String login;
    final int rpcPort;
    final int gpgNetPort;
    final int lobbyPort;
    final ManagedProcess process;
    final AdapterControl control;
    final AdapterEvents events;

    /** The raw JSON-RPC connection, for tests of the protocol itself and for RPC-based signalling. */
    final RpcClient rpc;

    private IceAdapterProcess(
            int playerId,
            String login,
            int rpcPort,
            int gpgNetPort,
            int lobbyPort,
            ManagedProcess process,
            AdapterEvents events,
            RpcClient rpc) {
        this.playerId = playerId;
        this.login = login;
        this.rpcPort = rpcPort;
        this.gpgNetPort = gpgNetPort;
        this.lobbyPort = lobbyPort;
        this.process = process;
        this.events = events;
        this.rpc = rpc;
        this.control = new RpcAdapterControl(rpc);
    }

    static IceAdapterProcess start(int playerId, String login, int gameId, Path logDir) throws Exception {
        return start(playerId, login, gameId, logDir, List.of());
    }

    /** Like {@link #start(int, String, int, Path)}, with extra command line options such as {@code --force-turn-relay}. */
    static IceAdapterProcess start(int playerId, String login, int gameId, Path logDir, List<String> extraOptions)
            throws Exception {
        int rpcPort = ManagedProcess.freeTcpPort();
        int gpgNetPort = ManagedProcess.freeTcpPort();
        int lobbyPort = ManagedProcess.freeUdpPort();
        ManagedProcess process = launch(playerId, login, gameId, logDir, rpcPort, gpgNetPort, lobbyPort, extraOptions);
        try {
            AdapterEvents events = new AdapterEvents();
            RpcClient rpc =
                    RpcClient.connect(rpcPort, Duration.ofSeconds(30), n -> events.record(RpcAdapterControl.decode(n)));
            rpc.onUnanswered(process::dumpThreads);
            // An adapter that cannot bind its RPC port logs the error and runs on, so make sure the port
            // answers as this adapter rather than as something else that holds it.
            int answeringId = rpc.status().path("options").path("player_id").asInt();
            if (answeringId != playerId) {
                rpc.close();
                throw new IllegalStateException("RPC port " + rpcPort + " answered as player " + answeringId + ", not "
                        + playerId + "; see " + process.logFile());
            }
            return new IceAdapterProcess(playerId, login, rpcPort, gpgNetPort, lobbyPort, process, events, rpc);
        } catch (Exception e) {
            // Includes the interrupt of a JUnit timeout: start() never returned, so no caller can close it.
            process.close();
            throw e;
        }
    }

    /**
     * Only starts the adapter process on the given ports, without connecting to it as its client, e.g. to see how
     * it handles a port it cannot have.
     */
    static ManagedProcess launch(
            int playerId,
            String login,
            int gameId,
            Path logDir,
            int rpcPort,
            int gpgNetPort,
            int lobbyPort,
            List<String> extraOptions)
            throws IOException {
        // The adapter runs in logDir, so a relative path in its arguments would resolve against logDir again.
        logDir = logDir.toAbsolutePath();
        Files.createDirectories(logDir);
        Path logbackConfig = logDir.resolve("logback-headless.xml");
        try (InputStream config = IceAdapterProcess.class.getResourceAsStream("/logback-headless.xml")) {
            Files.copy(config, logbackConfig, StandardCopyOption.REPLACE_EXISTING);
        }
        // Nothing listens here, so telemetry fails fast and the run stays off the network.
        int telemetryPort = ManagedProcess.freeTcpPort();

        List<String> command = new ArrayList<>(List.of(
                // A flight recording of lock waits, parked threads and every exception thrown, caught or not. Its
                // repository is next to the log, so even an adapter killed with SIGKILL leaves the recording up to
                // its last second; a clean exit writes it out whole. Passed runs delete it (see
                // IntegrationTestSupport).
                "-XX:StartFlightRecording:name=" + ManagedProcess.FLIGHT_RECORDING
                        + ",settings=profile,exceptions=all,dumponexit=true,filename="
                        + logDir.resolve("ice-adapter-" + login + ".jfr"),
                "-XX:FlightRecorderOptions:repository=" + logDir.resolve("jfr-" + login),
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

        return new ManagedProcess(
                "ice-adapter-" + login,
                command,
                // One directory per adapter: two adapters of a session would otherwise share ice-adapter.log.
                Map.of("LOG_DIR", logDir.resolve("ice-adapter-" + login).toString()),
                logDir);
    }

    /** Starts a mock game connected to this adapter's GPGNet port. */
    MockGameProcess startGame(Path logDir) throws IOException {
        return MockGameProcess.start(this, logDir);
    }

    @Override
    public void close() throws Exception {
        try {
            rpc.close();
        } finally {
            process.close();
        }
    }
}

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

    /** Where the adapter runs: {@code null} on this machine, otherwise a site of the {@link NetworkLab}. */
    final NetworkLab.Site site;

    /** The RPC bridge into the site's namespace, if any, closed with the adapter. */
    private final List<AutoCloseable> helpers;

    private IceAdapterProcess(
            int playerId,
            String login,
            int rpcPort,
            int gpgNetPort,
            int lobbyPort,
            ManagedProcess process,
            AdapterEvents events,
            RpcClient rpc,
            NetworkLab.Site site,
            List<AutoCloseable> helpers) {
        this.playerId = playerId;
        this.login = login;
        this.rpcPort = rpcPort;
        this.gpgNetPort = gpgNetPort;
        this.lobbyPort = lobbyPort;
        this.process = process;
        this.events = events;
        this.rpc = rpc;
        this.control = new RpcAdapterControl(rpc);
        this.site = site;
        this.helpers = helpers;
    }

    static IceAdapterProcess start(int playerId, String login, int gameId, Path logDir) throws Exception {
        return start(playerId, login, gameId, logDir, List.of());
    }

    /** Like {@link #start(int, String, int, Path)}, with extra command line options such as {@code --force-turn-relay}. */
    static IceAdapterProcess start(int playerId, String login, int gameId, Path logDir, List<String> extraOptions)
            throws Exception {
        return start(playerId, login, gameId, logDir, extraOptions, null);
    }

    /** Like {@link #start(int, String, int, Path, List)}, in {@code site}'s namespace unless it is {@code null}. */
    static IceAdapterProcess start(
            int playerId, String login, int gameId, Path logDir, List<String> extraOptions, NetworkLab.Site site)
            throws Exception {
        int rpcPort = ManagedProcess.freeTcpPort();
        int gpgNetPort = ManagedProcess.freeTcpPort();
        int lobbyPort = ManagedProcess.freeUdpPort();
        ManagedProcess process = launch(
                playerId,
                login,
                gameId,
                logDir,
                rpcPort,
                gpgNetPort,
                lobbyPort,
                extraOptions,
                launcher(site),
                site == null ? Map.of() : site.environment());
        List<AutoCloseable> helpers = new ArrayList<>();
        try {
            int clientPort = site == null ? rpcPort : site.forwardLoopbackPort(rpcPort, logDir, helpers);
            AdapterEvents events = new AdapterEvents();
            RpcClient rpc = RpcClient.connect(
                    clientPort, Duration.ofSeconds(30), n -> events.record(RpcAdapterControl.decode(n)));
            rpc.onUnanswered(process::dumpThreads);
            // An adapter that cannot bind its RPC port logs the error and runs on, so make sure the port
            // answers as this adapter rather than as something else that holds it.
            int answeringId = rpc.status().path("options").path("player_id").asInt();
            if (answeringId != playerId) {
                rpc.close();
                throw new IllegalStateException("RPC port " + rpcPort + " answered as player " + answeringId + ", not "
                        + playerId + "; see " + process.logFile());
            }
            return new IceAdapterProcess(
                    playerId, login, rpcPort, gpgNetPort, lobbyPort, process, events, rpc, site, helpers);
        } catch (Exception e) {
            // Includes the interrupt of a JUnit timeout: start() never returned, so no caller can close it.
            process.close();
            closeAll(helpers);
            throw e;
        }
    }

    /**
     * Pins adapters and games to these CPUs ({@code taskset -c}), e.g. {@code 0}, to make them share a core with
     * whatever else is pinned there, as an adapter shares the CPU with Forged Alliance. Linux only; unset runs them
     * unpinned. See {@code NETLAB_CPU_HOGS} in the network lab's entrypoint.
     */
    private static final String CPUS_ENV = "ICE_IT_ADAPTER_CPUS";

    /** The command prefix that runs a process where {@code site} is: nothing for this machine. */
    static List<String> launcher(NetworkLab.Site site) {
        List<String> launcher = new ArrayList<>(site == null ? List.of() : site.exec());
        String cpus = System.getenv(CPUS_ENV);
        if (cpus != null && !cpus.isBlank()) {
            launcher.addAll(List.of("taskset", "-c", cpus));
        }
        return launcher;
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
        return launch(
                playerId, login, gameId, logDir, rpcPort, gpgNetPort, lobbyPort, extraOptions, List.of(), Map.of());
    }

    private static ManagedProcess launch(
            int playerId,
            String login,
            int gameId,
            Path logDir,
            int rpcPort,
            int gpgNetPort,
            int lobbyPort,
            List<String> extraOptions,
            List<String> launcher,
            Map<String, String> extraEnvironment)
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

        // An adapter asked for its windows gets the display.
        boolean onScreen = extraOptions.contains("--debug-window") || extraOptions.contains("--info-window");

        List<String> command = new ArrayList<>(List.of(
                // A flight recording of lock waits, parked threads and every exception thrown, caught or not. Its
                // repository is next to the log, so even an adapter killed with SIGKILL leaves the recording up to
                // its last second; a clean exit writes it out whole. Passed runs delete it (see
                // IntegrationTestSupport).
                "-XX:StartFlightRecording:name=" + ManagedProcess.FLIGHT_RECORDING
                        + ",settings=profile,exceptions=all,dumponexit=true,filename="
                        + logDir.resolve("ice-adapter-" + login + ".jfr"),
                "-XX:FlightRecorderOptions:repository=" + logDir.resolve("jfr-" + login),
                // The JVM options the FAF client starts the adapter with (IceAdapterImpl.buildCommand).
                "-XX:+UseZGC",
                "-Xms128m",
                "-Xmx512m",
                "-Djava.awt.headless=" + !onScreen,
                "-Dlogback.configurationFile=" + logbackConfig.toUri(),
                // As the FAF client starts it, not with -jar: the client names com.faforever.iceadapter.IceAdapter
                "-cp",
                IntegrationTestSupport.iceAdapterJar().toString(),
                "com.faforever.iceadapter.IceAdapter",
                "--id=" + playerId,
                "--login=" + login,
                "--game-id=" + gameId,
                "--rpc-port=" + rpcPort,
                "--gpgnet-port=" + gpgNetPort,
                "--lobby-port=" + lobbyPort,
                "--telemetry-server=ws://127.0.0.1:" + telemetryPort));
        command.addAll(extraOptions);

        String binary = System.getenv("ICE_IT_ADAPTER_BINARY");
        if (binary != null && !binary.isBlank()) {
            // A native adapter (e.g. juice-ice-adapter) in place of the jar: no JVM options, and "--key value"
            // instead of "--key=value".
            List<String> nativeCommand = new ArrayList<>(launcher);
            nativeCommand.add(binary);
            boolean adapterArgs = false;
            for (String arg : command) {
                if (arg.equals("com.faforever.iceadapter.IceAdapter")) {
                    adapterArgs = true;
                } else if (adapterArgs) {
                    String translated = arg.equals("--force-turn-relay") ? "--force-relay" : arg;
                    int eq = translated.indexOf('=');
                    if (translated.startsWith("--") && eq > 0) {
                        nativeCommand.add(translated.substring(0, eq));
                        nativeCommand.add(translated.substring(eq + 1));
                    } else {
                        nativeCommand.add(translated);
                    }
                }
            }
            return ManagedProcess.command(
                    "ice-adapter-" + login,
                    nativeCommand,
                    environment(logDir.resolve("ice-adapter-" + login), extraEnvironment),
                    logDir);
        }

        return new ManagedProcess(
                "ice-adapter-" + login,
                launcher,
                command,
                environment(logDir.resolve("ice-adapter-" + login), extraEnvironment),
                logDir);
    }

    /** One log directory per adapter (two adapters would otherwise share ice-adapter.log), plus {@code extra}. */
    private static Map<String, String> environment(Path adapterLogDir, Map<String, String> extra) {
        Map<String, String> environment = new java.util.HashMap<>(extra);
        environment.put("LOG_DIR", adapterLogDir.toString());
        return environment;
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
            try {
                process.close();
            } finally {
                closeAll(helpers);
            }
        }
    }

    private static void closeAll(List<AutoCloseable> closeables) {
        for (AutoCloseable closeable : closeables) {
            try {
                closeable.close();
            } catch (Exception ignored) {
                // A helper that will not close is killed with its namespace.
            }
        }
    }
}

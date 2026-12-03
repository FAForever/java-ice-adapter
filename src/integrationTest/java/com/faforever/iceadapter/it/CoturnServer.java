package com.faforever.iceadapter.it;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.InputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * A coturn TURN server started with {@code docker compose} (see {@code resources/coturn/compose.yml}), with
 * time-limited credentials like the ones FAF's ICE servers hand out (coturn's {@code use-auth-secret} REST scheme).
 * The adapters reach it through a published loopback UDP port.
 */
final class CoturnServer implements AutoCloseable {

    static final String SECRET = "integration-test-secret";

    /**
     * {@code host:port} of an already running coturn using {@link #SECRET}. Lets the whole test run inside a
     * container on the same Docker network, for Docker runtimes that cannot forward UDP from the host (Rancher
     * Desktop, Lima).
     */
    private static final String EXTERNAL_SERVER_ENV = "ICE_IT_TURN_SERVER";

    /**
     * A file coturn's log is streamed into, for runs against an external coturn, where the test cannot ask Docker for
     * the logs itself.
     */
    private static final String EXTERNAL_LOG_FILE_ENV = "ICE_IT_TURN_LOG_FILE";

    /** Set in CI, where a missing Docker or an unreachable coturn must fail the build instead of skipping the test. */
    private static final String REQUIRE_ENV = "ICE_IT_REQUIRE_TURN";

    /**
     * The container CLI whose {@code compose} subcommand runs coturn: {@code docker} unless {@code ICE_IT_CONTAINER_CLI}
     * names another, such as {@code podman} (which needs a compose provider like {@code docker-compose} installed).
     */
    private static final String CONTAINER_CLI = System.getenv().getOrDefault("ICE_IT_CONTAINER_CLI", "docker");

    /**
     * How coturn is set up: the network it runs in, whose address it hands out as the relayed candidate, and how
     * long allocations, permissions and channel bindings last before the client has to refresh them.
     */
    record Config(
            String subnet,
            String ip,
            Duration maxAllocateLifetime,
            Duration permissionLifetime,
            Duration channelLifetime) {

        /** A public documentation range, and coturn's own lifetimes. */
        static final Config DEFAULT = new Config(
                "203.0.113.0/24", "203.0.113.2", Duration.ofHours(1), Duration.ofMinutes(5), Duration.ofMinutes(10));

        /** Relayed candidates in a private range, which TURN servers on the internet refuse to relay to. */
        Config inPrivateNetwork() {
            return new Config(
                    "10.250.113.0/24", "10.250.113.2", maxAllocateLifetime, permissionLifetime, channelLifetime);
        }

        Config withLifetimes(Duration allocation, Duration permission, Duration channel) {
            return new Config(subnet, ip, allocation, permission, channel);
        }

        Map<String, String> environment() {
            return Map.of(
                    "COTURN_SUBNET", subnet,
                    "COTURN_IP", ip,
                    "COTURN_MAX_ALLOCATE_LIFETIME", Long.toString(maxAllocateLifetime.toSeconds()),
                    "COTURN_PERMISSION_LIFETIME", Long.toString(permissionLifetime.toSeconds()),
                    "COTURN_CHANNEL_LIFETIME", Long.toString(channelLifetime.toSeconds()));
        }
    }

    private final String project =
            "ice-adapter-it-" + UUID.randomUUID().toString().substring(0, 8);
    private final String host;
    private final int port;
    private final Path composeFile;
    private final Path logFile;
    private final boolean external;
    private final Config config;
    private volatile boolean paused;

    private CoturnServer(String host, int port, Path composeFile, Path logFile, boolean external, Config config) {
        this.host = host;
        this.port = port;
        this.composeFile = composeFile;
        this.logFile = logFile;
        this.external = external;
        this.config = config;
    }

    /** Skips the calling test, or fails it when {@code ICE_IT_REQUIRE_TURN} is set, if no TURN server can be had. */
    static void requireAvailable() {
        require(System.getenv(EXTERNAL_SERVER_ENV) != null || composeAvailable(), "docker compose is not available");
    }

    private static boolean composeAvailable() {
        try {
            return run(null, Duration.ofSeconds(30), CONTAINER_CLI, "compose", "version")
                    .succeeded();
        } catch (Exception e) {
            return false;
        }
    }

    private static void require(boolean condition, String message) {
        if (System.getenv(REQUIRE_ENV) != null) {
            if (!condition) {
                throw new AssertionError(message + " (" + REQUIRE_ENV + " is set)");
            }
        } else {
            assumeTrue(condition, message);
        }
    }

    /**
     * Starts coturn, or uses the one named by {@code ICE_IT_TURN_SERVER}. Skips the calling test if the server
     * cannot be reached over UDP from here.
     */
    static CoturnServer start(Path logDir) throws Exception {
        return start(logDir, Config.DEFAULT);
    }

    /**
     * Like {@link #start(Path)}, set up as {@code config} says. Skips the calling test against an external server
     * for any but the default setup, which only the test's own container can have.
     */
    static CoturnServer start(Path logDir, Config config) throws Exception {
        Files.createDirectories(logDir);
        Path logFile = logDir.resolve("coturn.log");

        String externalServer = System.getenv(EXTERNAL_SERVER_ENV);
        if (externalServer != null) {
            assumeTrue(config.equals(Config.DEFAULT), "cannot set up an external coturn (" + EXTERNAL_SERVER_ENV + ")");
            String[] hostAndPort = externalServer.split(":");
            return new CoturnServer(hostAndPort[0], Integer.parseInt(hostAndPort[1]), null, logFile, true, config);
        }

        Path composeFile = logDir.resolve("coturn-compose.yml");
        try (InputStream compose = CoturnServer.class.getResourceAsStream("/coturn/compose.yml")) {
            Files.copy(compose, composeFile, StandardCopyOption.REPLACE_EXISTING);
        }
        CoturnServer coturn =
                new CoturnServer("127.0.0.1", ManagedProcess.freeUdpPort(), composeFile, logFile, false, config);
        try {
            // Waits for the healthcheck. The first run may have to pull the image.
            Result up = coturn.compose(Duration.ofMinutes(4), "up", "--detach", "--wait", "--wait-timeout", "60");
            if (!up.succeeded()) {
                throw new IllegalStateException("docker compose up failed:\n" + up.output());
            }
            require(
                    coturn.answersStun(),
                    "coturn is not reachable over UDP through the published port; this Docker runtime cannot forward"
                            + " UDP from the host. Set " + EXTERNAL_SERVER_ENV + " and run inside the Docker network.");
            return coturn;
        } catch (Throwable e) {
            // The startup failure is the one to report; a failed cleanup only adds to it.
            try {
                coturn.close();
            } catch (Exception cleanupFailure) {
                e.addSuppressed(cleanupFailure);
            }
            throw e;
        }
    }

    /** The ICE server entry as the client passes it to {@code setIceServers}. */
    Map<String, Object> iceServer() throws Exception {
        return iceServer(host, port);
    }

    /** The ICE server entry for a coturn at {@code host:port} that uses {@link #SECRET}. */
    static Map<String, Object> iceServer(String host, int port) throws Exception {
        String username = (System.currentTimeMillis() / 1000 + 3600) + ":integration-test";
        Mac mac = Mac.getInstance("HmacSHA1");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
        String credential = Base64.getEncoder().encodeToString(mac.doFinal(username.getBytes(StandardCharsets.UTF_8)));
        return Map.of(
                "urls", List.of("turn://" + host + ":" + port + "?transport=udp"),
                "username", username,
                "credential", credential);
    }

    /** Everything coturn has logged so far; also written to the test's log directory on {@link #close()}. */
    String logs() throws IOException, InterruptedException {
        if (external) {
            String logFile = System.getenv(EXTERNAL_LOG_FILE_ENV);
            return logFile == null ? "" : Files.readString(Path.of(logFile));
        }
        return compose(Duration.ofSeconds(30), "logs", "--no-color", "coturn").output();
    }

    /**
     * Waits until every TURN allocation this server has granted has been deleted again by a zero-lifetime refresh,
     * which is what closing a relayed candidate cleanly does, and returns the final counts. An allocation that is not
     * deleted stays on the server until it expires, ten minutes by default.
     */
    AllocationCounts awaitAllocationsDeleted(Duration timeout) throws IOException, InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (true) {
            AllocationCounts counts = AllocationCounts.of(logs());
            if (counts.allocated() > 0 && counts.deleted() >= counts.allocated() || System.nanoTime() > deadline) {
                return counts;
            }
            Thread.sleep(500);
        }
    }

    record AllocationCounts(long allocated, long deleted) {
        static AllocationCounts of(String coturnLog) {
            return new AllocationCounts(
                    coturnLog
                            .lines()
                            .filter(line -> line.contains("incoming packet ALLOCATE processed, success"))
                            .count(),
                    coturnLog
                            .lines()
                            .filter(line -> line.contains(": refreshed,") && line.endsWith("lifetime=0"))
                            .count());
        }
    }

    /**
     * Freezes the coturn container, so the server stops answering and relaying without losing any state: a TURN
     * outage the allocations survive. Skips the calling test against an external server, which it cannot pause.
     */
    void pause() throws Exception {
        assumeTrue(!external, "cannot pause an external coturn (" + EXTERNAL_SERVER_ENV + ")");
        containerCommand("pause");
        paused = true;
    }

    /** Lets a {@link #pause() paused} coturn run on. */
    void unpause() throws Exception {
        containerCommand("unpause");
        paused = false;
    }

    /**
     * Runs {@code <cli> <command> <coturn container>}. Not {@code compose pause/unpause}: docker-compose as podman's
     * compose provider pauses, but its unpause succeeds without unpausing.
     */
    private void containerCommand(String command) throws Exception {
        Result ps = compose(Duration.ofSeconds(30), "ps", "--all", "--quiet", "coturn");
        // Podman prints a banner about its compose provider first, ending in an ANSI reset on the id's line.
        java.util.regex.Matcher id = java.util.regex.Pattern.compile("(?<![0-9a-f])[0-9a-f]{64}(?![0-9a-f])")
                .matcher(ps.output());
        if (!ps.succeeded() || !id.find()) {
            throw new IllegalStateException("no coturn container id from compose ps:\n" + ps.output());
        }
        String container = id.group();
        Result result = run(null, Duration.ofSeconds(30), CONTAINER_CLI, command, container);
        if (!result.succeeded()) {
            throw new IllegalStateException(CONTAINER_CLI + " " + command + " failed:\n" + result.output());
        }
    }

    @Override
    public void close() throws Exception {
        if (external) {
            return;
        }
        Exception unpauseFailure = null;
        if (paused) {
            // compose down cannot remove a paused container, which would leave its network and subnet taken.
            try {
                containerCommand("unpause");
            } catch (Exception e) {
                // Try the down anyway, and report this if that fails too.
                unpauseFailure = e;
            }
        }
        try {
            Files.writeString(logFile, logs());
        } catch (Exception ignored) {
            // The stack may never have started.
        }
        // A container left behind keeps the fixed subnet, so the next TURN test could not start its own.
        Result down = compose(Duration.ofSeconds(60), "down", "--volumes", "--remove-orphans");
        if (!down.succeeded()) {
            IllegalStateException failure =
                    new IllegalStateException(CONTAINER_CLI + " compose down failed:\n" + down.output());
            if (unpauseFailure != null) {
                failure.addSuppressed(unpauseFailure);
            }
            throw failure;
        }
    }

    /** Sends a STUN binding request to the server and reports whether it is answered. */
    private boolean answersStun() throws IOException {
        byte[] request = new byte[20];
        request[1] = 0x01; // binding request, length 0
        request[4] = 0x21;
        request[5] = 0x12;
        request[6] = (byte) 0xA4;
        request[7] = 0x42; // magic cookie; the transaction id stays zero
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setSoTimeout(1000);
            for (int attempt = 0; attempt < 5; attempt++) {
                socket.send(new DatagramPacket(request, request.length, InetAddress.getByName(host), port));
                try {
                    socket.receive(new DatagramPacket(new byte[512], 512));
                    return true;
                } catch (SocketTimeoutException e) {
                    // try again
                }
            }
        }
        return false;
    }

    private Result compose(Duration timeout, String... arguments) throws IOException, InterruptedException {
        List<String> command = new java.util.ArrayList<>(
                List.of(CONTAINER_CLI, "compose", "--project-name", project, "--file", composeFile.toString()));
        command.addAll(List.of(arguments));
        Map<String, String> environment = new java.util.HashMap<>(config.environment());
        environment.put("COTURN_PORT", Integer.toString(port));
        environment.put("TURN_SECRET", SECRET);
        return run(environment, timeout, command);
    }

    private record Result(int exitCode, String output) {
        boolean succeeded() {
            return exitCode == 0;
        }
    }

    private static Result run(Map<String, String> environment, Duration timeout, String... command)
            throws IOException, InterruptedException {
        return run(environment, timeout, List.of(command));
    }

    private static Result run(Map<String, String> environment, Duration timeout, List<String> command)
            throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        if (environment != null) {
            builder.environment().putAll(environment);
        }
        Process process = builder.start();
        // Drain the output while waiting, so a chatty command cannot block on a full pipe.
        var output = new java.util.concurrent.CompletableFuture<String>();
        Thread.ofVirtual().start(() -> {
            try {
                output.complete(new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
            } catch (IOException e) {
                output.completeExceptionally(e);
            }
        });
        if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
            process.destroyForcibly();
            throw new IllegalStateException(String.join(" ", command) + " timed out after " + timeout);
        }
        return new Result(process.exitValue(), output.join());
    }
}

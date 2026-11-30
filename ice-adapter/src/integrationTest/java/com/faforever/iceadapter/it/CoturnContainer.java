package com.faforever.iceadapter.it;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * A coturn TURN server in a Docker container, with time-limited credentials like the ones FAF's ICE servers hand
 * out (coturn's {@code use-auth-secret} REST API scheme).
 *
 * <p>The container sits in its own Docker network with a subnet from a documentation range
 * ({@code 203.0.113.0/24}). Its relayed candidates therefore get an address the adapter's relay guard considers
 * routable, while the traffic between two relays never leaves the container. The adapters reach the server through
 * a published loopback port.
 */
final class CoturnContainer implements AutoCloseable {

    static final String IMAGE = "coturn/coturn:4.6.2";
    private static final String SUBNET = "203.0.113.0/24";
    private static final String CONTAINER_IP = "203.0.113.2";
    private static final String SECRET = "integration-test-secret";
    private static final String REALM = "faf.test";

    /**
     * {@code host:port} of an already running coturn started with {@link #SECRET} and {@link #REALM}. Lets the whole
     * test run inside a container on the same Docker network, for Docker runtimes that cannot forward UDP from the
     * host (Rancher Desktop, Lima).
     */
    private static final String EXTERNAL_SERVER_ENV = "ICE_IT_TURN_SERVER";

    private final String name =
            "ice-adapter-it-coturn-" + UUID.randomUUID().toString().substring(0, 8);
    private final String network = name + "-net";
    private final String host;
    private final int port;
    private final boolean external;
    private final Path logFile;

    private CoturnContainer(String host, int port, boolean external, Path logFile) {
        this.host = host;
        this.port = port;
        this.external = external;
        this.logFile = logFile;
    }

    /** Whether a usable Docker daemon is available; tests skip themselves if not. */
    static boolean dockerAvailable() {
        try {
            return run(Duration.ofSeconds(15), "docker", "info", "--format", "{{.ServerVersion}}") == 0;
        } catch (Exception e) {
            return false;
        }
    }

    /** Set in CI, where a missing Docker or an unreachable coturn must fail the build instead of skipping the test. */
    private static final String REQUIRE_ENV = "ICE_IT_REQUIRE_TURN";

    /** Skips the calling test, or fails it when {@code ICE_IT_REQUIRE_TURN} is set, if no TURN server can be had. */
    static void requireAvailable() {
        require(System.getenv(EXTERNAL_SERVER_ENV) != null || dockerAvailable(), "no Docker daemon available");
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
    static CoturnContainer start(Path logDir, String... extraTurnServerOptions) throws Exception {
        Files.createDirectories(logDir);
        String externalServer = System.getenv(EXTERNAL_SERVER_ENV);
        if (externalServer != null) {
            String[] hostAndPort = externalServer.split(":");
            return new CoturnContainer(
                    hostAndPort[0], Integer.parseInt(hostAndPort[1]), true, logDir.resolve("coturn.log"));
        }

        CoturnContainer coturn =
                new CoturnContainer("127.0.0.1", ManagedProcess.freeUdpPort(), false, logDir.resolve("coturn.log"));
        try {
            coturn.launch(extraTurnServerOptions);
            require(
                    coturn.answersStun(),
                    "coturn is not reachable over UDP through the published port; this Docker runtime cannot forward"
                            + " UDP from the host. Set " + EXTERNAL_SERVER_ENV + " and run inside the Docker network.");
            return coturn;
        } catch (Throwable e) {
            coturn.close();
            throw e;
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

    private void launch(String... extraTurnServerOptions) throws Exception {
        check(Duration.ofSeconds(30), "docker", "network", "create", "--subnet", SUBNET, network);

        List<String> command = new java.util.ArrayList<>(List.of(
                "docker",
                "run",
                "-d",
                "--name",
                name,
                "--network",
                network,
                "--ip",
                CONTAINER_IP,
                "-p",
                "127.0.0.1:" + port + ":3478/udp",
                IMAGE,
                "-n",
                "--listening-ip=" + CONTAINER_IP,
                "--relay-ip=" + CONTAINER_IP,
                "--log-file=stdout",
                "--verbose",
                "--no-cli",
                "--no-tls",
                "--no-dtls",
                "--fingerprint",
                "--use-auth-secret",
                "--static-auth-secret=" + SECRET,
                "--realm=" + REALM,
                "--min-port=49160",
                "--max-port=49200"));
        command.addAll(List.of(extraTurnServerOptions));
        // The first run may have to pull the image.
        check(Duration.ofMinutes(3), command.toArray(String[]::new));

        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (!logs().contains("UDP listener opened on")) {
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException("coturn did not start; see " + logFile + "\n" + logs());
            }
            Thread.sleep(200);
        }
    }

    /** The ICE server entry as the client passes it to {@code setIceServers}. */
    java.util.Map<String, Object> iceServer() throws Exception {
        String username = (System.currentTimeMillis() / 1000 + 3600) + ":integration-test";
        Mac mac = Mac.getInstance("HmacSHA1");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
        String credential = Base64.getEncoder().encodeToString(mac.doFinal(username.getBytes(StandardCharsets.UTF_8)));
        return java.util.Map.of(
                "urls", List.of("turn://" + host + ":" + port + "?transport=udp"),
                "username", username,
                "credential", credential);
    }

    /** Everything coturn has logged so far; also written to the test's log directory on {@link #close()}. */
    String logs() throws IOException, InterruptedException {
        if (external) {
            return "(external coturn, no logs)";
        }
        Process process = new ProcessBuilder("docker", "logs", name)
                .redirectErrorStream(true)
                .start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        process.waitFor(30, TimeUnit.SECONDS);
        return output;
    }

    @Override
    public void close() throws Exception {
        if (external) {
            return;
        }
        try {
            Files.writeString(logFile, logs());
        } catch (Exception ignored) {
            // The container may never have started.
        }
        run(Duration.ofSeconds(60), "docker", "rm", "-f", name);
        run(Duration.ofSeconds(30), "docker", "network", "rm", network);
    }

    private static void check(Duration timeout, String... command) throws Exception {
        int exit = run(timeout, command);
        if (exit != 0) {
            throw new IllegalStateException(String.join(" ", command) + " exited with " + exit);
        }
    }

    private static int run(Duration timeout, String... command) throws IOException, InterruptedException {
        Process process = new ProcessBuilder(command)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start();
        if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
            process.destroyForcibly();
            throw new IllegalStateException(String.join(" ", command) + " timed out after " + timeout);
        }
        return process.exitValue();
    }
}

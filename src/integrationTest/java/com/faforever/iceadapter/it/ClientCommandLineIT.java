package com.faforever.iceadapter.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.File;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * The adapter starts from the command line the FAF client builds, so a release does not break the client. The
 * command copies {@code IceAdapterImpl.buildCommand} of downlords-faf-client (develop): the main class by name on
 * the class path rather than {@code -jar}, every value as its own argument, and options the adapter does not know
 * ({@code --access-token}, {@code --icebreaker-base-url}) that it has to ignore. Change it here only together with
 * the client.
 *
 * <p>Like the client, it sets no logback configuration, so the adapter logs with its own, which includes the
 * debug window's appender and so loads JavaFX; and like the client, it puts JavaFX jars on the class path next to
 * the adapter jar. CI tests the {@code -nojfx} jar the client ships, which has none of its own.
 *
 * <p>The test adds only what keeps it off the network and off the screen: {@code --telemetry-server} on a local
 * port nobody listens on (the client leaves the default, FAF's telemetry server), and {@code java.awt.headless}.
 */
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class ClientCommandLineIT {

    private static final int PLAYER_ID = 4711;
    private static final String LOGIN = "client_cli";
    private static final int GAME_ID = 1234;

    @RegisterExtension
    final Lobby lobby = new Lobby(GAME_ID);

    @Test
    void adapterStartsFromTheClientsCommandLine() throws Exception {
        assertStartsAndServesRpc(List.of());
    }

    /** What the client adds when the player forces a relay or shows the debug windows. */
    @Test
    void adapterStartsWithTheClientsOptionalFlags() throws Exception {
        assertStartsAndServesRpc(List.of("--force-relay", "--debug-window", "--info-window"));
    }

    /** The JavaFX jars Gradle resolved for this platform (see {@code clientJavafx} in build.gradle). */
    private static String clientJavafxClasspath() {
        String classpath = System.getProperty("clientJavafx.classpath", "");
        if (classpath.isBlank()) {
            throw new IllegalStateException("clientJavafx.classpath is not set; run the tests through Gradle");
        }
        return classpath;
    }

    private void assertStartsAndServesRpc(List<String> optionalFlags) throws Exception {
        int rpcPort = ManagedProcess.freeTcpPort();
        int gpgNetPort = ManagedProcess.freeTcpPort();
        Path logDir = lobby.logDir().toAbsolutePath();

        List<String> command = new ArrayList<>(List.of(
                // The client's JVM options
                "-XX:+UseZGC",
                "-Xms128m",
                "-Xmx512m",
                // Unless the player allows IPv6 in the client's settings
                "-Dorg.ice4j.ipv6.DISABLED=true",
                // Added by the test, see the class comment
                "-Djava.awt.headless=true",
                // The adapter jar, then the client's own JavaFX jars: the -nojfx jar the client ships has none.
                "-cp",
                IntegrationTestSupport.iceAdapterJar() + File.pathSeparator + clientJavafxClasspath(),
                "com.faforever.iceadapter.IceAdapter",
                "--id",
                String.valueOf(PLAYER_ID),
                "--game-id",
                String.valueOf(GAME_ID),
                "--login",
                LOGIN,
                "--rpc-port",
                String.valueOf(rpcPort),
                "--gpgnet-port",
                String.valueOf(gpgNetPort),
                "--access-token",
                "eyJhbGciOiJSUzI1NiJ9.e30.c2lnbmF0dXJl",
                "--icebreaker-base-url",
                "https://api.example.invalid/ice"));
        command.addAll(optionalFlags);
        // Added by the test, see the class comment
        command.add("--telemetry-server=ws://127.0.0.1:" + ManagedProcess.freeTcpPort());

        // The client points LOG_DIR at its own log directory.
        try (ManagedProcess adapter = new ManagedProcess(
                        "ice-adapter-" + LOGIN,
                        command,
                        Map.of("LOG_DIR", logDir.resolve("ice-adapter-logs").toString()),
                        logDir);
                RpcClient rpc = RpcClient.connect(rpcPort, Duration.ofSeconds(30), notification -> {})) {
            JsonNode options = rpc.status().path("options");
            assertThat(options.path("player_id").asInt()).as("player id").isEqualTo(PLAYER_ID);
            assertThat(options.path("player_login").asText()).as("login").isEqualTo(LOGIN);
            assertThat(options.path("rpc_port").asInt()).as("RPC port").isEqualTo(rpcPort);
            assertThat(options.path("gpgnet_port").asInt()).as("GPGNet port").isEqualTo(gpgNetPort);
            assertThat(adapter.isAlive()).as("adapter still running").isTrue();
        }
    }
}

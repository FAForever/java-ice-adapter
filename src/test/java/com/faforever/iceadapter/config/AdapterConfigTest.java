package com.faforever.iceadapter.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

class AdapterConfigTest {

    private static IceOptions parse(String... args) {
        IceOptions options = new IceOptions();
        new CommandLine(options).parseArgs(args);
        return options;
    }

    private static IceOptions parseWithRequired(String... extra) {
        List<String> args = new ArrayList<>(List.of("--id", "4", "--game-id", "7", "--login", "Rhiza"));
        args.addAll(List.of(extra));
        return parse(args.toArray(String[]::new));
    }

    @Test
    void takesTheValuesFromTheCommandLine() {
        AdapterConfig config = AdapterConfig.from(
                parseWithRequired(
                        "--rpc-port",
                        "1234",
                        "--gpgnet-port",
                        "2345",
                        "--lobby-port",
                        "3456",
                        "--force-relay",
                        "--ping-count",
                        "3",
                        "--acceptable-latency",
                        "80.5",
                        "--echo-interval-ms",
                        "500",
                        "--echo-timeout-ms",
                        "4000",
                        "--telemetry-server",
                        "ws://telemetry"),
                () -> {
                    throw new AssertionError("no free TCP port needed");
                },
                () -> {
                    throw new AssertionError("no free UDP port needed");
                });

        assertEquals(4, config.id());
        assertEquals(7, config.gameId());
        assertEquals("Rhiza", config.login());
        assertEquals(1234, config.rpcPort());
        assertEquals(2345, config.gpgnetPort());
        assertEquals(3456, config.lobbyPort());
        assertTrue(config.forceRelay());
        assertEquals(3, config.pingCount());
        assertEquals(80.5, config.acceptableLatency());
        assertEquals(500, config.echoIntervalMs());
        assertEquals(4000, config.echoTimeoutMs());
        assertEquals("ws://telemetry", config.telemetryServer());
    }

    @Test
    void picksFreePortsForGpgnetAndLobbyWhenNoneIsGiven() {
        AdapterConfig config = AdapterConfig.from(parseWithRequired(), () -> 21000, () -> 22000);

        assertEquals(21000, config.gpgnetPort());
        assertEquals(22000, config.lobbyPort());
    }

    @Test
    void usesTheDefaultsOfTheCommandLine() {
        AdapterConfig config = AdapterConfig.from(parseWithRequired(), () -> 21000, () -> 22000);

        assertEquals(7236, config.rpcPort());
        assertFalse(config.forceRelay());
        assertEquals(1, config.pingCount());
        assertEquals(250.0, config.acceptableLatency());
        assertEquals(1000, config.echoIntervalMs());
        assertEquals(10000, config.echoTimeoutMs());
    }
}

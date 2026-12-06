package com.faforever.iceadapter.config;

import com.faforever.iceadapter.util.NetworkToolbox;
import java.util.function.IntSupplier;
import lombok.extern.slf4j.Slf4j;

/**
 * The adapter's settings, read once from the command line and handed to whatever needs them. A gpgnet or lobby port
 * of 0 on the command line is already replaced by a free port here.
 */
public record AdapterConfig(
        int id,
        int gameId,
        String login,
        int rpcPort,
        int gpgnetPort,
        int lobbyPort,
        boolean forceRelay,
        boolean allNetworkAdapters,
        boolean debugWindow,
        boolean infoWindow,
        int delayUiMs,
        int pingCount,
        double acceptableLatency,
        String telemetryServer,
        int echoIntervalMs,
        int echoTimeoutMs) {

    public static AdapterConfig from(IceOptions options) {
        return from(
                options,
                () -> NetworkToolbox.findFreeTCPPort(20000, 65536),
                () -> NetworkToolbox.findFreeUDPPort(20000, 65536));
    }

    static AdapterConfig from(IceOptions options, IntSupplier freeTcpPort, IntSupplier freeUdpPort) {
        return new AdapterConfig(
                options.getId(),
                options.getGameId(),
                options.getLogin(),
                options.getRpcPort(),
                Ports.resolve("GPGNET_PORT", options.getGpgnetPort(), freeTcpPort),
                Ports.resolve("LOBBY_PORT", options.getLobbyPort(), freeUdpPort),
                options.isForceRelay(),
                options.isAllNetworkAdapters(),
                options.isDebugWindow(),
                options.isInfoWindow(),
                options.getDelayUi(),
                options.getPingCount(),
                options.getAcceptableLatency(),
                options.getTelemetryServer(),
                options.getEchoIntervalMs(),
                options.getEchoTimeoutMs());
    }

    @Slf4j
    private static final class Ports {
        static int resolve(String name, int configured, IntSupplier freePort) {
            if (configured != 0) {
                log.info("Using {}: {}", name, configured);
                return configured;
            }
            int port = freePort.getAsInt();
            log.info("Generated {}: {}", name, port);
            return port;
        }
    }
}

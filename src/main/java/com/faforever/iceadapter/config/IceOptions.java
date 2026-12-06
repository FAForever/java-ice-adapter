package com.faforever.iceadapter.config;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import picocli.CommandLine.Option;

@Getter
@NoArgsConstructor
@AllArgsConstructor
public class IceOptions {
    @Option(
            names = {"--id", "--user-id"},
            required = true,
            description = "set the ID of the local player")
    private int id;

    @Option(names = "--game-id", required = true, description = "set the ID of the game")
    private int gameId;

    @Option(
            names = {"--login", "--user-name"},
            required = true,
            description = "set the login of the local player e.g. \"Rhiza\"")
    private String login;

    @Option(names = "--rpc-port", defaultValue = "7236", description = "set the port of internal JSON-RPC server")
    private int rpcPort;

    @Option(names = "--gpgnet-port", defaultValue = "0", description = "set the port of internal GPGNet server")
    private int gpgnetPort;

    @Option(
            names = "--lobby-port",
            defaultValue = "0",
            description = "set the port the game lobby should use for incoming UDP packets from the PeerRelay")
    private int lobbyPort;

    @Option(
            names = {"--force-relay", "--force-turn-relay"},
            description = "force the usage of relay candidates only")
    private boolean forceRelay;

    @Option(names = "--debug-window", description = "activate the debug window")
    private boolean debugWindow;

    @Option(names = "--info-window", description = "activate the info window")
    private boolean infoWindow;

    @Option(
            names = "--delay-ui",
            defaultValue = "0",
            description = "delays the launch of the info and debug window (in ms)")
    private int delayUi;

    @Option(
            names = "--ping-count",
            defaultValue = "1",
            description = "number of times to ping each turn server to determine latency")
    private int pingCount;

    @Option(
            names = "--acceptable-latency",
            defaultValue = "250.0",
            description = "number of times to ping each turn server to determine latency")
    private double acceptableLatency;

    @Option(
            names = "--telemetry-server",
            defaultValue = "wss://ice-telemetry.faforever.com",
            description = "Telemetry server to connect to")
    private String telemetryServer;

    @Option(
            names = "--echo-interval-ms",
            defaultValue = "1000",
            description = "interval (ms) at which connectivity-check echo packets are sent to peers")
    private int echoIntervalMs;

    @Option(
            names = "--echo-timeout-ms",
            defaultValue = "10000",
            description =
                    "silence threshold (ms) before a peer is declared disconnected; lower values speed up peer-loss detection")
    private int echoTimeoutMs;

    @Option(
            names = "--access-token",
            description = "optional FAF access token (JWT) used to authenticate against the ICE-Breaker API."
                    + " Treated as a secret: never logged")
    private String accessToken;

    @Option(
            names = "--api-root",
            defaultValue = "https://api.faforever.com/ice",
            description = "root URI of the ICE-Breaker API")
    private String apiRoot;

    @Option(
            names = "--all-network-adapters",
            description = "gather candidates on every network adapter, including those of virtual machines, containers"
                    + " and Bluetooth, which are skipped by default")
    private boolean allNetworkAdapters;

    @Option(
            names = "--consent-log-sharing",
            description = "consent to uploading adapter logs to the FAF servers (off by default)")
    private boolean consentLogSharing;

    /** Deliberately redacts {@link #accessToken} so options can be logged safely. */
    @Override
    public String toString() {
        return "IceOptions(id=" + id + ", gameId=" + gameId + ", login=" + login + ", rpcPort=" + rpcPort
                + ", gpgnetPort=" + gpgnetPort + ", lobbyPort=" + lobbyPort + ", forceRelay=" + forceRelay
                + ", debugWindow=" + debugWindow + ", infoWindow=" + infoWindow + ", delayUi=" + delayUi
                + ", pingCount=" + pingCount + ", acceptableLatency=" + acceptableLatency
                + ", telemetryServer=" + telemetryServer + ", echoIntervalMs=" + echoIntervalMs
                + ", echoTimeoutMs=" + echoTimeoutMs + ", apiRoot=" + apiRoot + ", allNetworkAdapters="
                + allNetworkAdapters + ", consentLogSharing=" + consentLogSharing + ", accessToken="
                + (accessToken == null ? "null" : "<redacted>") + ")";
    }
}

package com.faforever.iceadapter.client;

import com.faforever.iceadapter.config.AdapterConfig;
import com.faforever.iceadapter.ice4j.IceServerRegistry;
import com.faforever.iceadapter.model.CandidatesMessage;
import com.faforever.iceadapter.model.GpgnetMessage;
import com.faforever.iceadapter.model.LobbyInitMode;
import com.faforever.iceadapter.model.Version;
import com.faforever.iceadapter.port.FafRpcCallbacks;
import com.faforever.iceadapter.port.GameConnection;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import lombok.RequiredArgsConstructor;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;

/**
 * Handles calls from JsonRPC (the client)
 */
@Slf4j
@RequiredArgsConstructor
public class RPCHandler {

    private static final TypeReference<List<Object>> CHUNKS = new TypeReference<>() {};
    private static final TypeReference<List<Map<String, Object>>> ICE_SERVERS = new TypeReference<>() {};

    private final ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
    private final Lock lockStatus = new ReentrantLock();
    private final AdapterConfig config;
    private final FafRpcCallbacks callbacks;
    private final GameConnection gameConnection;
    private final IceServerRegistry iceServers;

    /**
     * Dispatches a call from the client by name, reading its positional parameters as the client's {@code
     * IceAdapterApi} sends them.
     */
    public JsonNode handle(String method, JsonNode params) {
        switch (method) {
            case "hostGame" -> hostGame(params.get(0).asText());
            case "joinGame" -> joinGame(params.get(0).asText(), params.get(1).asLong());
            case "connectToPeer" ->
                connectToPeer(
                        params.get(0).asText(),
                        params.get(1).asLong(),
                        params.get(2).asBoolean());
            case "disconnectFromPeer" -> disconnectFromPeer(params.get(0).asLong());
            case "setLobbyInitMode" -> setLobbyInitMode(params.get(0).asText());
            case "iceMsg" -> iceMsg(params.get(0).asLong(), textOrJson(params.get(1)));
            case "sendToGpgNet" ->
                sendToGpgNet(
                        params.get(0).asText(),
                        objectMapper.convertValue(params.get(1), CHUNKS).toArray());
            case "setIceServers" -> setIceServers(objectMapper.convertValue(params.get(0), ICE_SERVERS));
            case "status" -> {
                return TextNode.valueOf(status());
            }
            case "quit" -> quit();
            default -> throw new JsonRpcConnection.MethodNotFoundException(method);
        }
        return NullNode.instance;
    }

    /** The client relays the other adapter's ICE message as the JSON string it was sent as. */
    private static String textOrJson(JsonNode message) {
        return message.isTextual() ? message.asText() : message.toString();
    }

    public void hostGame(String mapName) {
        callbacks.onHostGame(mapName);
    }

    public void joinGame(String remotePlayerLogin, long remotePlayerId) {
        callbacks.onJoinGame(remotePlayerLogin, (int) remotePlayerId);
    }

    public void connectToPeer(String remotePlayerLogin, long remotePlayerId, boolean offer) {
        callbacks.onConnectToPeer(remotePlayerLogin, (int) remotePlayerId, offer);
    }

    public void disconnectFromPeer(long remotePlayerId) {
        callbacks.onDisconnectFromPeer((int) remotePlayerId);
    }

    public void setLobbyInitMode(String lobbyInitMode) {
        gameConnection.setLobbyInitMode(LobbyInitMode.getByName(lobbyInitMode));
        log.debug("LobbyInitMode set to {}", lobbyInitMode);
    }

    public void iceMsg(long remotePlayerId, String msg) {
        CandidatesMessage message;
        try {
            message = objectMapper.readValue(msg, CandidatesMessage.class);
        } catch (JsonProcessingException e) {
            // Neither the message nor the exception: both quote the ICE password and the remote player's addresses
            log.error(
                    "Failed to parse the ICE message from {} ({} characters): {}",
                    remotePlayerId,
                    msg.length(),
                    JsonErrors.describe(e));
            return;
        }
        // CandidatesMessage.toString leaves out the password and the addresses
        log.info("Received {}", message);

        if (!callbacks.onIceMsg((int) remotePlayerId, message)) {
            log.warn("Ignored the ICE message from {}: there is no connection to that player", remotePlayerId);
        }
    }

    public void sendToGpgNet(String header, Object... args) {
        gameConnection.send(new GpgnetMessage.FromClient(header, args));
    }

    public void setIceServers(List<Map<String, Object>> iceServersData) {
        iceServers.set(iceServersData);
    }

    @Deprecated(forRemoval = true)
    @SneakyThrows
    public String status() {
        IceStatus.IceGPGNetState gpgpnet = new IceStatus.IceGPGNetState(
                config.gpgnetPort(), gameConnection.isConnected(), gameConnection.getGameStateString(), "-");

        List<IceStatus.IceRelay> relays = new ArrayList<>();
        lockStatus.lock();
        try {
            callbacks.peerSnapshots().stream()
                    .map(peer -> new IceStatus.IceRelay(
                            peer.remoteId(),
                            peer.remoteLogin(),
                            peer.localPort(),
                            new IceStatus.IceRelay.IceRelayICEState(
                                    peer.localOffer(),
                                    peer.iceState().getMessage(),
                                    "",
                                    "",
                                    peer.connected(),
                                    Objects.toString(peer.localAddress(), ""),
                                    Objects.toString(peer.remoteAddress(), ""),
                                    Objects.toString(peer.localCandidateType(), ""),
                                    Objects.toString(peer.remoteCandidateType(), ""),
                                    -1.0)))
                    .forEach(relays::add);
        } finally {
            lockStatus.unlock();
        }

        IceStatus status = new IceStatus(
                Version.get(),
                iceServers.addressCount(),
                config.lobbyPort(),
                gameConnection.getLobbyInitMode().getName(),
                new IceStatus.IceOptions(config.id(), config.login(), config.rpcPort(), config.gpgnetPort()),
                gpgpnet,
                relays.toArray(new IceStatus.IceRelay[relays.size()]));

        return objectMapper.writeValueAsString(status);
    }

    public void quit() {
        log.info("The FAF client asked the adapter to quit");
        callbacks.close();
    }
}

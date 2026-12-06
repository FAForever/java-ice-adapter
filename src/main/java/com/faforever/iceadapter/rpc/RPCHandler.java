package com.faforever.iceadapter.rpc;

import com.faforever.iceadapter.AdapterConfig;
import com.faforever.iceadapter.FafRpcCallbacks;
import com.faforever.iceadapter.GameConnection;
import com.faforever.iceadapter.IceAdapter;
import com.faforever.iceadapter.IceStatus;
import com.faforever.iceadapter.gpgnet.GpgnetMessage;
import com.faforever.iceadapter.gpgnet.LobbyInitMode;
import com.faforever.iceadapter.ice.CandidatesMessage;
import com.faforever.iceadapter.ice.GameSession;
import com.faforever.iceadapter.ice.IceServerRegistry;
import com.faforever.iceadapter.ice.Peer;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import lombok.RequiredArgsConstructor;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.ice4j.TransportAddress;
import org.ice4j.ice.Candidate;
import org.ice4j.ice.CandidatePair;
import org.ice4j.ice.CandidateType;
import org.ice4j.ice.Component;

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
        boolean err = true;

        GameSession gameSession = IceAdapter.getGameSession();
        if (gameSession != null) { // This is highly unlikely, game session got created if JoinGame/HostGame came first
            Peer peer = gameSession.getPeers().get((int) remotePlayerId);
            if (peer != null) { // This is highly unlikely, peer is present if connectToPeer was called first
                try {
                    peer.getIce().onIceMessageReceived(objectMapper.readValue(msg, CandidatesMessage.class));
                    err = false;
                } catch (IOException e) {
                    log.error("Failed to parse iceMsg {}", msg, e);
                    return;
                }
            }
        }

        if (err) {
            log.error("ICE MESSAGE IGNORED for id: {}", remotePlayerId);
        }

        log.info("IceMsg received {}", msg);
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
        GameSession gameSession = IceAdapter.getGameSession();
        if (gameSession != null) {
            lockStatus.lock();
            try {
                gameSession.getPeers().values().stream()
                        .map(peer -> {
                            IceStatus.IceRelay.IceRelayICEState iceRelayICEState =
                                    new IceStatus.IceRelay.IceRelayICEState(
                                            peer.isLocalOffer(),
                                            peer.getIce().getIceState().getMessage(),
                                            "",
                                            "",
                                            peer.getIce().isConnected(),
                                            Optional.ofNullable(peer.getIce().getComponent())
                                                    .map(Component::getSelectedPair)
                                                    .map(CandidatePair::getLocalCandidate)
                                                    .map(Candidate::getHostAddress)
                                                    .map(TransportAddress::toString)
                                                    .orElse(""),
                                            Optional.ofNullable(peer.getIce().getComponent())
                                                    .map(Component::getSelectedPair)
                                                    .map(CandidatePair::getRemoteCandidate)
                                                    .map(Candidate::getHostAddress)
                                                    .map(TransportAddress::toString)
                                                    .orElse(""),
                                            Optional.ofNullable(peer.getIce().getComponent())
                                                    .map(Component::getSelectedPair)
                                                    .map(CandidatePair::getLocalCandidate)
                                                    .map(Candidate::getType)
                                                    .map(CandidateType::toString)
                                                    .orElse(""),
                                            Optional.ofNullable(peer.getIce().getComponent())
                                                    .map(Component::getSelectedPair)
                                                    .map(CandidatePair::getRemoteCandidate)
                                                    .map(Candidate::getType)
                                                    .map(CandidateType::toString)
                                                    .orElse(""),
                                            -1.0);

                            return new IceStatus.IceRelay(
                                    peer.getRemoteId(),
                                    peer.getRemoteLogin(),
                                    peer.getFaSocket().getLocalPort(),
                                    iceRelayICEState);
                        })
                        .forEach(relays::add);
            } finally {
                lockStatus.unlock();
            }
        }

        IceStatus status = new IceStatus(
                IceAdapter.getVersion(),
                iceServers.addressCount(),
                config.lobbyPort(),
                gameConnection.getLobbyInitMode().getName(),
                new IceStatus.IceOptions(config.id(), config.login(), config.rpcPort(), config.gpgnetPort()),
                gpgpnet,
                relays.toArray(new IceStatus.IceRelay[relays.size()]));

        return objectMapper.writeValueAsString(status);
    }

    public void quit() {
        log.warn("Close requested, stopping...");
        callbacks.close();
    }
}

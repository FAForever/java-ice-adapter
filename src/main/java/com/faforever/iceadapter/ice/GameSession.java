package com.faforever.iceadapter.ice;

import static com.faforever.iceadapter.debug.Debug.debug;

import com.faforever.iceadapter.AdapterConfig;
import com.faforever.iceadapter.rpc.RPCService;
import com.faforever.iceadapter.telemetry.CoturnServer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.ice4j.Transport;
import org.ice4j.TransportAddress;

/**
 * Represents a game session and the current ICE status/communication with all peers
 * Is created by a JoinGame or HostGame event (via RPC), is destroyed by a gpgnet connection breakdown
 */
@Slf4j
public class GameSession {

    private static final List<TransportAddress> PUBLIC_STUN_SERVERS = List.of(
            new TransportAddress("stun.cloudflare.com", 3478, Transport.UDP),
            new TransportAddress("stun.l.google.com", 19302, Transport.UDP),
            new TransportAddress("stun.sipgate.net", 3478, Transport.UDP));

    @Getter
    private final AdapterConfig config;

    @Getter
    private final RPCService rpcService;

    @Getter
    private final CandidatePolicy candidatePolicy;

    @Getter
    private final Map<Integer, Peer> peers = new ConcurrentHashMap<>();

    @Getter
    @Setter
    private volatile boolean gameEnded = false;

    public GameSession(AdapterConfig config, RPCService rpcService) {
        this.config = config;
        this.rpcService = rpcService;
        this.candidatePolicy = CandidatePolicy.forForceRelay(config.forceRelay());
    }

    /**
     * Initiates a connection to a peer (ICE)
     *
     * @return the port the ice adapter will be listening/sending for FA
     */
    public int connectToPeer(String remotePlayerLogin, int remotePlayerId, boolean offer, int preferredPort) {
        if (peers.containsKey(remotePlayerId)) {
            reconnectToPeer(remotePlayerId);
            return peers.get(remotePlayerId).getLocalPort();
        }
        Peer peer = new Peer(this, remotePlayerId, remotePlayerLogin, offer, preferredPort);
        peers.put(remotePlayerId, peer);
        debug().connectToPeer(remotePlayerId, remotePlayerLogin, offer);
        return peer.getLocalPort();
    }

    /**
     * Disconnects from a peer (ICE)
     */
    public void disconnectFromPeer(int remotePlayerId) {
        Peer removedPeer = peers.remove(remotePlayerId);
        if (removedPeer != null) {
            removedPeer.close();
            debug().disconnectFromPeer(remotePlayerId);
        }
        // TODO: still testing connectivity and reporting disconnect via rpc, why???
        // TODO: still attempting to ICE
    }

    /**
     * Does a manual {@link #disconnectFromPeer} and {@link #connectToPeer}.
     * Uses the same port that was on the previous connection.
     */
    public void reconnectToPeer(Integer remotePlayerId) {
        Peer reconnectPeer = peers.get(remotePlayerId);
        if (Objects.nonNull(reconnectPeer)) {
            String remotePlayerLogin = reconnectPeer.getRemoteLogin();
            boolean offer = reconnectPeer.isLocalOffer();
            int port = reconnectPeer.getLocalPort();

            disconnectFromPeer(remotePlayerId);
            connectToPeer(remotePlayerLogin, remotePlayerId, offer, port);
        }
    }

    /**
     * Stops the connection to all peers and all ice agents
     */
    public void close() {
        log.info("Closing gameSession");
        peers.values().forEach(Peer::close);
        peers.clear();
    }

    @Getter
    private static final List<IceServer> iceServers = new ArrayList<>();

    /**
     * Set ice servers (to be used for harvesting candidates)
     * Called by the client via jsonRPC
     */
    public static void setIceServers(List<Map<String, Object>> iceServersData, int pingCount) {
        // One probe per call, so each host is pinged once even if several servers name it.
        LatencyProbe latencyProbe = pingCount > 0 ? new PingLatencyProbe(pingCount) : LatencyProbe.NONE;
        List<IceServer> fromClient = iceServersData.stream()
                .map(data -> IceServer.fromClient(data, latencyProbe))
                .toList();

        // Parse first, then refill: gathering on other threads reads this list, which is not thread-safe, so keep the
        // time it is half filled short.
        iceServers.clear();
        PUBLIC_STUN_SERVERS.stream().map(IceServer::stunOnly).forEach(iceServers::add);
        iceServers.addAll(fromClient);

        debug().updateCoturnList(fromClient.stream()
                .flatMap(server -> Stream.concat(server.stunAddresses().stream(), server.turnAddresses().stream()))
                .map(address -> new CoturnServer("n/a", address.getHostString(), address.getPort(), null))
                .collect(Collectors.toSet()));

        log.info(
                "Ice Servers set, total addresses: {}",
                iceServers.stream()
                        .mapToInt(iceServer -> iceServer.stunAddresses().size()
                                + iceServer.turnAddresses().size())
                        .sum());
    }
}

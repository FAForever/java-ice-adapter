package com.faforever.iceadapter.peer;

import com.faforever.iceadapter.config.AdapterConfig;
import com.faforever.iceadapter.ice4j.CandidatePolicy;
import com.faforever.iceadapter.ice4j.IceServerRegistry;
import com.faforever.iceadapter.port.AdapterObservers;
import com.faforever.iceadapter.port.ClientEvents;
import com.faforever.iceadapter.util.AdapterExecutor;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;

/**
 * Represents a game session and the current ICE status/communication with all peers
 * Is created by a JoinGame or HostGame event (via RPC), is destroyed by a gpgnet connection breakdown
 */
@Slf4j
public class GameSession {

    @Getter
    private final AdapterConfig config;

    @Getter
    private final ClientEvents clientEvents;

    @Getter
    private final CandidatePolicy candidatePolicy;

    @Getter
    private final IceServerRegistry iceServers;

    @Getter
    private final AdapterExecutor executor;

    @Getter
    private final Map<Integer, Peer> peers = new ConcurrentHashMap<>();

    // Set when the session ends: the game disconnected or a new session replaced this one
    @Getter
    private volatile boolean closed = false;

    @Getter
    @Setter
    private volatile boolean gameEnded = false;

    public GameSession(
            AdapterConfig config, ClientEvents clientEvents, IceServerRegistry iceServers, AdapterExecutor executor) {
        this.config = config;
        this.clientEvents = clientEvents;
        this.iceServers = iceServers;
        this.executor = executor;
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
        AdapterObservers.all().connectToPeer(remotePlayerId, remotePlayerLogin, offer);
        return peer.getLocalPort();
    }

    /**
     * Disconnects from a peer (ICE)
     */
    public void disconnectFromPeer(int remotePlayerId) {
        Peer removedPeer = peers.remove(remotePlayerId);
        if (removedPeer != null) {
            removedPeer.close();
            AdapterObservers.all().disconnectFromPeer(remotePlayerId);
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
        closed = true;
        log.info("Closing gameSession");
        peers.values().forEach(Peer::close);
        peers.clear();
    }
}

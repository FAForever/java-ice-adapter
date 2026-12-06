package com.faforever.iceadapter.ice4j;

import com.faforever.iceadapter.model.CoturnServer;
import com.faforever.iceadapter.port.AdapterObservers;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.ice4j.Transport;
import org.ice4j.TransportAddress;

/**
 * The ICE servers to gather candidates from: some public STUN servers plus those the client sets. The list is replaced
 * as a whole, so gathering on other threads always sees a complete one.
 */
@Slf4j
public class IceServerRegistry {

    /** Resolved on first use, not when the adapter starts. */
    private static final class PublicStunServers {
        static final List<TransportAddress> ADDRESSES = List.of(
                new TransportAddress("stun.cloudflare.com", 3478, Transport.UDP),
                new TransportAddress("stun.l.google.com", 19302, Transport.UDP),
                new TransportAddress("stun.sipgate.net", 3478, Transport.UDP));
    }

    private final int pingCount;
    private final Executor executor;
    private final AtomicReference<List<IceServer>> servers = new AtomicReference<>(List.of());

    /** {@code executor} runs the pings. */
    public IceServerRegistry(int pingCount, Executor executor) {
        this.pingCount = pingCount;
        this.executor = executor;
    }

    /** The servers set last, empty until the client sets some. Never changes once returned. */
    public List<IceServer> get() {
        return servers.get();
    }

    /**
     * Set ice servers (to be used for harvesting candidates)
     * Called by the client via jsonRPC
     */
    public void set(List<Map<String, Object>> iceServersData) {
        // One probe per call, so each host is pinged once even if several servers name it.
        LatencyProbe latencyProbe = pingCount > 0 ? new PingLatencyProbe(pingCount, executor) : LatencyProbe.NONE;
        List<IceServer> fromClient = iceServersData.stream()
                .map(data -> IceServer.fromClient(data, latencyProbe))
                .toList();

        List<IceServer> all = new ArrayList<>();
        PublicStunServers.ADDRESSES.stream().map(IceServer::stunOnly).forEach(all::add);
        all.addAll(fromClient);
        servers.set(List.copyOf(all));

        AdapterObservers.all()
                .updateCoturnList(fromClient.stream()
                        .flatMap(server ->
                                Stream.concat(server.stunAddresses().stream(), server.turnAddresses().stream()))
                        .map(address -> new CoturnServer("n/a", address.getHostString(), address.getPort(), null))
                        .collect(Collectors.toSet()));

        log.info("Ice Servers set, total addresses: {}", addressCount());
    }

    /** How many STUN and TURN addresses the servers have in all. */
    public int addressCount() {
        return get().stream()
                .mapToInt(iceServer -> iceServer.stunAddresses().size()
                        + iceServer.turnAddresses().size())
                .sum();
    }
}

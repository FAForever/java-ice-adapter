package com.faforever.iceadapter.ice;

import static com.faforever.iceadapter.debug.Debug.debug;
import static com.faforever.iceadapter.ice.IceState.*;

import com.faforever.iceadapter.IceAdapter;
import com.faforever.iceadapter.rpc.RPCService;
import com.faforever.iceadapter.util.AgentUtil;
import com.faforever.iceadapter.util.CandidateUtil;
import com.faforever.iceadapter.util.LockUtil;
import com.faforever.iceadapter.util.TrayIcon;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.ice4j.TransportAddress;
import org.ice4j.ice.*;
import org.ice4j.ice.harvest.StunCandidateHarvester;
import org.ice4j.security.LongTermCredential;
import org.ice4j.socket.DelegatingDatagramSocket;
import org.ice4j.socket.IceSocketWrapper;

@Getter
@Slf4j
public class PeerIceModule {
    @Setter
    private static RPCService rpcService;

    private static final int SOCKET_BUFFER_SIZE = 2 * 1024 * 1024; // 2 MB

    static {
        DelegatingDatagramSocket.setDefaultReceiveBufferSize(SOCKET_BUFFER_SIZE);
    }

    private static boolean ALLOW_HOST = true;
    private static boolean ALLOW_REFLEXIVE = true;
    private static boolean ALLOW_RELAY = true;

    /** Whether the player chose relayed connections only ({@code --force-relay}). */
    private static boolean isForceRelay() {
        return !ALLOW_HOST && !ALLOW_REFLEXIVE;
    }

    public static void setForceRelay(boolean forceRelay) {
        if (forceRelay) {
            ALLOW_HOST = false;
            ALLOW_REFLEXIVE = false;
            ALLOW_RELAY = true;
        } else {
            ALLOW_HOST = true;
            ALLOW_REFLEXIVE = true;
            ALLOW_RELAY = true;
        }
    }

    private static final int MINIMUM_PORT =
            6112; // PORT (range +1000) to be used by ICE for communicating, each peer needs a seperate port
    private static final long FORCE_SRFLX_RELAY_INTERVAL =
            2 * 60 * 1000; // 2 mins, the interval in which multiple connects have to happen to force srflx/relay
    private static final int FORCE_SRFLX_COUNT = 1;
    private static final int FORCE_RELAY_COUNT = 2;

    // How long the offerer waits for an answer: the first wait, and the longest any wait gets. The answer takes the
    // signalling round trip through the lobby server plus the answerer's gathering, so a slow server or a far-away
    // answerer can need more than the first wait. Every wait that expires doubles the next one for this peer.
    private static final long FIRST_ANSWER_TIMEOUT_MILLIS = 6000;
    private static final long MAX_ANSWER_TIMEOUT_MILLIS = 24000;
    private static final int MAX_ANSWER_WAIT_LEVEL = 2;

    private final Peer peer;

    private Agent agent;
    private IceMediaStream mediaStream;
    private Component component;

    private volatile IceState iceState = NEW;
    private volatile boolean connected = false;

    // Where game data and echoes go once connected: the selected pair's own socket and remote address. Not the
    // component socket's active socket, which ice4j takes from the first pair nominated: when the controlling side
    // nominates two pairs and the other selects the second, the first may be one the remote never validated, and
    // the remote then discards everything sent on it.
    private volatile IceSocketWrapper dataSocket;
    private volatile TransportAddress dataTarget;
    private volatile Thread listenerThread;

    private PeerTurnRefreshModule turnRefreshModule;

    // Checks the connection by sending echo requests and initiates a reconnect if needed
    private final PeerConnectivityCheckerModule connectivityChecker = new PeerConnectivityCheckerModule(this);

    // A list of the timestamps of initiated connectivity attempts, used to detect if relay/srflx should be forced
    private final List<Long> connectivityAttemptTimes = new ArrayList<>();
    // How often have we been waiting for a response to local candidates/offer
    private final AtomicInteger awaitingCandidatesEventId = new AtomicInteger(0);
    // How long the next offer waits for its answer, see answerTimeoutMillis: up one each time a wait expires, and set
    // from how long the answer really took once a connection comes up, so it follows the signalling as it is now.
    private final AtomicInteger answerWaitLevel = new AtomicInteger(0);
    // When we sent our last offer, and how long its answer took to arrive; only the offerer uses them
    private volatile long offerSentAtNanos;
    private volatile long lastAnswerMillis = -1;

    private final Lock lockInit = new ReentrantLock();
    private final Lock lockLostConnection = new ReentrantLock();
    private final Lock lockMessageReceived = new ReentrantLock();

    public PeerIceModule(Peer peer) {
        this.peer = peer;
    }

    /**
     * Updates the current iceState and informs the client via RPC
     *
     * @param newState the new State
     */
    private void setState(IceState newState) {
        this.iceState = newState;
        rpcService.onIceConnectionStateChanged(IceAdapter.getId(), peer.getRemoteId(), iceState.getMessage());
        debug().peerStateChanged(this.peer);
    }

    private void applySocketBuffers(DatagramSocket socket) {
        if (socket == null) {
            return;
        }
        try {
            socket.setReceiveBufferSize(SOCKET_BUFFER_SIZE);
            socket.setSendBufferSize(SOCKET_BUFFER_SIZE);
        } catch (SocketException e) {
            log.warn("{} Could not set buffer size on socket", getLogPrefix(), e);
        }
    }

    /**
     * Will start the ICE Process
     */
    void initiateIce() {
        LockUtil.executeWithLock(lockInit, () -> {
            if (peer.isClosing()) {
                log.warn("{} Peer not connected anymore, aborting reinitiation of ICE", getLogPrefix());
                return;
            }

            if (iceState != NEW && iceState != DISCONNECTED) {
                log.warn(
                        "{} ICE already in progress, aborting re initiation. current state: {}",
                        getLogPrefix(),
                        iceState.getMessage());
                return;
            }

            setState(GATHERING);
            log.info("{} Initiating ICE for peer", getLogPrefix());

            createAgent();
            gatherCandidates();
        });
    }

    /**
     * Creates an agent and media stream for handling the ICE
     */
    private void createAgent() {
        if (agent != null) {
            AgentUtil.free(agent, mediaStream);
        }

        agent = new Agent();
        agent.setControlling(peer.isLocalOffer());

        mediaStream = agent.createMediaStream("faData");
    }

    /**
     * Gathers all local candidates, packs them into a message and sends them to the other peer via RPC
     */
    private void gatherCandidates() {
        log.info("{} Gathering ice candidates", getLogPrefix());

        // For STUN all servers are relevant (latency is not an issue)
        GameSession.getIceServers().stream()
                .flatMap(s -> s.stunAddresses().stream())
                .forEach(address -> {
                    log.info("{} Add STUN harvester for {}", getLogPrefix(), address.getHostName());
                    agent.addCandidateHarvester(new StunCandidateHarvester(address));
                });

        // TURN is latency sensitive
        List<IceServer> iceServers = getViableIceServers();
        iceServers.forEach(iceServer -> iceServer.turnAddresses().forEach(address -> {
            var harvester = new GuardedTurnCandidateHarvester(
                    address, new LongTermCredential(iceServer.turnUsername(), iceServer.turnCredential()));
            log.info("{} Add TURN harvester for {}", getLogPrefix(), address.getHostName());
            agent.addCandidateHarvester(harvester);
        }));

        CompletableFuture<Void> gatheringFuture = CompletableFuture.runAsync(
                () -> {
                    try {
                        component = agent.createComponent(
                                mediaStream,
                                MINIMUM_PORT
                                        + (int) (ThreadLocalRandom.current().nextDouble() * 999.0),
                                MINIMUM_PORT,
                                MINIMUM_PORT + 1000);
                        applySocketBuffers(component.getSocket());
                        applySocketBuffers(component.getComponentSocket());
                    } catch (IOException e) {
                        throw new RuntimeException(e);
                    }
                },
                IceAdapter.getExecutor());

        CompletableFuture.runAsync(
                () -> {
                    if (!gatheringFuture.isDone()) {
                        gatheringFuture.cancel(true);
                    }
                },
                CompletableFuture.delayedExecutor(5000, TimeUnit.MILLISECONDS, IceAdapter.getExecutor()));

        try {
            gatheringFuture.join();
        } catch (CompletionException e) {
            // Completed exceptionally
            log.error("{} Error while creating stream component/gathering candidates", getLogPrefix(), e);
            CompletableFuture.runAsync(this::onConnectionLost, IceAdapter.getExecutor());
            return;
        } catch (CancellationException e) {
            // was cancelled due to timeout
            log.error("{} Gathering candidates timed out", getLogPrefix(), e);
            CompletableFuture.runAsync(this::onConnectionLost, IceAdapter.getExecutor());
            return;
        }
        for (LocalCandidate candidate : component.getLocalCandidates()) {
            applySocketBuffers(candidate.getDatagramSocket());
        }

        long previousConnectivityAttempts = getConnectivityAttempsInThePast(FORCE_SRFLX_RELAY_INTERVAL);
        CandidatesMessage localCandidatesMessage = CandidateUtil.packCandidates(
                IceAdapter.getId(),
                peer.getRemoteId(),
                agent,
                component,
                previousConnectivityAttempts < FORCE_SRFLX_COUNT && ALLOW_HOST,
                previousConnectivityAttempts < FORCE_RELAY_COUNT && ALLOW_REFLEXIVE,
                ALLOW_RELAY,
                !isForceRelay(),
                getLogPrefix() + " our candidates");
        log.debug(
                "{} Sending own candidates to {}, offered candidates: {}",
                getLogPrefix(),
                peer.getRemoteId(),
                localCandidatesMessage.candidates().stream()
                        .map(it -> it.type().toString() + "(" + it.protocol() + ")")
                        .collect(Collectors.joining(", ")));
        setState(AWAITING_CANDIDATES);
        offerSentAtNanos = System.nanoTime();
        lastAnswerMillis = -1;
        rpcService.onIceMsg(localCandidatesMessage);

        // Abort and offer again when no answer arrives in time: the offer or the answer was lost, or the signalling is
        // slower than the wait, which the next attempt then waits longer for
        final int currentAwaitingCandidatesEventId = awaitingCandidatesEventId.incrementAndGet();
        final long answerTimeoutMillis = answerTimeoutMillis(answerWaitLevel.get());
        CompletableFuture.runAsync(
                () -> {
                    if (peer.isClosing()) {
                        log.warn(
                                "{} Peer {} not connected anymore, aborting reinitiation of ICE",
                                getLogPrefix(),
                                peer.getRemoteId());
                        return;
                    }
                    if (iceState == AWAITING_CANDIDATES
                            && currentAwaitingCandidatesEventId == awaitingCandidatesEventId.get()) {
                        int nextLevel =
                                answerWaitLevel.updateAndGet(level -> Math.min(level + 1, MAX_ANSWER_WAIT_LEVEL));
                        log.warn(
                                "{} No answer to our offer within {} ms, offering again; the next wait is {} ms",
                                getLogPrefix(),
                                answerTimeoutMillis,
                                answerTimeoutMillis(nextLevel));
                        onConnectionLost();
                    }
                },
                CompletableFuture.delayedExecutor(
                        answerTimeoutMillis, TimeUnit.MILLISECONDS, IceAdapter.getExecutor()));
    }

    /** How long an offer waits for its answer at {@code level}: 6 s, doubling per level, up to 24 s. */
    static long answerTimeoutMillis(int level) {
        return Math.min(
                FIRST_ANSWER_TIMEOUT_MILLIS << Math.clamp(level, 0, MAX_ANSWER_WAIT_LEVEL), MAX_ANSWER_TIMEOUT_MILLIS);
    }

    /** The lowest level whose wait is half as long again as an answer that took {@code answerMillis}. */
    static int answerWaitLevelFor(long answerMillis) {
        int level = 0;
        while (level < MAX_ANSWER_WAIT_LEVEL && answerTimeoutMillis(level) * 2 < answerMillis * 3) {
            level++;
        }
        return level;
    }

    private List<IceServer> getViableIceServers() {
        List<IceServer> allIceServers = GameSession.getIceServers();
        if (IceAdapter.getPingCount() <= 0 || allIceServers.isEmpty()) {
            return allIceServers;
        }

        // TURN servers with acceptable latency, or all TURN servers if none is fast enough
        TurnServerSelection.Selection selection =
                TurnServerSelection.forGathering(allIceServers, IceAdapter.getAcceptableLatency());
        log.info(
                selection.onlyAcceptable()
                        ? "Using TURN servers with acceptable latency: {}"
                        : "No TURN server within the acceptable latency, using all TURN servers: {}",
                selection.servers().stream()
                        .map(it -> "["
                                + it.turnAddresses().stream()
                                        .map(TransportAddress::toString)
                                        .collect(Collectors.joining(", "))
                                + "]")
                        .collect(Collectors.joining(", ")));
        return selection.servers();
    }

    /**
     * Starts harvesting local candidates if in answer mode, then initiates the actual ICE process
     *
     * @param remoteCandidatesMessage
     */
    public void onIceMessageReceived(CandidatesMessage remoteCandidatesMessage) {
        LockUtil.executeWithLock(lockMessageReceived, () -> {
            if (peer.isClosing()) {
                log.warn("{} Peer not connected anymore, discarding ice message", getLogPrefix());
                return;
            }

            // Start ICE async as it's blocking and this is the RPC thread
            CompletableFuture.runAsync(
                    () -> {
                        log.debug(
                                "{} Got IceMsg for peer, offered candidates: {}",
                                getLogPrefix(),
                                remoteCandidatesMessage.candidates().stream()
                                        .map(it -> it.type().toString() + "(" + it.protocol() + ")")
                                        .collect(Collectors.joining(", ")));

                        if (peer.isLocalOffer()) {
                            if (iceState != AWAITING_CANDIDATES) {
                                log.warn(
                                        "{} Received candidates unexpectedly, current state: {}",
                                        getLogPrefix(),
                                        iceState.getMessage());
                                return;
                            }
                            lastAnswerMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - offerSentAtNanos);

                        } else {
                            // Check if we are already processing an ICE offer and if so stop it
                            if (iceState != NEW && iceState != DISCONNECTED) {
                                log.info("{} Received new candidates/offer, stopping...", getLogPrefix());
                                onConnectionLost();
                            }

                            // Answer mode, initialize agent and gather candidates
                            initiateIce();
                        }

                        setState(CHECKING);

                        long previousConnectivityAttempts = getConnectivityAttempsInThePast(FORCE_SRFLX_RELAY_INTERVAL);
                        CandidateUtil.unpackCandidates(
                                remoteCandidatesMessage,
                                agent,
                                component,
                                mediaStream,
                                previousConnectivityAttempts < FORCE_SRFLX_COUNT && ALLOW_HOST,
                                previousConnectivityAttempts < FORCE_RELAY_COUNT && ALLOW_REFLEXIVE,
                                ALLOW_RELAY,
                                !isForceRelay(),
                                getLogPrefix() + " their candidates");

                        startIce();
                    },
                    IceAdapter.getExecutor());
        });
    }

    /**
     * Runs the actual connectivity establishment, candidates have been exchanged and need to be checked
     */
    private void startIce() {
        connectivityAttemptTimes.addFirst(System.currentTimeMillis());

        log.debug("{} Starting ICE for peer {}", getLogPrefix(), peer.getRemoteId());
        agent.startConnectivityEstablishment();

        // Wait for termination/completion of the agent
        long iceStartTime = System.currentTimeMillis();
        while (!Thread.currentThread().isInterrupted()
                && agent.getState()
                        != IceProcessingState
                                .COMPLETED) { // TODO include more?, maybe stop on COMPLETED, is that to early?
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                log.error("{} Interrupted while waiting for ICE", getLogPrefix(), e);
                onConnectionLost();
                return;
            }

            if (agent.getState() == IceProcessingState.FAILED) { // TODO null pointer due to no agent?
                onConnectionLost();
                return;
            }

            if (System.currentTimeMillis() - iceStartTime > 15_000) {
                log.error("{} ABORTING ICE DUE TO TIMEOUT", getLogPrefix());
                onConnectionLost();
                return;
            }
        }

        log.debug(
                "{} ICE terminated, connected, selected candidate pair: {} <-> {}",
                getLogPrefix(),
                component.getSelectedPair().getLocalCandidate().getType().toString(),
                component.getSelectedPair().getRemoteCandidate().getType().toString());

        selectDataPath(component.getSelectedPair());

        // We are connected
        connected = true;
        peer.getTraffic().iceConnected();
        rpcService.onConnected(IceAdapter.getId(), peer.getRemoteId(), true);
        setState(CONNECTED);

        if (component.getSelectedPair() != null && component.getSelectedPair().getLocalCandidate() != null) {
            applySocketBuffers(component.getSelectedPair().getLocalCandidate().getDatagramSocket());
        }

        if (component.getSelectedPair().getLocalCandidate().getType() == CandidateType.RELAYED_CANDIDATE) {
            turnRefreshModule = new PeerTurnRefreshModule(
                    this, (RelayedCandidate) component.getSelectedPair().getLocalCandidate());
        }

        if (peer.isLocalOffer()) {
            connectivityChecker.start();
            // Only now: an answer to an earlier offer can arrive while the next one waits, and it never connects
            long answerMillis = lastAnswerMillis;
            if (answerMillis >= 0) {
                answerWaitLevel.set(answerWaitLevelFor(answerMillis));
                log.info(
                        "{} The answer took {} ms; the next offer waits {} ms",
                        getLogPrefix(),
                        answerMillis,
                        answerTimeoutMillis(answerWaitLevel.get()));
            }
        }

        listenerThread =
                Thread.ofVirtual().name("ice-listener-" + peer.getRemoteId()).start(this::listener);
    }

    /**
     * Connection has been lost, ice failed or we received a new offer
     * Will close agent, stop listener and connectivity checker thread and change state to disconnected
     * Will then reinitiate ICE
     */
    public void onConnectionLost() {
        LockUtil.executeWithLock(lockLostConnection, () -> {
            if (iceState == DISCONNECTED) {
                log.warn("{} Lost connection, albeit already in ice state disconnected", getLogPrefix());
                return; // TODO: will this kill the life cycle?
            }

            IceState previousState = getIceState();

            if (connected) {
                log.warn("{} ICE connection has been lost for peer", getLogPrefix());
            }

            tearDown();

            if (peer.isClosing()) {
                log.warn("{} Peer not connected anymore, aborting onConnectionLost of ICE", getLogPrefix());
                return;
            }

            if (peer.getGameSession().isGameEnded()) {
                log.warn("{} GAME ENDED, ABORTING onConnectionLost of ICE for peer ", getLogPrefix());
                return;
            }

            if (previousState == CONNECTED) {
                TrayIcon.showMessage("Reconnecting to %s (connection lost)".formatted(this.peer.getRemoteLogin()));
            }

            if (previousState == CONNECTED && peer.isLocalOffer()) {
                // We were connected before, retry immediately
                CompletableFuture.runAsync(
                        this::initiateIce,
                        CompletableFuture.delayedExecutor(0, TimeUnit.MILLISECONDS, IceAdapter.getExecutor()));
            } else if (peer.isLocalOffer()) {
                // Last ice attempt didn't succeed, so wait a bit
                CompletableFuture.runAsync(
                        this::initiateIce,
                        CompletableFuture.delayedExecutor(5000, TimeUnit.MILLISECONDS, IceAdapter.getExecutor()));
            }
        });
    }

    /**
     * Data received from FA, prepends prefix and sends it via ICE to the other peer
     *
     * @param faData
     * @param length
     */
    void onFaDataReceived(byte[] faData, int length) {
        byte[] data = new byte[length + 1];
        data[0] = 'd';
        System.arraycopy(faData, 0, data, 1, length);
        if (!connected || component == null) {
            peer.getTraffic().droppedNotConnected();
            return;
        }
        sendViaIce(data, 0, data.length);
        peer.getTraffic().sentViaIce();
    }

    /**
     * Sends from here on over {@code selected}: its local candidate's socket, to its remote candidate's address. These
     * are the socket and address ice4j's component socket would use if it had picked this pair. Falls back to the
     * component socket for a local candidate whose socket is not exposed.
     *
     * <p>Works around <a href="https://github.com/jitsi/ice4j/issues/328">jitsi/ice4j#328</a>: when two candidate
     * pairs have the same priority, the controlling agent can nominate both, and the component socket then sends on
     * the pair nominated first instead of the selected one. Revisit once the adapter uses an ice4j version that
     * fixes it.
     */
    private void selectDataPath(CandidatePair selected) {
        LocalCandidate local = selected.getLocalCandidate();
        LocalCandidate base = local.getBase() != null ? local.getBase() : local;
        IceSocketWrapper socket = switch (base) {
            case HostCandidate host -> host.getCandidateIceSocketWrapper();
            case RelayedCandidate relayed -> relayed.getCandidateIceSocketWrapper();
            default -> null;
        };
        TransportAddress target = selected.getRemoteCandidate().getTransportAddress();
        if (socket == null) {
            log.warn(
                    "{} No socket for local candidate {}, sending through the component socket",
                    getLogPrefix(),
                    base.getType());
            return;
        }

        // ice4j's own choice, logged so that a mismatch shows how often it would have sent on the wrong pair.
        Object componentLocal = component.getComponentSocket().getLocalSocketAddress();
        if (componentLocal != null && !componentLocal.equals(socket.getLocalSocketAddress())) {
            log.warn(
                    "{} ice4j's component socket would have sent from {}, not from the selected pair's {}",
                    getLogPrefix(),
                    componentLocal,
                    socket.getLocalSocketAddress());
        }
        log.info("{} Sending game data from {} to {}", getLogPrefix(), socket.getLocalSocketAddress(), target);
        dataSocket = socket;
        dataTarget = target;
    }

    /**
     * Send date via ice to the other peer
     *
     * @param data
     * @param offset
     * @param length
     */
    void sendViaIce(byte[] data, int offset, int length) {
        if (connected && component != null) {
            try {
                IceSocketWrapper socket = dataSocket;
                TransportAddress target = dataTarget;
                if (socket != null && target != null) {
                    socket.send(new DatagramPacket(data, offset, length, target));
                } else {
                    component.getComponentSocket().send(new DatagramPacket(data, offset, length));
                }
            } catch (IOException e) {
                log.warn("{} Failed to send data via ICE", getLogPrefix(), e);
                onConnectionLost();
            } catch (NullPointerException e) {
                log.error("Component is null", e);
            }
        }
    }

    /**
     * Listens for data incoming via ice socket
     */
    public void listener() {
        log.debug("{} Now forwarding data from ICE to FA for peer", getLogPrefix());
        Component localComponent = component;

        byte[] data = new byte
                [65536]; // 64KiB = UDP MTU, in practice due to ethernet frames being <= 1500 B, this is often not used
        DatagramPacket packet = new DatagramPacket(data, data.length);
        while (!Thread.currentThread().isInterrupted() && IceAdapter.getGameSession() == peer.getGameSession()) {
            try {
                packet.setLength(data.length);
                localComponent.getComponentSocket().receive(packet);

                // ice4j's MergingDatagramSocket.receive() swallows the InterruptedException from its internal
                // wait(), restores the interrupt flag and returns normally WITHOUT filling the packet. The buffer
                // then still holds the previous packet's bytes with length == data.length, so we must not process it.
                if (Thread.currentThread().isInterrupted()) {
                    break;
                }

                if (packet.getLength() == 0) {
                    continue;
                }

                if (data[0] == 'd') {
                    // Received data
                    peer.getTraffic().receivedViaIce();
                    peer.onIceDataReceived(data, 1, packet.getLength() - 1);
                } else if (data[0] == 'e') {
                    // Received echo req/res
                    if (peer.isLocalOffer()) {
                        connectivityChecker.echoReceived(data, 0, packet.getLength());
                    } else {
                        sendViaIce(data, 0, packet.getLength()); // Turn around, send echo back
                    }
                } else {
                    log.warn(
                            "{} Received invalid packet, first byte: 0x{}, length: {}",
                            getLogPrefix(),
                            data[0],
                            packet.getLength());
                }

            } catch (IOException e) { // TODO: nullpointer from localComponent.xxxx????
                log.warn("{} Error while reading from ICE adapter", getLogPrefix(), e);
                if (component == localComponent) {
                    onConnectionLost();
                }
                return;
            }
        }

        log.debug("{} No longer listening for messages from ICE", getLogPrefix());
    }

    /**
     * Peer is being closed, tears down the ICE connection without reinitiating it
     */
    void close() {
        LockUtil.executeWithLock(lockLostConnection, this::tearDown);
    }

    /**
     * Stops listener, turn refresh and connectivity checker thread, informs the client about the disconnect,
     * changes state to disconnected and frees the agent. Safe to call multiple times.
     * Must be called while holding lockLostConnection.
     */
    private void tearDown() {
        if (listenerThread != null) {
            listenerThread.interrupt();
            listenerThread = null;
        }

        if (turnRefreshModule != null) {
            turnRefreshModule.close();
            turnRefreshModule = null;
        }

        connectivityChecker.stop();

        if (connected) {
            connected = false;
            rpcService.onConnected(IceAdapter.getId(), peer.getRemoteId(), false);
        }
        dataSocket = null;
        dataTarget = null;

        if (iceState != DISCONNECTED) {
            setState(DISCONNECTED);
        }

        if (agent != null) {
            AgentUtil.free(agent, mediaStream);
            agent = null;
            mediaStream = null;
            component = null;
        }

        debug().peerStateChanged(this.peer);
    }

    public long getConnectivityAttempsInThePast(final long millis) {
        // copy list to avoid concurrency issues
        return new ArrayList<>(connectivityAttemptTimes)
                .stream()
                        .filter(time -> time > (System.currentTimeMillis() - millis))
                        .count();
    }

    public String getLogPrefix() {
        return "ICE %s:".formatted(peer.getPeerIdentifier());
    }
}

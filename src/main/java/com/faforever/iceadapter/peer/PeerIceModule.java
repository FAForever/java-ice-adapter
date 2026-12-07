package com.faforever.iceadapter.peer;

import static com.faforever.iceadapter.model.IceState.*;

import com.faforever.iceadapter.ice4j.CandidatePolicy;
import com.faforever.iceadapter.ice4j.IceAttempt;
import com.faforever.iceadapter.ice4j.IceServer;
import com.faforever.iceadapter.ice4j.IceServerRegistry;
import com.faforever.iceadapter.ice4j.PeerTurnRefreshModule;
import com.faforever.iceadapter.ice4j.TurnServerSelection;
import com.faforever.iceadapter.model.CandidatesMessage;
import com.faforever.iceadapter.model.IceState;
import com.faforever.iceadapter.model.PeerSnapshot;
import com.faforever.iceadapter.port.AdapterObserver;
import com.faforever.iceadapter.port.AdapterObservers;
import com.faforever.iceadapter.port.ClientEvents;
import com.faforever.iceadapter.util.AdapterExecutor;
import com.faforever.iceadapter.util.LogAddresses;
import com.faforever.iceadapter.util.SerialExecutor;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.SocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.ice4j.TransportAddress;
import org.ice4j.ice.*;
import org.ice4j.socket.IceSocketWrapper;

@Getter
@Slf4j
public class PeerIceModule {
    private static final Duration CONNECTIVITY_TIMEOUT = Duration.ofSeconds(15);
    private static final Duration CLOSE_TIMEOUT = Duration.ofSeconds(5);

    private final Peer peer;
    private final ClientEvents clientEvents;
    private final CandidatePolicy candidatePolicy;
    private final IceServerRegistry iceServers;
    private final AdapterExecutor executor;

    // The current attempt to connect, null while there is none
    private volatile IceAttempt attempt;

    private volatile IceState iceState = NEW;
    private volatile boolean connected = false;

    // Where game data and echoes go once connected: the selected pair's own socket and remote address. Not the
    // component socket's active socket, which ice4j takes from the first pair nominated: when the controlling side
    // nominates two pairs and the other selects the second, the first may be one the remote never validated, and
    // the remote then discards everything sent on it. Read as one value, so a send cannot mix up two attempts.
    private volatile DataPath dataPath;

    /** The attempt that owns {@code socket}; {@code socket} and {@code target} are null for the component socket. */
    private record DataPath(IceAttempt attempt, IceSocketWrapper socket, TransportAddress target) {}

    private volatile Thread listenerThread;

    private PeerTurnRefreshModule turnRefreshModule;

    // Checks the connection by sending echo requests and initiates a reconnect if needed
    private final PeerConnectivityCheckerModule connectivityChecker;

    // How long our offers wait for their answers
    private final AnswerWait answerWait = new AnswerWait();

    // Every change of this peer's ICE state runs here, one after another. What blocks (gathering, the connectivity
    // checks) runs on the executor and reports back here; a report for an attempt that is no longer current is dropped.
    private final SerialExecutor stateExecutor;

    public PeerIceModule(
            Peer peer,
            ClientEvents clientEvents,
            CandidatePolicy candidatePolicy,
            IceServerRegistry iceServers,
            AdapterExecutor executor) {
        this.peer = peer;
        this.clientEvents = clientEvents;
        this.candidatePolicy = candidatePolicy;
        this.iceServers = iceServers;
        this.executor = executor;
        this.stateExecutor = new SerialExecutor(executor, "ICE " + peer.getPeerIdentifier());
        this.connectivityChecker = new PeerConnectivityCheckerModule(
                peer.getRemoteId(),
                peer.getRemoteLogin(),
                peer.getConfig().echoIntervalMs(),
                peer.getConfig().echoTimeoutMs(),
                new PeerConnectivityCheckerModule.Callbacks() {
                    @Override
                    public void sendEcho(byte[] echo) {
                        sendViaIce(echo, 0, echo.length);
                    }

                    @Override
                    public void onEchoTimeout() {
                        onConnectionLost();
                    }

                    @Override
                    public void onStatisticsChanged() {
                        reportToDiagnostics(debugger -> debugger.peerConnectivityUpdate(peer.snapshot()));
                    }
                });
    }

    /**
     * Updates the current iceState and informs the client via RPC
     *
     * @param newState the new State
     */
    private void setState(IceState newState) {
        this.iceState = newState;
        clientEvents.onIceConnectionStateChanged(peer.getConfig().id(), peer.getRemoteId(), iceState.getMessage());
        reportToDiagnostics(debugger -> debugger.peerStateChanged(peer.snapshot()));
    }

    /** The current attempt's agent, null while there is none; for diagnostics. */
    public Agent getAgent() {
        IceAttempt current = attempt;
        return current == null ? null : current.agent();
    }

    /** The current attempt's component, null until it has gathered; for diagnostics. */
    public Component getComponent() {
        IceAttempt current = attempt;
        return current == null ? null : current.component();
    }

    /**
     * Starts a new attempt as the offerer. Safe to call from any thread.
     */
    void initiateIce() {
        stateExecutor.execute(() -> startNewAttempt(null));
    }

    /**
     * Starts a new attempt: gathers our candidates and sends them, as an offer, or as the answer to {@code offer}.
     * Runs on the state executor.
     */
    private void startNewAttempt(CandidatesMessage offer) {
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

        startAttempt();
        gatherCandidates(attempt, offer);
    }

    /**
     * Replaces the current attempt with a new one
     */
    private void startAttempt() {
        if (attempt != null) {
            attempt.close();
        }

        attempt = new IceAttempt(peer.isLocalOffer(), getLogPrefix());
    }

    /**
     * Gathers all local candidates on the executor, then sends them from the state executor
     */
    private void gatherCandidates(IceAttempt current, CandidatesMessage offer) {
        log.info("{} Gathering ice candidates", getLogPrefix());

        // One snapshot for STUN and TURN, even if the client sets new servers meanwhile
        List<IceServer> allIceServers = iceServers.get();

        // For STUN all servers are relevant (latency is not an issue), TURN is latency sensitive
        current.addHarvesters(allIceServers, getViableIceServers(allIceServers));

        CompletableFuture.runAsync(() -> current.gather(executor), executor)
                .whenCompleteAsync((ignored, error) -> onGathered(current, error, offer), stateExecutor)
                .exceptionally(failure -> logFailure("Error while handling the gathered candidates", failure));
    }

    /** Gathering for {@code current} is done: sends our candidates, and with an offer to answer, starts checking. */
    private void onGathered(IceAttempt current, Throwable error, CandidatesMessage offer) {
        if (current != attempt) {
            return; // replaced or closed meanwhile
        }

        if (error != null) {
            Throwable cause =
                    error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
            if (cause instanceof CancellationException) {
                // was cancelled due to timeout
                log.error("{} Gathering candidates timed out", getLogPrefix(), cause);
            } else {
                log.error("{} Error while creating stream component/gathering candidates", getLogPrefix(), cause);
            }
            handleConnectionLost();
            return;
        }

        // Every attempt offers every kind of candidate: ICE prefers a direct pair and falls back to TURN only when
        // none works. Dropping kinds after a reconnect would leave a match on TURN after one hiccup.
        CandidatesMessage localCandidatesMessage =
                current.localCandidates(peer.getConfig().id(), peer.getRemoteId(), candidatePolicy);
        log.debug(
                "{} Sending own candidates to {}, offered candidates: {}",
                getLogPrefix(),
                peer.getRemoteId(),
                localCandidatesMessage.candidates().stream()
                        .map(it -> it.type().toString() + "(" + it.protocol() + ")")
                        .collect(Collectors.joining(", ")));
        setState(AWAITING_CANDIDATES);
        AnswerWait.Offer sent = answerWait.offerSent();
        clientEvents.onIceMsg(localCandidatesMessage);

        // Abort and offer again when no answer arrives in time: the offer or the answer was lost, or the signalling is
        // slower than the wait, which the next attempt then waits longer for
        onStateExecutorAfter(sent.timeoutMillis(), () -> onAnswerTimeout(sent));

        if (offer != null) {
            setState(CHECKING);
            current.addRemoteCandidates(offer, candidatePolicy);
            startConnecting(current);
        }
    }

    private void onAnswerTimeout(AnswerWait.Offer offer) {
        if (peer.isClosing()) {
            log.warn(
                    "{} Peer {} not connected anymore, aborting reinitiation of ICE",
                    getLogPrefix(),
                    peer.getRemoteId());
            return;
        }
        if (iceState == AWAITING_CANDIDATES && answerWait.isLatest(offer)) {
            long nextTimeoutMillis = answerWait.expired();
            log.warn(
                    "{} No answer to our offer within {} ms, offering again; the next wait is {} ms",
                    getLogPrefix(),
                    offer.timeoutMillis(),
                    nextTimeoutMillis);
            handleConnectionLost();
        }
    }

    /** Runs {@code task} on the state executor after {@code delayMillis}. */
    private void onStateExecutorAfter(long delayMillis, Runnable task) {
        executor.after(delayMillis, TimeUnit.MILLISECONDS).execute(() -> stateExecutor.execute(task));
    }

    private List<IceServer> getViableIceServers(List<IceServer> allIceServers) {
        if (peer.getConfig().pingCount() <= 0 || allIceServers.isEmpty()) {
            return allIceServers;
        }

        // TURN servers with acceptable latency, or all TURN servers if none is fast enough
        TurnServerSelection.Selection selection =
                TurnServerSelection.forGathering(allIceServers, peer.getConfig().acceptableLatency());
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
     * Handles the remote's offer or answer. Safe to call from any thread.
     *
     * @param remoteCandidatesMessage
     */
    public void onIceMessageReceived(CandidatesMessage remoteCandidatesMessage) {
        if (peer.isClosing()) {
            log.warn("{} Peer not connected anymore, discarding ice message", getLogPrefix());
            return;
        }

        stateExecutor.execute(() -> handleCandidates(remoteCandidatesMessage));
    }

    private void handleCandidates(CandidatesMessage remoteCandidatesMessage) {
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
            answerWait.answerReceived();

            setState(CHECKING);
            attempt.addRemoteCandidates(remoteCandidatesMessage, candidatePolicy);
            startConnecting(attempt);
        } else {
            // Check if we are already processing an ICE offer and if so stop it
            if (iceState != NEW && iceState != DISCONNECTED) {
                log.info("{} Received new candidates/offer, stopping...", getLogPrefix());
                handleConnectionLost();
            }

            // Answer mode, initialize agent and gather candidates; checking starts once they are sent
            startNewAttempt(remoteCandidatesMessage);
        }
    }

    /**
     * Runs the connectivity checks on the executor, candidates have been exchanged
     */
    private void startConnecting(IceAttempt current) {
        log.debug("{} Starting ICE for peer {}", getLogPrefix(), peer.getRemoteId());
        CompletableFuture.supplyAsync(() -> current.connect(CONNECTIVITY_TIMEOUT), executor)
                .whenCompleteAsync(
                        (outcome, error) -> {
                            if (error != null) {
                                log.error("{} Error while waiting for ICE", getLogPrefix(), error);
                                return;
                            }
                            onConnectOutcome(current, outcome);
                        },
                        stateExecutor)
                .exceptionally(failure -> logFailure("Error while handling the result of the ICE checks", failure));
    }

    /** Logs a failure that would otherwise stay inside a stage nobody reads. */
    private <T> T logFailure(String message, Throwable failure) {
        log.error("{} {}", getLogPrefix(), message, failure);
        return null;
    }

    private void onConnectOutcome(IceAttempt current, IceAttempt.Outcome outcome) {
        if (current != attempt) {
            return; // replaced or closed meanwhile
        }

        switch (outcome) {
            case CONNECTED -> {}
            case INTERRUPTED, FAILED -> {
                handleConnectionLost();
                return;
            }
            case TIMED_OUT -> {
                log.error("{} ABORTING ICE DUE TO TIMEOUT", getLogPrefix());
                handleConnectionLost();
                return;
            }
            case CLOSED -> {
                return;
            }
        }

        CandidatePair selectedPair = current.selectedPair();
        log.debug(
                "{} ICE terminated, connected, selected candidate pair: {} <-> {}",
                getLogPrefix(),
                selectedPair.getLocalCandidate().getType().toString(),
                selectedPair.getRemoteCandidate().getType().toString());

        selectDataPath(current, selectedPair);

        // We are connected
        connected = true;
        peer.getTraffic().iceConnected();
        clientEvents.onConnected(peer.getConfig().id(), peer.getRemoteId(), true);
        setState(CONNECTED);

        if (selectedPair.getLocalCandidate() != null) {
            current.applySocketBuffers(selectedPair.getLocalCandidate().getDatagramSocket());
        }

        if (selectedPair.getLocalCandidate().getType() == CandidateType.RELAYED_CANDIDATE) {
            turnRefreshModule = new PeerTurnRefreshModule(
                    peer.getRemoteLogin(), (RelayedCandidate) selectedPair.getLocalCandidate());
        }

        if (peer.isLocalOffer()) {
            connectivityChecker.start();
            answerWait
                    .connected()
                    .ifPresent(answerMillis -> log.info(
                            "{} The answer took {} ms; the next offer waits {} ms",
                            getLogPrefix(),
                            answerMillis,
                            answerWait.nextTimeoutMillis()));
        }

        listenerThread =
                Thread.ofVirtual().name("ice-listener-" + peer.getRemoteId()).start(() -> listener(current));
    }

    /**
     * Connection has been lost, ice failed or we received a new offer. Safe to call from any thread.
     * Will close agent, stop listener and connectivity checker thread and change state to disconnected
     * Will then reinitiate ICE
     */
    public void onConnectionLost() {
        stateExecutor.execute(this::handleConnectionLost);
    }

    /** Like {@link #onConnectionLost()}, unless {@code lost} is no longer the current attempt by then. */
    private void onConnectionLost(IceAttempt lost) {
        stateExecutor.execute(() -> {
            if (attempt == lost) {
                handleConnectionLost();
            }
        });
    }

    private void handleConnectionLost() {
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
            reportToDiagnostics(observer -> observer.reconnectingAfterLoss(peer.snapshot()));
        }

        ReconnectPolicy.delayAfterLoss(previousState, peer.isLocalOffer())
                .ifPresent(delay -> onStateExecutorAfter(delay.toMillis(), () -> startNewAttempt(null)));
    }

    /**
     * Data received from FA, prepends prefix and sends it via ICE to the other peer
     *
     * @param faData
     * @param length
     */
    void onFaDataReceived(byte[] faData, int length) {
        if (!connected || getComponent() == null) {
            peer.getTraffic().droppedNotConnected();
            return;
        }
        byte[] data = WireProtocol.encodeData(faData, length);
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
    private void selectDataPath(IceAttempt current, CandidatePair selected) {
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
            dataPath = new DataPath(current, null, null);
            return;
        }

        // ice4j's own choice, logged so that a mismatch shows how often it would have sent on the wrong pair.
        Object componentLocal = current.component().getComponentSocket().getLocalSocketAddress();
        if (componentLocal != null && !componentLocal.equals(socket.getLocalSocketAddress())) {
            log.warn(
                    "{} ice4j's component socket would have sent from {}, not from the selected pair's {}",
                    getLogPrefix(),
                    componentLocal instanceof SocketAddress address ? LogAddresses.of(address) : componentLocal,
                    LogAddresses.of(socket.getLocalSocketAddress()));
        }
        log.info(
                "{} Sending game data from {} to {}",
                getLogPrefix(),
                LogAddresses.of(socket.getLocalSocketAddress()),
                LogAddresses.of(target));
        dataPath = new DataPath(current, socket, target);
    }

    /**
     * Send date via ice to the other peer
     *
     * @param data
     * @param offset
     * @param length
     */
    void sendViaIce(byte[] data, int offset, int length) {
        DataPath path = dataPath;
        if (connected && path != null) {
            try {
                if (path.socket() != null) {
                    path.socket().send(new DatagramPacket(data, offset, length, path.target()));
                } else {
                    path.attempt().component().getComponentSocket().send(new DatagramPacket(data, offset, length));
                }
            } catch (IOException e) {
                log.warn("{} Failed to send data via ICE", getLogPrefix(), e);
                onConnectionLost(path.attempt());
            } catch (NullPointerException e) {
                log.error("Component is null", e);
            }
        }
    }

    /**
     * Listens for data incoming via ice socket
     */
    private void listener(IceAttempt localAttempt) {
        log.debug("{} Now forwarding data from ICE to FA for peer", getLogPrefix());
        Component localComponent = localAttempt.component();

        byte[] data = new byte
                [65536]; // 64KiB = UDP MTU, in practice due to ethernet frames being <= 1500 B, this is often not used
        DatagramPacket packet = new DatagramPacket(data, data.length);
        while (!Thread.currentThread().isInterrupted() && !peer.getGameSession().isClosed()) {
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

                switch (WireProtocol.typeOf(data)) {
                    case DATA -> {
                        peer.getTraffic().receivedViaIce();
                        peer.onIceDataReceived(
                                data, WireProtocol.DATA_OFFSET, packet.getLength() - WireProtocol.DATA_OFFSET);
                    }
                    case ECHO -> {
                        if (peer.isLocalOffer()) {
                            connectivityChecker.echoReceived(data, 0, packet.getLength());
                        } else {
                            sendViaIce(data, 0, packet.getLength()); // Turn around, send echo back
                        }
                    }
                    case UNKNOWN ->
                        log.warn(
                                "{} Received invalid packet, first byte: 0x{}, length: {}",
                                getLogPrefix(),
                                data[0],
                                packet.getLength());
                }

            } catch (IOException e) { // TODO: nullpointer from localComponent.xxxx????
                log.warn("{} Error while reading from ICE adapter", getLogPrefix(), e);
                onConnectionLost(localAttempt);
                return;
            }
        }

        log.debug("{} No longer listening for messages from ICE", getLogPrefix());
    }

    /**
     * Peer is being closed, tears down the ICE connection without reinitiating it
     */
    void close() {
        if (stateExecutor.isCurrentThread()) {
            tearDown();
            return;
        }
        try {
            CompletableFuture.runAsync(this::tearDown, stateExecutor)
                    .get(CLOSE_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            // The adapter is shutting down and runs no more tasks
            tearDown();
        } catch (TimeoutException e) {
            log.warn("{} Closing ICE took longer than {}, carrying on", getLogPrefix(), CLOSE_TIMEOUT);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException e) {
            log.error("{} Error while closing ICE", getLogPrefix(), e.getCause());
        }
    }

    /**
     * Stops listener, turn refresh and connectivity checker thread, informs the client about the disconnect,
     * changes state to disconnected and frees the agent. Safe to call multiple times.
     * Runs on the state executor.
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
            clientEvents.onConnected(peer.getConfig().id(), peer.getRemoteId(), false);
        }
        dataPath = null;

        if (iceState != DISCONNECTED) {
            setState(DISCONNECTED);
        }

        if (attempt != null) {
            attempt.close();
            attempt = null;
        }

        reportToDiagnostics(debugger -> debugger.peerStateChanged(peer.snapshot()));
    }

    /** This peer's ICE side for the diagnostics; reads the current attempt once. */
    PeerSnapshot snapshot(int localPort) {
        IceAttempt current = attempt;
        Component component = current == null ? null : current.component();
        CandidatePair selected = component == null ? null : component.getSelectedPair();
        LocalCandidate local = selected == null ? null : selected.getLocalCandidate();
        RemoteCandidate remote = selected == null ? null : selected.getRemoteCandidate();
        return new PeerSnapshot(
                peer.getRemoteId(),
                peer.getRemoteLogin(),
                peer.isLocalOffer(),
                localPort,
                iceState,
                connected,
                local == null ? null : local.getType(),
                remote == null ? null : remote.getType(),
                addressOf(local),
                addressOf(remote),
                connectivityChecker.getAverageRTT(),
                connectivityChecker.getLastPacketReceived(),
                connectivityChecker.getEchosReceived(),
                connectivityChecker.getInvalidEchosReceived());
    }

    /** A candidate's address, null for no candidate or one whose address ice4j does not know (yet). */
    private static String addressOf(Candidate<?> candidate) {
        if (candidate == null) {
            return null;
        }
        TransportAddress address = candidate.getHostAddress();
        return address == null ? null : address.toString();
    }

    /** Hands an event to the diagnostics; a failure there is logged and never stops the connection's state changes. */
    private void reportToDiagnostics(Consumer<AdapterObserver> event) {
        try {
            event.accept(AdapterObservers.all());
        } catch (RuntimeException e) {
            log.error("{} Error while reporting to the diagnostics", getLogPrefix(), e);
        }
    }

    public String getLogPrefix() {
        return "ICE %s:".formatted(peer.getPeerIdentifier());
    }
}

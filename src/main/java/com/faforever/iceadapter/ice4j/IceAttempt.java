package com.faforever.iceadapter.ice4j;

import com.faforever.iceadapter.model.CandidatesMessage;
import com.faforever.iceadapter.util.AdapterExecutor;
import com.faforever.iceadapter.util.ContextLogger;
import java.io.IOException;
import java.net.DatagramSocket;
import java.net.SocketException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.ice4j.ice.Agent;
import org.ice4j.ice.CandidatePair;
import org.ice4j.ice.Component;
import org.ice4j.ice.IceMediaStream;
import org.ice4j.ice.IceProcessingState;
import org.ice4j.ice.LocalCandidate;
import org.ice4j.ice.harvest.StunCandidateHarvester;
import org.ice4j.security.LongTermCredential;
import org.ice4j.socket.DelegatingDatagramSocket;

/**
 * One attempt to connect to a peer: an ice4j agent with its media stream and component, from gathering our candidates
 * to a selected pair. A new attempt starts on every offer and every reconnect; the old one is closed as a whole.
 */
public final class IceAttempt {
    private static final int SOCKET_BUFFER_SIZE = 2 * 1024 * 1024; // 2 MB

    static {
        DelegatingDatagramSocket.setDefaultReceiveBufferSize(SOCKET_BUFFER_SIZE);
    }

    private static final int MINIMUM_PORT =
            6112; // PORT (range +1000) to be used by ICE for communicating, each peer needs a seperate port

    private static final long GATHERING_TIMEOUT_MILLIS = 5000;

    /** How waiting for the connectivity checks ended. */
    public enum Outcome {
        CONNECTED,
        FAILED,
        TIMED_OUT,
        INTERRUPTED,
        /** The attempt was closed meanwhile, by a reconnect or the peer closing, which take care of what follows. */
        CLOSED
    }

    private final String peer;
    private final ContextLogger log;
    private final Agent agent;
    private final IceMediaStream mediaStream;
    private volatile Component component;
    private final AtomicBoolean closed = new AtomicBoolean(false);

    /** {@code peer} names the remote player in the log. */
    public IceAttempt(boolean controlling, String peer) {
        this.peer = peer;
        this.log = ContextLogger.forPeer(IceAttempt.class, peer);
        agent = new Agent();
        agent.setControlling(controlling);
        mediaStream = agent.createMediaStream("faData");
    }

    /** Gathers from every STUN server, and from the TURN servers of {@code turnServers}. */
    public void addHarvesters(List<IceServer> stunServers, List<IceServer> turnServers) {
        stunServers.stream().flatMap(s -> s.stunAddresses().stream()).forEach(address -> {
            log.info("Add STUN harvester for {}", address.getHostName());
            agent.addCandidateHarvester(new StunCandidateHarvester(address));
        });

        turnServers.forEach(iceServer -> iceServer.turnAddresses().forEach(address -> {
            var harvester = new GuardedTurnCandidateHarvester(
                    address, new LongTermCredential(iceServer.turnUsername(), iceServer.turnCredential()), peer);
            log.info("Add TURN harvester for {}", address.getHostName());
            agent.addCandidateHarvester(harvester);
        }));
    }

    /**
     * Creates the component, which gathers our candidates, and waits for it.
     *
     * @throws java.util.concurrent.CompletionException if creating the component failed
     * @throws java.util.concurrent.CancellationException if gathering took longer than 5 s
     */
    public void gather(AdapterExecutor executor) {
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
                executor);

        CompletableFuture.runAsync(
                () -> {
                    if (!gatheringFuture.isDone()) {
                        gatheringFuture.cancel(true);
                    }
                },
                executor.after(GATHERING_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS));

        gatheringFuture.join();

        for (LocalCandidate candidate : component.getLocalCandidates()) {
            applySocketBuffers(candidate.getDatagramSocket());
        }
    }

    /** Our candidates, as the offer or answer to send to {@code remoteId}. */
    public CandidatesMessage localCandidates(int localId, int remoteId, CandidatePolicy policy) {
        return CandidateUtil.packCandidates(localId, remoteId, agent, component, policy, peer);
    }

    /** Adds the remote's candidates and credentials from its offer or answer. */
    public void addRemoteCandidates(CandidatesMessage remoteCandidates, CandidatePolicy policy) {
        CandidateUtil.unpackCandidates(remoteCandidates, agent, component, mediaStream, policy, peer);
    }

    /** Runs the connectivity checks and waits for them to complete, fail or take longer than {@code timeout}. */
    public Outcome connect(Duration timeout) {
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
                log.error("Interrupted while waiting for ICE", e);
                return Outcome.INTERRUPTED;
            }

            if (closed.get()) {
                return Outcome.CLOSED;
            }

            if (agent.getState() == IceProcessingState.FAILED) {
                return Outcome.FAILED;
            }

            if (System.currentTimeMillis() - iceStartTime > timeout.toMillis()) {
                return Outcome.TIMED_OUT;
            }
        }
        return closed.get() ? Outcome.CLOSED : Outcome.CONNECTED;
    }

    public CandidatePair selectedPair() {
        return component.getSelectedPair();
    }

    public Agent agent() {
        return agent;
    }

    /** The component, once gathering created it. */
    public Component component() {
        return component;
    }

    public boolean isClosed() {
        return closed.get();
    }

    /** Frees the agent, which closes its sockets and deletes its TURN allocations. Safe to call more than once. */
    public void close() {
        // Only the first caller frees: a reconnect and a teardown can close the same attempt at once, under different
        // locks. Marked closed before freeing, so a wait on the attempt stops at once.
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        AgentUtil.free(agent, mediaStream);
    }

    public void applySocketBuffers(DatagramSocket socket) {
        if (socket == null) {
            return;
        }
        try {
            socket.setReceiveBufferSize(SOCKET_BUFFER_SIZE);
            socket.setSendBufferSize(SOCKET_BUFFER_SIZE);
        } catch (SocketException e) {
            log.warn("Could not set buffer size on socket", e);
        }
    }
}

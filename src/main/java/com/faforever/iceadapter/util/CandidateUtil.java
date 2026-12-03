package com.faforever.iceadapter.util;

import com.faforever.iceadapter.ice.CandidatePacket;
import com.faforever.iceadapter.ice.CandidatesMessage;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.ice4j.Transport;
import org.ice4j.TransportAddress;
import org.ice4j.ice.Agent;
import org.ice4j.ice.CandidateType;
import org.ice4j.ice.Component;
import org.ice4j.ice.IceMediaStream;
import org.ice4j.ice.LocalCandidate;
import org.ice4j.ice.RemoteCandidate;

@Slf4j
public class CandidateUtil {

    public static int candidateIDFactory = 0;

    public static CandidatesMessage packCandidates(
            int srcId,
            int destId,
            Agent agent,
            Component component,
            boolean allowHost,
            boolean allowReflexive,
            boolean allowRelay,
            boolean mayFallBack,
            String logContext) {
        final List<CandidatePacket> candidatePackets = new ArrayList<>();
        Set<CandidateType> usableTypes = usableTypes(
                component.getLocalCandidates().stream()
                        .map(LocalCandidate::getType)
                        .toList(),
                allowHost,
                allowReflexive,
                allowRelay,
                mayFallBack,
                logContext);

        for (LocalCandidate localCandidate : component.getLocalCandidates()) {
            String relAddr = null;
            int relPort = 0;

            if (localCandidate.getRelatedAddress() != null) {
                relAddr = localCandidate.getRelatedAddress().getHostAddress();
                relPort = localCandidate.getRelatedAddress().getPort();
            }

            CandidatePacket candidatePacket = new CandidatePacket(
                    localCandidate.getFoundation(),
                    localCandidate.getTransportAddress().getTransport().toString(),
                    localCandidate.getPriority(),
                    localCandidate.getTransportAddress().getHostAddress(),
                    localCandidate.getTransportAddress().getPort(),
                    localCandidate.getType(),
                    agent.getGeneration(),
                    String.valueOf(candidateIDFactory++),
                    relAddr,
                    relPort);

            if (usableTypes.contains(localCandidate.getType())) {
                candidatePackets.add(candidatePacket);
            }
        }

        Collections.sort(candidatePackets);

        return new CandidatesMessage(srcId, destId, agent.getLocalPassword(), agent.getLocalUfrag(), candidatePackets);
    }

    public static void unpackCandidates(
            CandidatesMessage remoteCandidatesMessage,
            Agent agent,
            Component component,
            IceMediaStream mediaStream,
            boolean allowHost,
            boolean allowReflexive,
            boolean allowRelay,
            boolean mayFallBack,
            String logContext) {
        Set<CandidateType> usableTypes = usableTypes(
                remoteCandidatesMessage.candidates().stream()
                        .filter(packet -> isUsablePacket(packet, agent))
                        .map(CandidatePacket::type)
                        .toList(),
                allowHost,
                allowReflexive,
                allowRelay,
                mayFallBack,
                logContext);

        // Set candidates
        mediaStream.setRemotePassword(remoteCandidatesMessage.password());
        mediaStream.setRemoteUfrag(remoteCandidatesMessage.ufrag());

        remoteCandidatesMessage.candidates().stream()
                .sorted() // just in case some ICE adapter implementation did not sort it yet
                .forEach(remoteCandidatePacket -> {
                    if (isUsablePacket(remoteCandidatePacket, agent)) {

                        TransportAddress mainAddress = new TransportAddress(
                                remoteCandidatePacket.ip(),
                                remoteCandidatePacket.port(),
                                Transport.parse(remoteCandidatePacket.protocol().toLowerCase()));

                        RemoteCandidate relatedCandidate = null;
                        if (remoteCandidatePacket.relAddr() != null && remoteCandidatePacket.relPort() > 0) {
                            TransportAddress relatedAddr = new TransportAddress(
                                    remoteCandidatePacket.relAddr(),
                                    remoteCandidatePacket.relPort(),
                                    Transport.parse(
                                            remoteCandidatePacket.protocol().toLowerCase()));
                            relatedCandidate = component.findRemoteCandidate(relatedAddr);
                        }

                        RemoteCandidate remoteCandidate = new RemoteCandidate(
                                mainAddress,
                                component,
                                remoteCandidatePacket
                                        .type(), // Expected to not return LOCAL or STUN (old names for host and srflx)
                                remoteCandidatePacket.foundation(),
                                remoteCandidatePacket.priority(),
                                relatedCandidate);

                        if (usableTypes.contains(remoteCandidate.getType())) {
                            component.addRemoteCandidate(remoteCandidate);
                        }
                    }
                });
    }

    private static boolean isUsablePacket(CandidatePacket packet, Agent agent) {
        return packet.generation() == agent.getGeneration() && packet.ip() != null && packet.port() > 0;
    }

    /**
     * The candidate types to offer or accept: those of {@code gathered} the reconnect escalation allows, or, if that
     * leaves none and {@code mayFallBack}, all of them. An offer or answer without candidates can never connect, and
     * after a failed attempt the escalation drops host candidates even where they are all a player has. Never falls
     * back for {@code --force-relay}, which the player chose. On the accepting side the fallback goes by what the
     * remote offered: if it has no relay, we accept its direct candidates again, which beats accepting nothing.
     * {@code logContext} names the peer and side in the warning logged when falling back.
     */
    public static Set<CandidateType> usableTypes(
            Collection<CandidateType> gathered,
            boolean allowHost,
            boolean allowReflexive,
            boolean allowRelay,
            boolean mayFallBack,
            String logContext) {
        Set<CandidateType> all = gathered.isEmpty() ? EnumSet.noneOf(CandidateType.class) : EnumSet.copyOf(gathered);
        Set<CandidateType> allowed = EnumSet.noneOf(CandidateType.class);
        for (CandidateType type : all) {
            if (isAllowedCandidate(allowHost, allowReflexive, allowRelay, type)) {
                allowed.add(type);
            }
        }
        if (allowed.isEmpty() && !all.isEmpty() && mayFallBack) {
            log.warn("{}: the reconnect escalation leaves none of {}; using them all", logContext, all);
            return all;
        }
        return allowed;
    }

    private static boolean isAllowedCandidate(
            boolean allowHost, boolean allowReflexive, boolean allowRelay, CandidateType candidateType) {
        // Candidate types LOCAL and STUN can never occur as they are deprecated and not used
        boolean isAllowedHostCandidate = allowHost && candidateType == CandidateType.HOST_CANDIDATE;
        boolean isAllowedReflexiveCandidate = allowReflexive
                && (candidateType == CandidateType.SERVER_REFLEXIVE_CANDIDATE
                        || candidateType == CandidateType.PEER_REFLEXIVE_CANDIDATE);
        boolean isAllowedRelayCandidate = allowRelay && candidateType == CandidateType.RELAYED_CANDIDATE;

        return isAllowedHostCandidate || isAllowedReflexiveCandidate || isAllowedRelayCandidate;
    }
}

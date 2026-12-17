package com.faforever.iceadapter.ice4j;

import com.faforever.iceadapter.util.ContextLogger;
import com.faforever.iceadapter.util.LogAddresses;
import java.net.InetAddress;
import org.ice4j.TransportAddress;
import org.ice4j.attribute.Attribute;
import org.ice4j.attribute.ErrorCodeAttribute;
import org.ice4j.attribute.LifetimeAttribute;
import org.ice4j.ice.Candidate;
import org.ice4j.ice.HostCandidate;
import org.ice4j.ice.RelayedCandidate;
import org.ice4j.ice.harvest.TurnCandidateHarvest;
import org.ice4j.ice.harvest.TurnCandidateHarvester;
import org.ice4j.message.Message;
import org.ice4j.message.Request;
import org.ice4j.message.Response;
import org.ice4j.security.LongTermCredential;
import org.ice4j.stack.TransactionID;

/**
 * ice4j's {@link TurnCandidateHarvester} with two additions ice4j does not have:
 *
 * <ul>
 *   <li>Its relayed candidates are not paired with remote candidates a TURN server cannot relay to. Public TURN
 *       servers refuse peers in private, loopback, link-local, CGNAT and unique local ranges, so every such pair would
 *       only produce failing CreatePermission requests (403 Forbidden). ice4j backs off and gives up on refused
 *       permissions since 3.2, but still forms those pairs: {@code TransportAddress.canReach} only compares the
 *       transport and the IP version.
 *   <li>It logs when the TURN server refuses or does not answer an Allocate or Refresh request: a failed Allocate is
 *       an offer without a relayed candidate, and a failed Refresh a relay that is about to expire.
 * </ul>
 */
public class FafTurnCandidateHarvester extends TurnCandidateHarvester {

    private final String peer;

    /** {@code peer} names the remote player in the log. */
    public FafTurnCandidateHarvester(TransportAddress turnServer, LongTermCredential longTermCredential, String peer) {
        super(turnServer, longTermCredential);
        this.peer = peer;
    }

    @Override
    protected TurnCandidateHarvest createHarvest(HostCandidate hostCandidate) {
        return new FafTurnCandidateHarvest(this, hostCandidate, ContextLogger.forPeer(getClass(), peer));
    }

    /**
     * Whether a TURN server can be expected to relay to the given address. Public TURN servers refuse peers in
     * private, loopback, link-local, CGNAT and unique local ranges.
     */
    static boolean isRelayablePeerAddress(InetAddress address) {
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return false;
        }

        byte[] bytes = address.getAddress();
        if (bytes.length == 4) {
            // 100.64.0.0/10 carrier-grade NAT
            return !((bytes[0] & 0xFF) == 100 && (bytes[1] & 0xC0) == 64);
        }
        // fc00::/7 unique local
        return (bytes[0] & 0xFE) != 0xFC;
    }

    /**
     * What went wrong with {@code request}, for the log: the error code and reason of {@code response}, or that no
     * response came. Names neither credentials nor addresses.
     */
    static String describeFailure(Request request, Response response) {
        String method = request == null ? "request" : request.getName();
        if (response == null) {
            return method + " got no response";
        }
        if (response.getAttribute(Attribute.ERROR_CODE) instanceof ErrorCodeAttribute error) {
            String reason = error.getReasonPhrase();
            return method + " refused with " + (int) error.getErrorCode()
                    + (reason == null || reason.isBlank() ? "" : " " + reason.strip());
        }
        return method + " refused without an error code";
    }

    /** Whether {@code request} is a Refresh that deletes the allocation, as sent when an attempt is closed. */
    static boolean isDeletion(Request request) {
        return request != null
                && request.getMessageType() == Message.REFRESH_REQUEST
                && request.getAttribute(Attribute.LIFETIME) instanceof LifetimeAttribute lifetime
                && lifetime.getLifetime() == 0;
    }

    private static class FafTurnCandidateHarvest extends TurnCandidateHarvest {

        private final ContextLogger log;

        FafTurnCandidateHarvest(TurnCandidateHarvester harvester, HostCandidate hostCandidate, ContextLogger log) {
            super(harvester, hostCandidate);
            this.log = log;
        }

        @Override
        protected RelayedCandidate createRelayedCandidate(
                TransportAddress transportAddress, TransportAddress mappedAddress) {
            return new RelayedCandidate(transportAddress, this, mappedAddress) {
                @Override
                public boolean canReach(Candidate<?> dst) {
                    return super.canReach(dst)
                            && isRelayablePeerAddress(dst.getTransportAddress().getAddress());
                }
            };
        }

        /**
         * Called for every error response and timeout, except a 401 or 438 that ice4j answers by retrying with
         * credentials or a new nonce. CreatePermission and ChannelBind failures are left to ice4j's
         * RelayedCandidateDatagramSocket, which logs the first of each series.
         */
        @Override
        protected boolean processErrorOrFailure(Response response, Request request, TransactionID transactionID) {
            if (request != null) {
                char type = request.getMessageType();
                if (type == Message.ALLOCATE_REQUEST) {
                    log.warn(
                            "No relayed candidate from TURN server {} for local {}: {}",
                            harvester.stunServer,
                            LogAddresses.of(hostCandidate.getTransportAddress()),
                            describeFailure(request, response));
                } else if (isDeletion(request)) {
                    log.debug(
                            "Could not delete the allocation on TURN server {}: {}",
                            harvester.stunServer,
                            describeFailure(request, response));
                } else if (type == Message.REFRESH_REQUEST) {
                    log.warn(
                            "Could not refresh the allocation on TURN server {}, the relay will expire: {}",
                            harvester.stunServer,
                            describeFailure(request, response));
                }
            }
            return super.processErrorOrFailure(response, request, transactionID);
        }
    }
}

package com.faforever.iceadapter.ice4j;

import java.net.InetAddress;
import org.ice4j.TransportAddress;
import org.ice4j.ice.Candidate;
import org.ice4j.ice.HostCandidate;
import org.ice4j.ice.RelayedCandidate;
import org.ice4j.ice.harvest.TurnCandidateHarvest;
import org.ice4j.ice.harvest.TurnCandidateHarvester;
import org.ice4j.security.LongTermCredential;

/**
 * A {@link TurnCandidateHarvester} whose relayed candidates are not paired with remote candidates a TURN server cannot
 * relay to. Public TURN servers refuse peers in private, loopback, link-local, CGNAT and unique local ranges, so every
 * such pair would only produce failing CreatePermission requests (403 Forbidden).
 *
 * <p>ice4j itself backs off and gives up on refused permissions since 3.2, but does not skip those pairs.
 */
public class GuardedTurnCandidateHarvester extends TurnCandidateHarvester {

    public GuardedTurnCandidateHarvester(TransportAddress turnServer, LongTermCredential longTermCredential) {
        super(turnServer, longTermCredential);
    }

    @Override
    protected TurnCandidateHarvest createHarvest(HostCandidate hostCandidate) {
        return new GuardedTurnCandidateHarvest(this, hostCandidate);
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

    private static class GuardedTurnCandidateHarvest extends TurnCandidateHarvest {

        GuardedTurnCandidateHarvest(TurnCandidateHarvester harvester, HostCandidate hostCandidate) {
            super(harvester, hostCandidate);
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
    }
}

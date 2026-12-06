package com.faforever.iceadapter.ice4j;

import lombok.experimental.UtilityClass;
import org.ice4j.ice.Agent;
import org.ice4j.ice.IceMediaStream;

@UtilityClass
public class AgentUtil {
    /**
     * Frees an ice4j agent so that its TURN allocations are deleted on the server.
     *
     * <p>{@link Agent#free()} shuts down the StunStack first, which stops every host candidate connector, and only then
     * removes the media streams. Closing a relayed candidate sends a TURN Refresh with lifetime 0 to delete its
     * allocation, through the host candidate's connector, which by then is stopped, so the packet is dropped and the
     * allocation stays on the server until it expires (ten minutes by default). Removing the media stream first closes
     * the relayed candidates while the connectors still send.
     *
     * <p>Before ice4j 3.2 this order also avoided a deadlock between closing a relayed candidate socket and stopping
     * the connectors (jitsi/ice4j#320, fixed in 3.2). The allocation cleanup is still needed, and checked by
     * {@code TurnRelayIT}.
     */
    public void free(Agent agent, IceMediaStream mediaStream) {
        if (mediaStream != null) {
            agent.removeStream(mediaStream);
        }
        agent.free();
    }
}

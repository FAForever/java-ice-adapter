package com.faforever.iceadapter.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;
import org.ice4j.ice.CandidateType;
import org.junit.jupiter.api.Test;

class CandidatesMessageTest {

    private final CandidatesMessage message = new CandidatesMessage(
            533760,
            533404,
            "gl8bf9dop2uhhgc37b0fi6ura",
            "761fu1k8kj23qv",
            List.of(
                    new CandidatePacket(
                            "1",
                            "udp",
                            2130706431,
                            "192.168.0.174",
                            6228,
                            CandidateType.HOST_CANDIDATE,
                            0,
                            "0",
                            null,
                            0),
                    new CandidatePacket(
                            "2",
                            "udp",
                            1694498815,
                            "86.131.53.140",
                            6228,
                            CandidateType.SERVER_REFLEXIVE_CANDIDATE,
                            0,
                            "1",
                            "192.168.0.174",
                            6228)));

    @Test
    void toStringLeavesOutThePasswordUfragAndAddresses() {
        String text = message.toString();

        assertFalse(text.contains("gl8bf9dop2uhhgc37b0fi6ura"), text);
        assertFalse(text.contains("761fu1k8kj23qv"), text);
        assertFalse(text.contains("86.131"), text);
        assertFalse(text.contains("192.168"), text);
    }

    @Test
    void toStringNamesThePlayersAndTheCandidates() {
        assertEquals(
                "CandidatesMessage[srcId=533760, destId=533404, candidates=[host/udp port 6228,"
                        + " srflx/udp port 6228]]",
                message.toString());
    }
}

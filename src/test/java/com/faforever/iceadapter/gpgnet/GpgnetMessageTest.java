package com.faforever.iceadapter.gpgnet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The headers and arguments the adapter sent as plain strings and objects before these types existed. */
class GpgnetMessageTest {

    @Test
    void createLobby() {
        GpgnetMessage message = new GpgnetMessage.CreateLobby(1, 7000, "alice", 42);

        assertEquals("CreateLobby", message.header());
        assertEquals(List.of(1, 7000, "alice", 42, 1), message.args());
    }

    @Test
    void hostGame() {
        GpgnetMessage message = new GpgnetMessage.HostGame("scmp_009");

        assertEquals("HostGame", message.header());
        assertEquals(List.of("scmp_009"), message.args());
    }

    @Test
    void joinGameAndConnectToPeerNameTheLocalRelayPort() {
        GpgnetMessage join = new GpgnetMessage.JoinGame(6112, "bob", 7);
        GpgnetMessage connect = new GpgnetMessage.ConnectToPeer(6113, "carol", 8);

        assertEquals("JoinGame", join.header());
        assertEquals(List.of("127.0.0.1:6112", "bob", 7), join.args());
        assertEquals("ConnectToPeer", connect.header());
        assertEquals(List.of("127.0.0.1:6113", "carol", 8), connect.args());
    }

    @Test
    void disconnectFromPeer() {
        GpgnetMessage message = new GpgnetMessage.DisconnectFromPeer(7);

        assertEquals("DisconnectFromPeer", message.header());
        assertEquals(List.of(7), message.args());
    }

    @Test
    void fromClientKeepsItsArgumentsAsTheyAreNullsIncluded() {
        Object[] args = {"a", 1, null};
        GpgnetMessage message = new GpgnetMessage.FromClient("Chat", args);
        args[0] = "changed";

        assertEquals("Chat", message.header());
        assertEquals(Arrays.asList("a", 1, null), message.args());
        assertThrows(UnsupportedOperationException.class, () -> message.args().add("more"));
    }
}

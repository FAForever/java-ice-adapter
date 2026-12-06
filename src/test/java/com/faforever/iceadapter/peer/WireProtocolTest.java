package com.faforever.iceadapter.peer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.faforever.iceadapter.peer.WireProtocol.PacketType;
import org.junit.jupiter.api.Test;

/** Pins the bytes on the wire: other adapter versions must keep understanding them. */
class WireProtocolTest {

    @Test
    void dataIsPrefixedWithD() {
        byte[] packet = WireProtocol.encodeData(new byte[] {7, 8, 9, 99}, 3);

        assertArrayEquals(new byte[] {'d', 7, 8, 9}, packet);
        assertEquals(PacketType.DATA, WireProtocol.typeOf(packet));
        assertEquals(1, WireProtocol.DATA_OFFSET);
    }

    @Test
    void anEchoIsEFollowedByTheClockBigEndian() {
        byte[] packet = WireProtocol.encodeEcho(0x0102030405060708L);

        assertArrayEquals(new byte[] {'e', 1, 2, 3, 4, 5, 6, 7, 8}, packet);
        assertEquals(PacketType.ECHO, WireProtocol.typeOf(packet));
        assertTrue(WireProtocol.isValidEcho(packet.length));
    }

    @Test
    void readsBackWhenAnEchoWasSent() {
        long sentAt = 1_765_000_000_123L;

        assertEquals(sentAt, WireProtocol.echoSentAtMillis(WireProtocol.encodeEcho(sentAt), 0));
    }

    @Test
    void readsAnEchoAtAnOffset() {
        byte[] echo = WireProtocol.encodeEcho(42);
        byte[] buffer = new byte[3 + echo.length];
        System.arraycopy(echo, 0, buffer, 3, echo.length);

        assertEquals(42, WireProtocol.echoSentAtMillis(buffer, 3));
    }

    @Test
    void anEchoOfAnyOtherLengthIsInvalid() {
        assertFalse(WireProtocol.isValidEcho(8));
        assertFalse(WireProtocol.isValidEcho(10));
    }

    @Test
    void anyOtherPrefixIsUnknown() {
        assertEquals(PacketType.UNKNOWN, WireProtocol.typeOf(new byte[] {'x', 1}));
    }
}

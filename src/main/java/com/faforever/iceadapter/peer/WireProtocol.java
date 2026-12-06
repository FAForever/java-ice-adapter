package com.faforever.iceadapter.peer;

import com.google.common.primitives.Longs;

/**
 * What adapters send each other over an ICE connection. Every packet starts with a one-byte prefix:
 *
 * <ul>
 *   <li>{@code 'd'}: game data, followed by the datagram the game sent, unchanged.
 *   <li>{@code 'e'}: an echo, followed by the sender's clock in milliseconds as 8 bytes, big-endian. The offerer sends
 *       echoes to measure the round trip and notice a dead connection; the answerer sends each back as it is.
 * </ul>
 *
 * <p>Other adapter versions speak this too, so it must not change.
 */
final class WireProtocol {
    static final byte DATA_PREFIX = 'd';
    static final byte ECHO_PREFIX = 'e';

    /** Where the game's datagram starts in a data packet. */
    static final int DATA_OFFSET = 1;

    static final int ECHO_LENGTH = 1 + Long.BYTES;

    enum PacketType {
        DATA,
        ECHO,
        UNKNOWN
    }

    private WireProtocol() {}

    /** The type of a packet by its first byte; the packet must not be empty. */
    static PacketType typeOf(byte[] packet) {
        return switch (packet[0]) {
            case DATA_PREFIX -> PacketType.DATA;
            case ECHO_PREFIX -> PacketType.ECHO;
            default -> PacketType.UNKNOWN;
        };
    }

    /** A data packet carrying the first {@code length} bytes of {@code gameData}. */
    static byte[] encodeData(byte[] gameData, int length) {
        byte[] packet = new byte[DATA_OFFSET + length];
        packet[0] = DATA_PREFIX;
        System.arraycopy(gameData, 0, packet, DATA_OFFSET, length);
        return packet;
    }

    /** An echo sent at {@code sentAtMillis}. */
    static byte[] encodeEcho(long sentAtMillis) {
        byte[] packet = new byte[ECHO_LENGTH];
        packet[0] = ECHO_PREFIX;
        System.arraycopy(Longs.toByteArray(sentAtMillis), 0, packet, 1, Long.BYTES);
        return packet;
    }

    /** Whether an echo of {@code length} bytes is well-formed. */
    static boolean isValidEcho(int length) {
        return length == ECHO_LENGTH;
    }

    /** When the echo starting at {@code offset} was sent, by its sender's clock; check {@link #isValidEcho} first. */
    static long echoSentAtMillis(byte[] packet, int offset) {
        return Longs.fromBytes(
                packet[offset + 1],
                packet[offset + 2],
                packet[offset + 3],
                packet[offset + 4],
                packet[offset + 5],
                packet[offset + 6],
                packet[offset + 7],
                packet[offset + 8]);
    }
}

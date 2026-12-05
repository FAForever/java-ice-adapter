package com.faforever.iceadapter.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.faforever.iceadapter.it.GpgNetMessage.GameState;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * A second game connects while the first one is still connected. The adapter drops the first game and serves the
 * new one; the first game's reader, ending because its socket was closed, must not take the new game down with it.
 */
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class GameReplacedIT {

    /** How long the new game's connection has to stay open to count as kept. */
    private static final int KEPT_MILLIS = 3_000;

    @RegisterExtension
    final Lobby lobby = new Lobby(0);

    @Test
    void secondGameConnectionIsKeptWhenTheFirstIsDropped() throws Exception {
        Player alice = lobby.player("alice").start();
        alice.awaitFromGame(Mark.START, GameState.LOBBY);

        Mark beforeSecondGame = lobby.mark();
        try (Socket secondGame = new Socket(InetAddress.getLoopbackAddress(), alice.adapter().gpgNetPort)) {
            alice.awaitGameConnection(beforeSecondGame, true);

            // The adapter reads from the new game, not only keeps its socket.
            sendGameState(secondGame.getOutputStream(), "Idle");
            alice.awaitFromGame(beforeSecondGame, GameState.IDLE);

            assertThat(closedByAdapterWithin(secondGame, KEPT_MILLIS))
                    .as("adapter closed the second game's connection")
                    .isFalse();

            assertThat(alice.status().path("gpgpnet").path("connected").asBoolean())
                    .as("gpgnet connected in the status")
                    .isTrue();
        }
    }

    /** Whether the adapter closes {@code socket} within {@code millis}; whatever it sends meanwhile is skipped. */
    private static boolean closedByAdapterWithin(Socket socket, int millis) throws IOException {
        socket.setSoTimeout(millis);
        InputStream in = socket.getInputStream();
        byte[] buffer = new byte[1024];
        try {
            while (true) {
                if (in.read(buffer) == -1) {
                    return true;
                }
            }
        } catch (SocketTimeoutException stillOpen) {
            return false;
        }
    }

    /** Writes a GPGNet {@code GameState} message as FA does: little-endian lengths, one string argument. */
    private static void sendGameState(OutputStream out, String state) throws IOException {
        ByteArrayOutputStream message = new ByteArrayOutputStream();
        writeString(message, "GameState");
        message.write(littleEndianInt(1)); // number of arguments
        message.write(1); // argument type: string
        writeString(message, state);
        out.write(message.toByteArray());
        out.flush();
    }

    private static void writeString(ByteArrayOutputStream out, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        out.write(littleEndianInt(bytes.length));
        out.write(bytes);
    }

    private static byte[] littleEndianInt(int value) {
        return ByteBuffer.allocate(4)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putInt(value)
                .array();
    }
}

package com.faforever.iceadapter.it;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * faf-test-harness's mock-game: speaks GPGNet to the adapter and, once told about a peer, sends it one
 * datagram every 100 ms with a sequence number.
 *
 * @see <a href="https://github.com/FAForever/faf-test-harness/blob/main/mock-game/README.md">mock-game</a>
 */
final class MockGameProcess implements AutoCloseable {

    final ManagedProcess process;

    private MockGameProcess(ManagedProcess process) {
        this.process = process;
    }

    static MockGameProcess start(IceAdapterProcess adapter, Path logDir) throws IOException {
        return start(adapter, logDir, null);
    }

    /**
     * Starts a game for {@code adapter} that launches its match {@code launchAfter} after it got its role, or never
     * for {@code null}. Launched, it plays a 10 s match (longer if twice the delay is longer) and then exits.
     */
    static MockGameProcess start(IceAdapterProcess adapter, Path logDir, Duration launchAfter) throws IOException {
        String name = "mock-game-" + adapter.login;
        // The game runs in logDir, so a relative LOG_FILE would resolve against logDir again.
        logDir = logDir.toAbsolutePath();
        return new MockGameProcess(new ManagedProcess(
                name,
                // In the adapter's namespace: the game reaches it over loopback.
                IceAdapterProcess.launcher(adapter.site),
                List.of(
                        // A stand-in for the game: a small heap keeps 16 of them next to 16 adapters in one VM.
                        "-Xmx128m",
                        "-jar",
                        IntegrationTestSupport.mockGameJar().toString(),
                        "--gpgnet-port=" + adapter.gpgNetPort,
                        "--lobby-port=" + adapter.lobbyPort,
                        "--player-id=" + adapter.playerId,
                        "--player-login=" + adapter.login,
                        "--game-uid=0",
                        // No lobby server here to launch the match against, so by default the game stays in the
                        // lobby, where peer traffic already flows.
                        "--launch-delay-seconds=" + (launchAfter == null ? -1 : launchAfter.toSeconds()),
                        "--lobby-timeout-seconds=120"),
                Map.of("LOG_FILE", logDir.resolve(name + ".jsonl").toString()),
                logDir));
    }

    /** Waits for the game to exit on its own and returns its exit code; 0 means it played its match to the end. */
    int awaitExit(Duration timeout) throws InterruptedException, TimeoutException {
        if (!process.awaitExit(timeout)) {
            throw new TimeoutException(process + " still running after " + timeout);
        }
        return process.exitValue();
    }

    /** The datagrams this game has received from {@code senderId} as of its latest progress line, or 0. */
    long trafficFrom(int senderId) throws IOException {
        return process.findLine(Pattern.compile(progressLine(senderId)))
                .map(match -> Long.parseLong(match.group(1)))
                .orElse(0L);
    }

    /**
     * Forward jumps in {@code senderId}'s sequence numbers as of this game's latest progress line, or 0. The
     * first datagram sets the baseline, so datagrams the adapter dropped before the peers connected do not
     * count.
     */
    long gapsFrom(int senderId) throws IOException {
        return process.findLine(Pattern.compile(progressLine(senderId)))
                .map(match -> Long.parseLong(match.group(2)))
                .orElse(0L);
    }

    /** Waits until this game has received at least {@code datagrams} datagrams from {@code senderId}. */
    long awaitTrafficFrom(int senderId, long datagrams, Duration timeout)
            throws IOException, InterruptedException, TimeoutException {
        String progress = progressLine(senderId);
        long deadline = System.nanoTime() + timeout.toNanos();
        while (true) {
            Matcher match = process.awaitLine(progress, Duration.ofNanos(Math.max(0, deadline - System.nanoTime())));
            long received = Long.parseLong(match.group(1));
            if (received >= datagrams) {
                return received;
            }
            if (System.nanoTime() > deadline) {
                throw new TimeoutException("only " + received + " of " + datagrams + " datagrams from player "
                        + senderId + " arrived within " + timeout);
            }
            Thread.sleep(250);
        }
    }

    /**
     * Waits until {@code datagrams} more datagrams from {@code senderId} have arrived than this game had
     * reported when called. A progress line lags up to 10 datagrams behind, so ask for more than that to
     * know some crossed after the call.
     */
    long awaitMoreTrafficFrom(int senderId, long datagrams, Duration timeout)
            throws IOException, InterruptedException, TimeoutException {
        return awaitTrafficFrom(senderId, trafficFrom(senderId) + datagrams, timeout);
    }

    /** Waits until this game has bound its lobby UDP socket on {@code port}, the one the adapter announced. */
    void awaitLobbySocketOn(int port) throws IOException, InterruptedException, TimeoutException {
        process.awaitLine("lobby socket bound on port " + port, Lobby.TIMEOUT);
    }

    /** Waits until this game has started hosting, as told by a {@code HostGame}. */
    void awaitHosting() throws IOException, InterruptedException, TimeoutException {
        process.awaitLine("Setting up game as host", Lobby.TIMEOUT);
    }

    private static String progressLine(int senderId) {
        return "peer traffic from player " + senderId + ": (\\d+) datagrams, highest sequence \\d+, gaps (\\d+)";
    }

    @Override
    public void close() throws InterruptedException {
        process.close();
    }
}

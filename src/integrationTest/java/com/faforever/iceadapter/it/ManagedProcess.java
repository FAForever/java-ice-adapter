package com.faforever.iceadapter.it;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.DatagramSocket;
import java.net.ServerSocket;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A java subprocess whose combined output goes to a log file, so it can be asserted on while running and
 * kept as CI evidence afterwards.
 */
class ManagedProcess implements AutoCloseable {

    private static final int PORT_RANGE_START = 20000;
    private static final int PORT_RANGE_END = 32000;
    private static final Set<Integer> HANDED_OUT = ConcurrentHashMap.newKeySet();

    private final String name;
    private final Process process;
    private final Path logFile;

    // Output read so far, guarded by this.
    private final List<String> lines = new ArrayList<>();
    private final ByteArrayOutputStream partialLine = new ByteArrayOutputStream();
    private long readPosition;

    ManagedProcess(String name, List<String> javaArgs, Map<String, String> env, Path logDir) throws IOException {
        this.name = name;
        Files.createDirectories(logDir);
        this.logFile = logDir.resolve(name + ".log");

        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.addAll(javaArgs);

        ProcessBuilder builder = new ProcessBuilder(command)
                .directory(logDir.toFile())
                .redirectErrorStream(true)
                .redirectOutput(logFile.toFile());
        builder.environment().putAll(env);
        Files.writeString(logFile, "");
        this.process = builder.start();
    }

    /** Waits for an output line matching {@code regex} and returns its match. */
    Matcher awaitLine(String regex, Duration timeout) throws IOException, InterruptedException, TimeoutException {
        Pattern pattern = Pattern.compile(regex);
        long deadline = System.nanoTime() + timeout.toNanos();
        while (true) {
            Optional<Matcher> match = findLine(pattern);
            if (match.isPresent()) {
                return match.get();
            }
            if (!process.isAlive()) {
                // It may have logged the line and exited after the read above.
                match = findLine(pattern);
                if (match.isPresent()) {
                    return match.get();
                }
                throw new IllegalStateException(name + " exited with " + process.exitValue() + " before logging /"
                        + regex + "/; see " + logFile);
            }
            if (System.nanoTime() > deadline) {
                throw new TimeoutException(
                        name + " did not log /" + regex + "/ within " + timeout + "; see " + logFile);
            }
            Thread.sleep(100);
        }
    }

    /** The last output line matching {@code pattern} so far. */
    synchronized Optional<Matcher> findLine(Pattern pattern) throws IOException {
        readNewOutput();
        for (int i = lines.size() - 1; i >= 0; i--) {
            Matcher matcher = pattern.matcher(lines.get(i));
            if (matcher.find()) {
                return Optional.of(matcher);
            }
        }
        return Optional.empty();
    }

    /**
     * Appends the lines written since the last call. Polling re-reads nothing, which matters for an adapter
     * that logs at DEBUG for minutes. A line still being written is kept back until its newline arrives.
     */
    private void readNewOutput() throws IOException {
        try (SeekableByteChannel channel = Files.newByteChannel(logFile)) {
            channel.position(readPosition);
            ByteBuffer buffer = ByteBuffer.allocate(64 * 1024);
            int read;
            while ((read = channel.read(buffer)) > 0) {
                readPosition += read;
                buffer.flip();
                while (buffer.hasRemaining()) {
                    byte b = buffer.get();
                    if (b == '\n') {
                        String line = partialLine.toString(StandardCharsets.UTF_8);
                        lines.add(line.endsWith("\r") ? line.substring(0, line.length() - 1) : line);
                        partialLine.reset();
                    } else {
                        partialLine.write(b);
                    }
                }
                buffer.clear();
            }
        }
    }

    Path logFile() {
        return logFile;
    }

    boolean isAlive() {
        return process.isAlive();
    }

    /** The exit code of a process that has exited. */
    int exitValue() {
        return process.exitValue();
    }

    @Override
    public String toString() {
        return name;
    }

    /** Waits for the process to exit on its own; returns whether it did within {@code timeout}. */
    boolean awaitExit(Duration timeout) throws InterruptedException {
        return process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
    }

    /** Kills the process without letting it shut down, as a crash would. */
    void kill() throws InterruptedException {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
        process.waitFor(5, TimeUnit.SECONDS);
    }

    @Override
    public void close() throws InterruptedException {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroy();
        if (!process.waitFor(5, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            process.waitFor(5, TimeUnit.SECONDS);
        }
    }

    /** A TCP port that is free now and has not been handed out before in this run. */
    static int freeTcpPort() throws IOException {
        return freePort(port -> {
            try (ServerSocket socket = new ServerSocket(port)) {
                return true;
            }
        });
    }

    /** A UDP port that is free now and has not been handed out before in this run. */
    static int freeUdpPort() throws IOException {
        return freePort(port -> {
            try (DatagramSocket socket = new DatagramSocket(port)) {
                return true;
            }
        });
    }

    private interface PortProbe {
        boolean bind(int port) throws IOException;
    }

    /**
     * The port is released before the subprocess binds it. An OS-assigned port lies in the ephemeral range,
     * where any outgoing connection can take it in the meantime (seen on the Linux runner), so the ports
     * come from below every platform's ephemeral range (Linux 32768+, Windows and macOS 49152+) and above the
     * adapter's own ICE range (6112-7112).
     */
    private static int freePort(PortProbe probe) throws IOException {
        for (int attempt = 0; attempt < 100; attempt++) {
            int port = ThreadLocalRandom.current().nextInt(PORT_RANGE_START, PORT_RANGE_END);
            if (!HANDED_OUT.add(port)) {
                continue;
            }
            try {
                if (probe.bind(port)) {
                    return port;
                }
            } catch (IOException e) {
                // In use; try another.
            }
        }
        throw new IOException("No free port in " + PORT_RANGE_START + "-" + PORT_RANGE_END);
    }
}

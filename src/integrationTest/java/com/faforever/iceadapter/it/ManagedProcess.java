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
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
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

    /** The name of the flight recording a process may be started with, see {@link #flightRecorded}. */
    static final String FLIGHT_RECORDING = "it";

    private final String name;

    // Whether the process was started with a flight recording named FLIGHT_RECORDING.
    private final boolean flightRecorded;
    private final Process process;
    private final Path logFile;

    // Output read so far, guarded by this.
    private final List<String> lines = new ArrayList<>();
    private final ByteArrayOutputStream partialLine = new ByteArrayOutputStream();
    private long readPosition;

    ManagedProcess(String name, List<String> javaArgs, Map<String, String> env, Path logDir) throws IOException {
        this(name, List.of(), javaArgs, env, logDir);
    }

    /**
     * Java with {@code javaArgs}, started through {@code launcher}, e.g. {@code ip netns exec <namespace>}; an empty
     * launcher starts it directly.
     */
    ManagedProcess(String name, List<String> launcher, List<String> javaArgs, Map<String, String> env, Path logDir)
            throws IOException {
        this(name, env, logDir, javaCommand(launcher, javaArgs));
    }

    /** Any program, not only java, e.g. a helper of the network lab. */
    static ManagedProcess command(String name, List<String> command, Map<String, String> env, Path logDir)
            throws IOException {
        return new ManagedProcess(name, env, logDir, command);
    }

    private static List<String> javaCommand(List<String> launcher, List<String> javaArgs) {
        List<String> command = new ArrayList<>(launcher);
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.addAll(javaArgs);
        return command;
    }

    private ManagedProcess(String name, Map<String, String> env, Path logDir, List<String> command) throws IOException {
        this.name = name;
        this.flightRecorded = command.stream().anyMatch(arg -> arg.startsWith("-XX:StartFlightRecording"));
        Files.createDirectories(logDir);
        this.logFile = logDir.resolve(name + ".log");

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

    /**
     * Writes thread dumps of this process next to its log, through {@code jcmd} of the JDK the tests run on, and
     * returns where. For a process that stopped answering, they show where it is stuck: {@code Thread.print} with its
     * lock and deadlock report, and {@code Thread.dump_to_file}, which also lists virtual threads. A process started
     * with a flight recording named {@value #FLIGHT_RECORDING} also gets that recording dumped, for how it got
     * there. Never throws; the returned text names each file written, or why it was not.
     */
    String dumpThreads() {
        String stem =
                name + "-threads-" + DateTimeFormatter.ofPattern("HHmmss-SSS").format(LocalTime.now());
        Path platform = logFile.resolveSibling(stem + ".txt");
        Path all = logFile.resolveSibling(stem + "-with-virtual.txt");
        Path recording = logFile.resolveSibling(stem + ".jfr");
        Path jcmdOutput = logFile.resolveSibling(stem + "-jcmd.txt");
        String pid = Long.toString(process.pid());
        try {
            String dumps = "thread dumps of " + name + ": " + dump(platform, platform, pid, "Thread.print", "-l")
                    + ", with virtual threads: " + dump(all, jcmdOutput, pid, "Thread.dump_to_file", jcmdPath(all));
            if (!flightRecorded) {
                return dumps;
            }
            return dumps + ", flight recording: "
                    + dump(
                            recording,
                            jcmdOutput,
                            pid,
                            "JFR.dump",
                            "name=" + FLIGHT_RECORDING,
                            "filename=" + jcmdPath(recording));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "no thread dump of " + name + ": interrupted";
        }
    }

    /** The number of threads the process runs now, from {@code /proc}; Linux only, -1 elsewhere. */
    long threadCount() {
        try (var tasks = Files.list(Path.of("/proc", Long.toString(process.pid()), "task"))) {
            return tasks.count();
        } catch (IOException e) {
            return -1;
        }
    }

    /**
     * Runs jcmd with its output appended to {@code output} and returns {@code result} if jcmd wrote it, or else why
     * not. Both are checked: jcmd exits non-zero on a rejected argument, but zero when {@code JFR.dump} finds no
     * recording.
     */
    private static String dump(Path result, Path output, String... arguments) throws InterruptedException {
        try {
            int exit = jcmd(output, arguments);
            if (exit != 0) {
                return "failed, jcmd exited with " + exit + "; see " + output;
            }
            if (!Files.isRegularFile(result) || Files.size(result) == 0) {
                return "not written; see " + output;
            }
            return result.toString();
        } catch (IOException | TimeoutException e) {
            return "failed: " + e;
        }
    }

    private static int jcmd(Path output, String... arguments)
            throws IOException, InterruptedException, TimeoutException {
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "jcmd").toString());
        command.addAll(List.of(arguments));
        Process jcmd = new ProcessBuilder(command)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(output.toFile()))
                .start();
        try {
            if (!jcmd.waitFor(30, TimeUnit.SECONDS)) {
                throw new TimeoutException("jcmd " + String.join(" ", arguments) + " did not finish; see " + output);
            }
            return jcmd.exitValue();
        } finally {
            // Also when JUnit interrupts the wait: jcmd must not outlive the test.
            if (jcmd.isAlive()) {
                jcmd.destroyForcibly();
            }
        }
    }

    /**
     * {@code path} as a diagnostic command argument. jcmd joins its arguments into one command line that the JVM
     * splits at spaces again, so the path is quoted; and with forward slashes, which Java accepts on Windows too, so
     * the parser never sees a backslash.
     */
    private static String jcmdPath(Path path) {
        return '"' + path.toAbsolutePath().toString().replace('\\', '/') + '"';
    }

    /**
     * Stops the process for {@code duration} without killing it ({@code SIGSTOP}, then {@code SIGCONT}), as a system
     * that stalls under load, a long GC pause or a laptop's lid would: its threads and timers do not run, sockets
     * keep their buffers. Blocks for {@code duration}.
     */
    void freeze(Duration duration) throws IOException, InterruptedException {
        signal("-STOP");
        try {
            Thread.sleep(duration.toMillis());
        } finally {
            signal("-CONT");
        }
    }

    private void signal(String signal) throws IOException, InterruptedException {
        Process kill = new ProcessBuilder("kill", signal, Long.toString(process.pid()))
                .redirectErrorStream(true)
                .start();
        if (!kill.waitFor(10, TimeUnit.SECONDS) || kill.exitValue() != 0) {
            throw new IOException("kill " + signal + " " + process.pid() + " failed");
        }
    }

    boolean isAlive() {
        return process.isAlive();
    }

    long pid() {
        return process.pid();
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

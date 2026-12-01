package com.faforever.iceadapter.it;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * A short Markdown account of a failed run, {@code failure-digest.md} in its log directory: the failure, then for
 * each process log the lines that usually tell what went wrong. CI puts it on the run's summary page, so a failure can
 * be understood there without downloading the logs.
 */
final class FailureDigest {

    static final String FILE = "failure-digest.md";

    /** Lines worth reading in any log: problems, peer life cycle, ICE outcomes and per-hop traffic counts. */
    private static final Pattern NOTABLE = Pattern.compile(String.join(
            "|",
            "\\b(WARN|ERROR|SEVERE|WARNING)\\b",
            "Exception",
            "c\\.f\\.i\\.IceAdapter - ",
            "PeerTrafficStats",
            "ICE terminated",
            "ABORT",
            "Lost connection",
            "Closing peer",
            "Initiating ICE",
            // ice4j: which pair each side nominated and selected, which senders it accepts, and data it dropped
            "Nominat",
            "Selected pair",
            "Adding allowed address",
            "Discarded \\d+ packets",
            // Mock game
            "first datagram",
            "New peer",
            "Setting up game",
            "Joining game",
            "crash",
            "exit",
            // coturn
            "ALLOCATE processed",
            "lifetime=0",
            "allocation timeout",
            "error \\d{3}"));

    /** Notable by the patterns above, but noise in every run: teardown, and no telemetry server in tests. */
    private static final Pattern IGNORED = Pattern.compile(String.join(
            "|", "Failed to receive: java.net.SocketException: Socket closed", "Telemetry", "Tray icon not supported"));

    /** Where a failure's stack trace leaves the test and enters the test framework. */
    private static final Pattern FRAMEWORK_FRAME =
            Pattern.compile("^\\s+at (org\\.junit\\.|java\\.base/(jdk\\.internal|java\\.lang\\.reflect)\\.)");

    /** The mock game reports its traffic per sender every second; only the last report of each sender is kept. */
    private static final Pattern TRAFFIC_REPORT = Pattern.compile("peer traffic from player (\\d+):");

    private static final int NOTABLE_LINES_PER_LOG = 80;
    private static final int TAIL_LINES = 10;
    private static final int MAX_LINE = 400;

    private FailureDigest() {}

    static void write(Path runDir, String failure) throws IOException {
        StringBuilder digest = new StringBuilder();
        digest.append("### ")
                .append(runDir.getParent().getParent().getFileName())
                .append('.')
                .append(runDir.getParent().getFileName())
                .append(" (")
                .append(runDir.getFileName())
                .append(")\n\n```\n")
                .append(withoutFrameworkFrames(failure))
                .append("\n```\n");
        for (Path log : logs(runDir)) {
            digest.append("\n<details><summary>")
                    .append(runDir.relativize(log).toString().replace('\\', '/'))
                    .append("</summary>\n\n```\n");
            digestOf(readLines(log)).forEach(line -> digest.append(line).append('\n'));
            digest.append("```\n</details>\n");
        }
        Files.writeString(runDir.resolve(FILE), digest);
    }

    /**
     * The process logs of a run. An adapter writes the same lines to its own log file under {@code ice-adapter-*}
     * as to its captured output, so only the captured output counts.
     */
    private static List<Path> logs(Path runDir) throws IOException {
        try (Stream<Path> paths = Files.walk(runDir)) {
            return paths.filter(path -> path.toString().endsWith(".log"))
                    .filter(path -> !path.getParent().getFileName().toString().startsWith("ice-adapter-"))
                    .sorted()
                    .toList();
        }
    }

    private static List<String> digestOf(List<String> lines) {
        List<String> notable = new ArrayList<>();
        Map<String, String> lastTrafficReport = new LinkedHashMap<>();
        for (String line : lines) {
            Matcher report = TRAFFIC_REPORT.matcher(line);
            if (report.find()) {
                lastTrafficReport.put(report.group(1), line);
            } else if (NOTABLE.matcher(line).find() && !IGNORED.matcher(line).find() && !line.startsWith("\tat ")) {
                notable.add(truncate(line, MAX_LINE));
            }
        }
        List<String> digest = new ArrayList<>();
        if (notable.size() > NOTABLE_LINES_PER_LOG) {
            digest.add("... " + (notable.size() - NOTABLE_LINES_PER_LOG) + " earlier notable lines left out");
            notable = notable.subList(notable.size() - NOTABLE_LINES_PER_LOG, notable.size());
        }
        digest.addAll(notable);
        if (!lastTrafficReport.isEmpty()) {
            digest.add("-- last traffic report per sender:");
            lastTrafficReport.values().forEach(line -> digest.add(truncate(line, MAX_LINE)));
        }
        digest.add("-- last " + Math.min(TAIL_LINES, lines.size()) + " of " + lines.size() + " lines:");
        lines.subList(Math.max(0, lines.size() - TAIL_LINES), lines.size())
                .forEach(line -> digest.add(truncate(line, MAX_LINE)));
        return digest;
    }

    /** A log's lines, tolerating the odd byte that is not UTF-8, as a process killed mid-write can leave. */
    private static List<String> readLines(Path log) throws IOException {
        return StandardCharsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE)
                .decode(ByteBuffer.wrap(Files.readAllBytes(log)))
                .toString()
                .lines()
                .toList();
    }

    /** The failure's stack traces up to where the test framework calls in, which says nothing about the failure. */
    private static String withoutFrameworkFrames(String failure) {
        StringBuilder kept = new StringBuilder();
        boolean inFramework = false;
        for (String line : failure.lines().toList()) {
            boolean frame = line.stripLeading().startsWith("at ");
            if (FRAMEWORK_FRAME.matcher(line).find()) {
                if (!inFramework) {
                    kept.append("\t...\n");
                }
                inFramework = true;
            } else if (!frame || !inFramework) {
                inFramework = false;
                kept.append(truncate(line, MAX_LINE)).append('\n');
            }
        }
        return truncate(kept.toString().strip(), 6000);
    }

    private static String truncate(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max) + " …";
    }
}

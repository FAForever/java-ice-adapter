package com.faforever.iceadapter.it;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/** Paths handed over by the Gradle {@code integrationTest} task. */
final class IntegrationTestSupport {

    private IntegrationTestSupport() {}

    static Path iceAdapterJar() {
        return existingFile("iceAdapter.jar");
    }

    static Path mockGameJar() {
        return existingFile("mockGame.jar");
    }

    /** How many passed runs of each test keep their logs; failed runs keep theirs until {@code gradle clean}. */
    private static final int PASSED_RUNS_KEPT = 3;

    private static final String RESULT_FILE = "result.txt";
    private static final String PASSED = "PASSED";
    private static final DateTimeFormatter RUN_NAME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");

    /**
     * A new directory for one run of a test, {@code build/integration-test-logs/<class>/<method>/<start time>}, kept
     * for CI to upload. Each run gets its own, so a rerun never overwrites the logs of one that failed.
     */
    static Path newRunLogDir(Class<?> testClass, String testMethod) throws IOException {
        String base = System.getProperty("integrationTest.logDir", "build/integration-test-logs");
        // Absolute, because the processes run in this directory and get paths in it as arguments.
        Path testDir = Path.of(base, testClass.getSimpleName(), testMethod).toAbsolutePath();
        Files.createDirectories(testDir);
        String name = RUN_NAME.format(LocalDateTime.now());
        Path runDir = testDir.resolve(name);
        for (int i = 2; Files.exists(runDir); i++) {
            runDir = testDir.resolve(name + "-" + i);
        }
        return Files.createDirectory(runDir);
    }

    /**
     * Records how a run ended in its {@code result.txt}, then deletes the logs of all but the latest passed runs of
     * the same test. Runs that failed, or never got as far as this, are left alone.
     */
    static void finishRun(Path runDir, Optional<Throwable> failure) throws IOException {
        String result = failure.map(f -> {
                    StringWriter trace = new StringWriter();
                    f.printStackTrace(new PrintWriter(trace));
                    return "FAILED\n\n" + trace;
                })
                .orElse(PASSED + "\n");
        Files.writeString(runDir.resolve(RESULT_FILE), result);
        if (failure.isEmpty()) {
            deleteFlightRecordings(runDir);
        }

        List<Path> passedRuns;
        try (Stream<Path> runs = Files.list(runDir.getParent())) {
            passedRuns = runs.filter(IntegrationTestSupport::passed).sorted().toList();
        }
        for (Path old : passedRuns.subList(0, Math.max(0, passedRuns.size() - PASSED_RUNS_KEPT))) {
            deleteRecursively(old);
        }
    }

    private static boolean passed(Path runDir) {
        try {
            return Files.readString(runDir.resolve(RESULT_FILE)).startsWith(PASSED);
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Flight recordings run to megabytes per adapter and are only worth keeping for a run that failed: the {@code .jfr}
     * files and the {@code jfr-*} repositories.
     */
    private static void deleteFlightRecordings(Path runDir) throws IOException {
        List<Path> recordings;
        try (Stream<Path> paths = Files.walk(runDir)) {
            recordings = paths.filter(path -> {
                        String name = path.getFileName().toString();
                        return name.endsWith(".jfr") || name.startsWith("jfr-");
                    })
                    .toList();
        }
        for (Path recording : recordings) {
            // A .jfr file inside a repository is gone with its repository.
            if (Files.exists(recording)) {
                deleteRecursively(recording);
            }
        }
    }

    private static void deleteRecursively(Path dir) throws IOException {
        try (Stream<Path> paths = Files.walk(dir)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
    }

    private static Path existingFile(String property) {
        String value = System.getProperty(property);
        if (value == null || !Files.isRegularFile(Path.of(value))) {
            throw new IllegalStateException("System property " + property + " must point to a file (was " + value
                    + "); run ./gradlew" + " integrationTest");
        }
        return Path.of(value);
    }
}

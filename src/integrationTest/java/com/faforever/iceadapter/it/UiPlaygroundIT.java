package com.faforever.iceadapter.it;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * Not a test: a lobby to look at the adapter's windows without a game, before and after a change to them. Run it with
 * {@code ./gradlew uiPlayground}.
 *
 * <p>alice hosts with {@code --debug-window --info-window}, the way the client starts the adapter when the player
 * turns the windows on. Mock games stand in for Forged Alliance. A fixed script then changes everything the windows
 * show: players join, alice reconnects to one, one leaves, one crashes and comes back. Each step waits {@code
 * ui.stepSeconds} (default 8) and, on macOS, takes a screenshot of each of alice's windows, {@code NN-step-W.png} in
 * the run's log directory (W = 1 for the largest window), so the same points can be compared between two versions of
 * the windows. Only the adapter's windows are captured, not the rest of the screen; {@code screencapture} needs the
 * terminal (or IDE) to have the Screen Recording permission. Elsewhere there are no screenshots.
 *
 * <p>Afterwards the windows stay open for {@code ui.minutes} (default 10) to click around: the reconnect buttons, the
 * info window's buttons, the tray icon. Closing the adapter from its window (or the time running out) ends the run.
 */
@Tag("ui")
@Timeout(value = 3, unit = TimeUnit.HOURS)
class UiPlaygroundIT {

    private static final Duration STEP = Duration.ofSeconds(Long.getLong("ui.stepSeconds", 8));
    private static final Duration HOLD = Duration.ofMinutes(Long.getLong("ui.minutes", 10));

    @RegisterExtension
    final Lobby lobby = new Lobby(4799);

    private int shot = 0;
    private long alicePid;

    @Test
    void showTheWindowsThroughALobby() throws Exception {
        Player alice = lobby.player("alice")
                .adapterOption("--debug-window")
                .adapterOption("--info-window")
                .start();
        alicePid = alice.adapter().process.pid();
        Player bob = lobby.player("bob").start();
        Player carol = lobby.player("carol").start();
        Player dave = lobby.player("dave").start();

        lobby.host(alice);
        step("alice hosts, no peers yet");

        lobby.join(bob);
        lobby.join(carol);
        step("bob and carol joined");

        lobby.join(dave);
        step("dave joined");

        lobby.reconnectWithoutWaiting(alice, bob);
        step("alice reconnects to bob");
        lobby.awaitTrafficResumes(alice, bob);
        step("alice and bob connected again");

        lobby.leave(carol);
        step("carol left");

        lobby.crash(dave);
        step("dave crashed, nobody told alice");
        Thread.sleep(STEP.multipliedBy(3).toMillis());
        step("alice still waits for dave");

        Player daveAgain = lobby.restart(dave);
        lobby.join(daveAgain);
        step("dave is back");

        log("The windows stay open for " + HOLD.toMinutes() + " min; closing the adapter from its window ends it");
        long deadline = System.nanoTime() + HOLD.toNanos();
        while (System.nanoTime() < deadline && alice.adapter().process.isAlive()) {
            Thread.sleep(1000);
        }
        if (!alice.adapter().process.isAlive()) {
            log("alice's adapter exited with " + alice.adapter().process.exitValue());
        }
    }

    /** Lets the windows catch up, then logs what was done and takes a screenshot. */
    private void step(String what) throws Exception {
        Thread.sleep(STEP.toMillis());
        shot++;
        log(String.format("%02d %s", shot, what));
        screenshotWindows(alicePid, String.format("%02d-%s", shot, what.replaceAll("[^A-Za-z0-9]+", "-")));
    }

    /**
     * Lists the titled windows of process {@code pid}, also those on another Space: id, width, height per line.
     * JavaScript for Automation reads them from the window server; the titles need the Screen Recording permission.
     */
    private static final String LIST_WINDOWS = """
            ObjC.import('CoreGraphics');
            function run(argv) {
              const pid = parseInt(argv[0]);
              const info = ObjC.castRefToObject($.CGWindowListCopyWindowInfo($.kCGWindowListOptionAll, 0));
              const out = [];
              for (let i = 0; i < info.count; i++) {
                const w = info.objectAtIndex(i);
                if (w.objectForKey('kCGWindowOwnerPID').js !== pid || w.objectForKey('kCGWindowLayer').js !== 0) continue;
                // Untitled are hidden helper windows, not the adapter's.
                const title = w.objectForKey('kCGWindowName');
                if (!title || !title.js) continue;
                const b = w.objectForKey('kCGWindowBounds');
                out.push([w.objectForKey('kCGWindowNumber').js, b.objectForKey('Width').js,
                          b.objectForKey('Height').js].join(' '));
              }
              return out.join('\\n');
            }
            """;

    /** Saves each window of process {@code pid} as {@code name-W.png}, the largest first. macOS only. */
    private void screenshotWindows(long pid, String name) throws Exception {
        if (!System.getProperty("os.name").toLowerCase().contains("mac")) {
            return;
        }
        Path script = Files.createTempFile("list-windows", ".js");
        try {
            Files.writeString(script, LIST_WINDOWS);
            List<long[]> windows = new ArrayList<>();
            for (String line : run("osascript", "-l", "JavaScript", script.toString(), String.valueOf(pid))
                    .split("\n")) {
                String[] fields = line.trim().split(" ");
                if (fields.length == 3) {
                    long width = Long.parseLong(fields[1]);
                    long height = Long.parseLong(fields[2]);
                    windows.add(new long[] {Long.parseLong(fields[0]), width * height});
                }
            }
            windows.sort(Comparator.comparingLong((long[] w) -> w[1]).reversed());
            for (int i = 0; i < windows.size(); i++) {
                Path file = lobby.logDir().resolve(name + "-" + (i + 1) + ".png");
                // -o: without the shadow, -x: without the sound. A hidden window cannot be captured; it is left out.
                try {
                    run("screencapture", "-x", "-o", "-l" + windows.get(i)[0], file.toString());
                } catch (IllegalStateException e) {
                    log("No screenshot of window " + windows.get(i)[0] + ": "
                            + e.getMessage().strip());
                }
            }
        } finally {
            Files.deleteIfExists(script);
        }
    }

    /** Runs {@code command}, gives it 30 s, and returns its output. Its output goes to a file, so a command that
     * hangs with it open still runs into the timeout. */
    private static String run(String... command) throws Exception {
        Path outputFile = Files.createTempFile("ui-playground", ".out");
        Process process = new ProcessBuilder(command)
                .redirectErrorStream(true)
                .redirectOutput(outputFile.toFile())
                .start();
        try {
            boolean finished = process.waitFor(30, TimeUnit.SECONDS);
            String output = Files.readString(outputFile, StandardCharsets.UTF_8);
            if (!finished || process.exitValue() != 0) {
                throw new IllegalStateException(String.join(" ", command)
                        + (finished ? " failed: " : " did not finish within 30 s: ")
                        + output);
            }
            return output;
        } finally {
            process.destroyForcibly();
            Files.deleteIfExists(outputFile);
        }
    }

    private static void log(String message) {
        System.out.println(LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss")) + " [ui] " + message);
    }
}

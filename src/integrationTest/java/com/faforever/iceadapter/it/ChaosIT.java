package com.faforever.iceadapter.it;

import com.faforever.iceadapter.it.NetworkLab.Direction;
import com.faforever.iceadapter.it.NetworkLab.Impairment;
import com.faforever.iceadapter.it.NetworkLab.Nat;
import com.faforever.iceadapter.it.NetworkLab.Site;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.RepetitionInfo;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * Seeded random trouble in a four-player lobby on mixed networks: players leave, crash and rejoin, the server makes
 * pairs reconnect, links go down one way or both, addresses change, signalling messages get lost or held back, loss
 * comes in bursts. Afterwards the network heals, and every player still in the game has to end up connected to every
 * other, forwarding game traffic both ways.
 *
 * <p>Each step is written to {@code chaos.txt} in the run's log directory with its seed; {@code -Dchaos.seed=N}
 * replays a run, {@code -Dchaos.steps=N} sets how many steps (default 12). Runs in the network lab ({@link
 * NetworkLab}).
 */
@Tag("netlab")
@Timeout(value = 15, unit = TimeUnit.MINUTES)
class ChaosIT {

    /** How long everything gets to settle once the network is healed. */
    private static final Duration SETTLE = Duration.ofSeconds(60);

    @RegisterExtension
    final Lobby lobby = new Lobby(4725);

    private final Map<Player, Site> sites = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.ScheduledExecutorService scheduler =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
    /** What {@link #later} scheduled; checked at the end, so a restore that failed fails the test. */
    private final List<ScheduledFuture<?>> trouble = new ArrayList<>();
    /**
     * The latest fault on each site's loss and each pair's signalling: a fault set on top of an earlier one replaces
     * it, so only the latest may end it. Guarded by itself: setting a fault and taking it over happen together, and
     * so do checking and ending it.
     */
    private final Map<Object, Integer> latestFault = new java.util.concurrent.ConcurrentHashMap<>();

    private Path journal;

    /**
     * A test that failed midway leaves trouble scheduled: cancel it, before the lobby and the lab are torn down
     * (JUnit runs this before the extension's own teardown).
     */
    @AfterEach
    void cancelPendingTrouble() throws InterruptedException {
        scheduler.shutdownNow();
        scheduler.awaitTermination(30, TimeUnit.SECONDS);
    }

    @RepeatedTest(4)
    void lobbyRecoversFromRandomTrouble(RepetitionInfo repetition) throws Exception {
        long seed = Long.getLong("chaos.seed", System.nanoTime()) + repetition.getCurrentRepetition();
        int steps = Integer.getInteger("chaos.steps", 16);
        Random random = new Random(seed);
        journal = lobby.logDir().resolve("chaos.txt");
        log("seed " + seed + ", " + steps + " steps (replay with -Dchaos.seed="
                + (seed - repetition.getCurrentRepetition()) + " and the same repetition)");

        NetworkLab lab = lobby.networkLab();
        Nat[][] networks = {
            {Nat.HOME_ROUTER},
            {Nat.SYMMETRIC},
            {Nat.CARRIER_GRADE},
            {Nat.HOME_ROUTER},
            {Nat.HOME_ROUTER, Nat.CARRIER_GRADE}
        };
        List<Player> players = new ArrayList<>();
        // -Pit.chaos.players=N: more players than networks above cycle through them, every third dual-stack.
        int playerCount = Integer.getInteger("chaos.players", networks.length);
        log("players: " + playerCount);
        for (int i = 0; i < playerCount; i++) {
            String login = "p" + (i + 1);
            Nat[] network = networks[i % networks.length];
            Site site =
                    i >= networks.length && i % 3 == 0 ? lab.dualStackSite(login, network) : lab.site(login, network);
            site.impair(Impairment.of(Duration.ofMillis(20 + random.nextInt(120)), 0));
            Player player =
                    lobby.player(login).at(site).iceServer(lab.iceServer()).start();
            sites.put(player, site);
            players.add(player);
        }
        lobby.host(players.getFirst());
        lobby.joinAtOnce(players.subList(1, players.size()), Duration.ofSeconds(120));
        new Mesh(lobby, players).awaitTrafficBetweenAll();
        log("lobby up: " + players.size() + " players");

        for (int step = 1; step <= steps; step++) {
            List<Player> members = lobby.members();
            Player someone = members.get(random.nextInt(members.size()));
            Player joiner = members.get(1 + random.nextInt(members.size() - 1));
            Player other = pickOther(random, members, someone);
            Site site = sites.get(someone);
            switch (random.nextInt(10)) {
                case 0 -> {
                    log(step, joiner.login() + " leaves and rejoins");
                    lobby.leave(joiner);
                    Player back = lobby.restart(joiner);
                    sites.put(back, sites.get(joiner));
                    lobby.joinWithoutWaiting(back);
                }
                case 1 -> {
                    log(step, joiner.login() + " crashes, the others are told after 5 s, it rejoins");
                    lobby.crash(joiner);
                    Thread.sleep(5000);
                    for (Player remaining : lobby.members()) {
                        remaining.adapter().control.disconnectFromPeer(joiner.id());
                    }
                    Player back = lobby.restart(joiner);
                    sites.put(back, sites.get(joiner));
                    lobby.joinWithoutWaiting(back);
                }
                case 2 -> {
                    log(step, "the server makes " + someone.login() + " and " + other.login() + " reconnect");
                    lobby.reconnectWithoutWaiting(someone, other);
                }
                case 3 -> {
                    int seconds = 3 + random.nextInt(25);
                    log(step, someone.login() + "'s link goes down for " + seconds + " s (meanwhile, more happens)");
                    site.cut();
                    later(seconds, someone.login() + "'s link is back", site::restore);
                }
                case 4 -> {
                    Direction direction = random.nextBoolean() ? Direction.UPLOAD : Direction.DOWNLOAD;
                    int seconds = 3 + random.nextInt(25);
                    log(step, someone.login() + "'s " + direction + " goes down for " + seconds + " s");
                    site.uplink().cut(direction);
                    later(
                            seconds,
                            someone.login() + "'s " + direction + " is back",
                            () -> site.uplink().restore(direction));
                }
                case 8 -> {
                    int millis = 500 + random.nextInt(1500);
                    log(
                            step,
                            "the server relays " + someone.login() + " <-> " + other.login() + " " + millis
                                    + " ms late for 20 s");
                    Object pair = java.util.Set.of(someone.login(), other.login());
                    faultUntilReplaced(
                            pair,
                            () -> lobby.signallingFaults().latencyBetween(someone, other, Duration.ofMillis(millis)),
                            20,
                            "the server is fast again for " + someone.login() + " <-> " + other.login(),
                            () -> lobby.signallingFaults().latencyBetween(someone, other, Duration.ZERO));
                }
                case 5 -> {
                    log(step, someone.login() + " gets a new public address");
                    site.changePublicAddress();
                }
                case 6 -> {
                    log(step, "the next ICE message " + someone.login() + " -> " + other.login() + " is lost");
                    lobby.signallingFaults().dropNext(someone, other, 1);
                }
                case 7 -> {
                    int seconds = 2 + random.nextInt(9);
                    log(
                            step,
                            "the next ICE message " + someone.login() + " -> " + other.login() + " is held " + seconds
                                    + " s");
                    lobby.signallingFaults().delayNext(someone, other, Duration.ofSeconds(seconds));
                }
                default -> {
                    int percent = 10 + random.nextInt(40);
                    log(step, someone.login() + " loses " + percent + " % for 10 s");
                    faultUntilReplaced(
                            site,
                            () -> site.impair(Impairment.of(Duration.ofMillis(60), percent)),
                            10,
                            someone.login() + " loses nothing again",
                            () -> site.impair(Impairment.of(Duration.ofMillis(60), 0)));
                }
            }
            int pause = random.nextInt(5);
            Thread.sleep(pause * 1000L);
        }

        log("waiting for the trouble still running to end");
        scheduler.shutdown();
        if (!scheduler.awaitTermination(60, TimeUnit.SECONDS)) {
            throw new IllegalStateException("trouble still running after 60 s");
        }
        for (ScheduledFuture<?> ended : trouble) {
            // Throws if that trouble failed to end, e.g. a link that could not be restored.
            ended.get();
        }
        log("healing: every link restored, the server fast; settling for " + SETTLE.toSeconds() + " s");
        for (Player a : lobby.members()) {
            for (Player b : lobby.members()) {
                if (a != b) {
                    lobby.signallingFaults().latency(a, b, Duration.ZERO);
                }
            }
        }
        Thread.sleep(SETTLE.toMillis());
        List<Player> members = lobby.members();
        log("checking the mesh of " + members.stream().map(Player::login).toList());
        try {
            Mesh mesh = new Mesh(lobby, members);
            mesh.awaitTrafficBetweenAll();
            mesh.awaitMoreTrafficOnEveryLink();
            log("mesh complete, selected pairs " + mesh.selectedPairCounts());
        } catch (Throwable e) {
            log("MESH BROKEN: " + e);
            throw e;
        }
    }

    /** Trouble that ends on its own after {@code seconds}, while the next steps already happen. */
    private void later(int seconds, String what, ThrowingRunnable action) {
        trouble.add(scheduler.schedule(
                () -> {
                    try {
                        log("  ... " + what);
                        action.run();
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                    return null;
                },
                seconds,
                TimeUnit.SECONDS));
    }

    /**
     * Sets a fault on {@code target} with {@code start}, and ends it with {@code end} after {@code seconds}, unless a
     * later fault on the same target replaced it: then the later one ends it, on its own schedule.
     */
    private void faultUntilReplaced(
            Object target, ThrowingRunnable start, int seconds, String what, ThrowingRunnable end) throws Exception {
        int fault;
        synchronized (latestFault) {
            start.run();
            fault = latestFault.merge(target, 1, Integer::sum);
        }
        later(seconds, what, () -> {
            synchronized (latestFault) {
                if (latestFault.get(target) == fault) {
                    end.run();
                } else {
                    log("  ... (not yet: a later fault holds it)");
                }
            }
        });
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private static Player pickOther(Random random, List<Player> members, Player not) {
        List<Player> others = new ArrayList<>(members);
        others.remove(not);
        return others.get(random.nextInt(others.size()));
    }

    private void log(int step, String what) throws Exception {
        log("step " + step + ": " + what);
    }

    private synchronized void log(String line) throws Exception {
        Files.writeString(
                journal, LocalTime.now() + "  " + line + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }
}

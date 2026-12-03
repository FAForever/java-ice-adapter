package com.faforever.iceadapter.it;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/**
 * A custom game's lobby, with the test in the place of the lobby server and every player's FAF client: it starts
 * the players, decides whose signalling messages reach whom, and tells the adapters to host/join/connect/disconnect
 * in the order the server and client do. How those reach the adapters is up to {@link AdapterControl} and {@link
 * Signalling}.
 *
 * <p>Register it per test with {@code @RegisterExtension final Lobby lobby = new Lobby(GAME_ID);}. It gives each
 * test its own log directory and closes every process it started when the test ends.
 */
final class Lobby implements BeforeEachCallback, AfterEachCallback {

    static final Duration TIMEOUT = Duration.ofSeconds(30);

    private static final String MAP = "monument_valley.v0001";

    private final int gameId;
    private Path logDir;
    private int nextPlayerId = 1;

    /** Everything to close after the test, newest first. */
    private final Deque<AutoCloseable> resources = new ConcurrentLinkedDeque<>();

    private final List<Player> started = new CopyOnWriteArrayList<>();
    private final Map<String, Integer> startsPerLogin = new HashMap<>();

    /** Where the server routes signalling messages, by player id: the running adapter of each player. */
    private final Map<Integer, Player> routing = new ConcurrentHashMap<>();

    /** The players in the game, host first, in the order they joined. */
    private final List<Player> members = new CopyOnWriteArrayList<>();

    /** For each pair of player ids, lower id first, the id of the one told to offer. */
    private final Map<List<Integer>, Integer> offerers = new ConcurrentHashMap<>();

    private final SignallingFaults signallingFaults = new SignallingFaults();
    private final Signalling signalling = new RpcRelaySignalling(routing::get, signallingFaults);

    Lobby(int gameId) {
        this.gameId = gameId;
    }

    @Override
    public void beforeEach(ExtensionContext context) throws IOException {
        logDir = IntegrationTestSupport.newRunLogDir(
                context.getRequiredTestClass(), context.getRequiredTestMethod().getName());
    }

    @Override
    public void afterEach(ExtensionContext context) throws Exception {
        Exception failure = null;
        for (AutoCloseable resource : resources) {
            try {
                resource.close();
            } catch (Exception e) {
                if (failure == null) {
                    failure = e;
                } else {
                    failure.addSuppressed(e);
                }
            }
        }
        resources.clear();
        Optional<Throwable> outcome = context.getExecutionException();
        IntegrationTestSupport.finishRun(logDir, outcome.isPresent() ? outcome : Optional.ofNullable(failure));
        if (failure != null) {
            throw failure;
        }
    }

    int gameId() {
        return gameId;
    }

    Path logDir() {
        return logDir;
    }

    /** A new player with the next free id. Configure it, then {@link Player.Builder#start()} it. */
    Player.Builder player(String login) {
        return new Player.Builder(this, nextPlayerId++, login);
    }

    /**
     * Starts {@code player} again under the same id, login and options, as after a crash: a fresh adapter and game,
     * in the lobby but not yet in the game. {@link #join(Player)} it to bring it back.
     */
    Player restart(Player player) throws Exception {
        return new Player.Builder(player.options()).start();
    }

    /** A coturn server for this test, closed after every player. Skips the test where Docker cannot run it. */
    CoturnServer coturn() throws Exception {
        return coturn(CoturnServer.Config.DEFAULT);
    }

    /** Like {@link #coturn()}, set up as {@code config} says. */
    CoturnServer coturn(CoturnServer.Config config) throws Exception {
        CoturnServer.requireAvailable();
        CoturnServer coturn = CoturnServer.start(logDir, config);
        resources.addFirst(coturn);
        return coturn;
    }

    /**
     * A network lab for this test, torn down after every player. Skips the test outside the lab container; see
     * {@link NetworkLab}.
     */
    NetworkLab networkLab() throws Exception {
        NetworkLab.requireAvailable();
        NetworkLab lab = NetworkLab.start(logDir);
        resources.addFirst(lab);
        return lab;
    }

    /** {@code player} hosts the game. */
    void host(Player player) throws Exception {
        player.adapter().control.hostGame(MAP);
        members.clear();
        members.add(player);
    }

    /**
     * {@code joiner} joins the game, in the server's order: it joins the host, the host connects to it, and for
     * every other player already in the game the joiner offers and that player answers, the answerer being told
     * first. Returns once every one of those links is up on both ends.
     */
    void join(Player joiner) throws Exception {
        join(joiner, TIMEOUT);
    }

    /** Like {@link #join(Player)}, waiting up to {@code timeout} for each link, e.g. for an offer to be repeated. */
    void join(Player joiner, Duration timeout) throws Exception {
        joinAtOnce(List.of(joiner), timeout);
    }

    /**
     * The server tells everyone what {@link #join(Player)} does, but nothing waits for the links, e.g. because a
     * network is down and they cannot come up yet. {@code joiner} counts as in the game from now on.
     */
    void joinWithoutWaiting(Player joiner) throws Exception {
        Player host = members.getFirst();
        List<Player> others = members.stream()
                .filter(other -> other != host && other.id() != joiner.id())
                .toList();
        joiner.adapter().control.joinGame(host.login(), host.id());
        connectToPeer(host, joiner, true);
        for (Player other : others) {
            connectToPeer(other, joiner, false);
            connectToPeer(joiner, other, true);
        }
        members.add(joiner);
    }

    /**
     * {@code joiners} join the game in this order without waiting for each other, as when a lobby fills within
     * seconds: the server tells each one's adapter what {@link #join(Player)} does, counting the joiners before it
     * as already in the game, and only then waits for all of those links to come up.
     */
    void joinAtOnce(List<Player> joiners, Duration timeout) throws Exception {
        Player host = members.getFirst();
        Mark mark = mark();
        Map<Player, List<Player>> othersOf = new LinkedHashMap<>();
        List<Player> inGame = new ArrayList<>(members);

        for (Player joiner : joiners) {
            List<Player> others = inGame.stream()
                    .filter(other -> other != host && other.id() != joiner.id())
                    .toList();
            joiner.adapter().control.joinGame(host.login(), host.id());
            connectToPeer(host, joiner, true);
            for (Player other : others) {
                connectToPeer(other, joiner, false);
                connectToPeer(joiner, other, true);
            }
            othersOf.put(joiner, others);
            inGame.add(joiner);
        }

        for (Map.Entry<Player, List<Player>> entry : othersOf.entrySet()) {
            Player joiner = entry.getKey();
            awaitUp(host, joiner, mark, timeout);
            for (Player other : entry.getValue()) {
                awaitUp(other, joiner, mark, timeout);
            }
        }
        members.addAll(joiners);
    }

    /**
     * The server tells {@code a} and {@code b} to connect to each other again, which replaces their peers. The side
     * that offered before offers again; the answerer is told first, so its fresh peer is waiting when the offer
     * arrives. Returns once the link is up on both ends.
     */
    void reconnect(Player a, Player b) throws Exception {
        Player offerer = offers(a, b) ? a : b;
        Player answerer = offerer == a ? b : a;
        Mark mark = mark();
        connectToPeer(answerer, offerer, false);
        connectToPeer(offerer, answerer, true);
        awaitUp(a, b, mark);
    }

    /** Like {@link #reconnect(Player, Player)}, without waiting for the link, which may not be able to come up yet. */
    void reconnectWithoutWaiting(Player a, Player b) throws Exception {
        Player offerer = offers(a, b) ? a : b;
        Player answerer = offerer == a ? b : a;
        connectToPeer(answerer, offerer, false);
        connectToPeer(offerer, answerer, true);
    }

    /** The players in the game now, host first, in the order they joined. */
    List<Player> members() {
        return List.copyOf(members);
    }

    /**
     * {@code leaver} leaves: its client closes game and adapter, the server stops routing to it, and every remaining
     * client tells its adapter to disconnect from the leaver. Returns once each remaining adapter has dropped the leaver and its
     * game has answered with {@code Disconnected}.
     */
    void leave(Player leaver) throws Exception {
        drop(leaver);
        leaver.close();
        for (Player remaining : members) {
            // A link that is not up (e.g. still reconnecting after an outage) reports no loss when dropped.
            boolean wasUp = remaining.link(leaver).isUp();
            Mark mark = mark();
            remaining.adapter().control.disconnectFromPeer(leaver.id());
            if (wasUp) {
                remaining.link(leaver).awaitDown(mark);
            }
            // FA's lobby answers every DisconnectFromPeer with Disconnected and the id; the adapter forwards it.
            remaining.awaitFromGame(mark, new GpgNetMessage.Disconnected(leaver.id()));
            remaining.link(leaver).awaitGone();
        }
    }

    /** {@code player}'s machine dies: game and adapter are killed and nobody tells the others. */
    void crash(Player player) throws Exception {
        drop(player);
        player.crash();
    }

    /** Waits until each of {@code a}'s and {@code b}'s games has heard from the other. */
    void awaitTrafficBetween(Player a, Player b) throws Exception {
        a.awaitTrafficFrom(b);
        b.awaitTrafficFrom(a);
    }

    /** Waits until each of {@code a}'s and {@code b}'s games has heard more from the other than it had by now. */
    void awaitTrafficResumes(Player a, Player b) throws Exception {
        a.awaitMoreTrafficFrom(b);
        b.awaitMoreTrafficFrom(a);
    }

    /** Now, across every adapter of this lobby. */
    Mark mark() {
        Map<IceAdapterProcess, Integer> positions = new HashMap<>();
        for (Player player : started) {
            positions.put(player.adapter(), player.adapter().events.mark());
        }
        return new Mark(positions);
    }

    /** Closes every player, but not the coturn server, e.g. to check what the adapters left behind on it. */
    void closeAllPlayers() throws Exception {
        for (Player player : started) {
            resources.remove(player);
            player.close();
        }
        routing.clear();
        members.clear();
    }

    /** Whether {@code local} was told to offer to {@code remote}. */
    boolean offers(Player local, Player remote) {
        Integer offerer = offerers.get(pair(local, remote));
        if (offerer == null) {
            throw new IllegalStateException("The lobby never connected " + local.login() + " and " + remote.login());
        }
        return offerer == local.id();
    }

    /** Lost and late signalling messages between this lobby's adapters. */
    SignallingFaults signallingFaults() {
        return signallingFaults;
    }

    /** How this lobby's adapters reach each other. */
    Signalling signalling() {
        return signalling;
    }

    /**
     * Called by {@link Player.Builder#start()} as soon as the adapter runs: from now on it is closed after the test,
     * reachable for the others, and attached to signalling with {@code iceServers}.
     */
    void started(Player player, List<Map<String, Object>> iceServers) throws Exception {
        resources.addFirst(player);
        started.add(player);
        routing.put(player.id(), player);
        signalling.attach(player, iceServers);
    }

    Path logDirFor(String login) {
        int starts = startsPerLogin.merge(login, 1, Integer::sum);
        return logDir.resolve(starts == 1 ? login : login + "-" + starts);
    }

    private void connectToPeer(Player local, Player remote, boolean offer) throws Exception {
        if (offer) {
            offerers.put(pair(local, remote), local.id());
        }
        local.adapter().control.connectToPeer(remote.login(), remote.id(), offer);
    }

    private static void awaitUp(Player a, Player b, Mark mark) throws Exception {
        awaitUp(a, b, mark, TIMEOUT);
    }

    private static void awaitUp(Player a, Player b, Mark mark, Duration timeout) throws Exception {
        a.link(b).awaitUp(mark, timeout);
        b.link(a).awaitUp(mark, timeout);
    }

    /** The server forgets {@code player}: no more ICE messages to it, and it is no longer in the game. */
    private void drop(Player player) {
        routing.remove(player.id(), player);
        members.remove(player);
    }

    private static List<Integer> pair(Player a, Player b) {
        return a.id() < b.id() ? List.of(a.id(), b.id()) : List.of(b.id(), a.id());
    }
}

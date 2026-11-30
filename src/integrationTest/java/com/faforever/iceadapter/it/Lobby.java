package com.faforever.iceadapter.it;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/**
 * A custom game's lobby, with the test in the place of the lobby server and every player's FAF client: it starts
 * the players, routes their ICE messages, and makes the host/join/connect/disconnect calls in the order the
 * server and client make them.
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

    /** Where the server routes ICE messages, by player id: the running adapter of each player. */
    private final Map<Integer, Player> routing = new ConcurrentHashMap<>();

    /** The players in the game, host first, in the order they joined. */
    private final List<Player> members = new CopyOnWriteArrayList<>();

    /** For each pair of player ids, lower id first, the id of the one told to offer. */
    private final Map<List<Integer>, Integer> offerers = new ConcurrentHashMap<>();

    Lobby(int gameId) {
        this.gameId = gameId;
    }

    @Override
    public void beforeEach(ExtensionContext context) {
        logDir = IntegrationTestSupport.logDir(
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
        CoturnServer.requireAvailable();
        CoturnServer coturn = CoturnServer.start(logDir);
        resources.addFirst(coturn);
        return coturn;
    }

    /** {@code player} hosts the game. */
    void host(Player player) throws Exception {
        player.adapter().rpc.call("hostGame", MAP);
        members.clear();
        members.add(player);
    }

    /**
     * {@code joiner} joins the game, in the server's order: it joins the host, the host connects to it, and for
     * every other player already in the game the joiner offers and that player answers, the answerer being told
     * first. Returns once every one of those links is up on both ends.
     */
    void join(Player joiner) throws Exception {
        Player host = members.get(0);
        List<Player> others = members.subList(1, members.size()).stream()
                .filter(other -> other.id() != joiner.id())
                .toList();
        Mark mark = mark();

        joiner.adapter().rpc.call("joinGame", host.login(), host.id());
        connectToPeer(host, joiner, true);
        for (Player other : others) {
            connectToPeer(other, joiner, false);
            connectToPeer(joiner, other, true);
        }

        awaitUp(host, joiner, mark);
        for (Player other : others) {
            awaitUp(other, joiner, mark);
        }
        members.add(joiner);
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

    /**
     * {@code leaver} leaves: its client closes game and adapter, the server stops routing to it, and every remaining
     * client calls {@code disconnectFromPeer}. Returns once each remaining adapter has dropped the leaver and its
     * game has answered with {@code Disconnected}.
     */
    void leave(Player leaver) throws Exception {
        drop(leaver);
        leaver.close();
        for (Player remaining : members) {
            Mark mark = mark();
            remaining.adapter().rpc.call("disconnectFromPeer", leaver.id());
            remaining.link(leaver).awaitDown(mark);
            // FA's lobby answers every DisconnectFromPeer with Disconnected and the id; the adapter forwards it.
            remaining.awaitGpgNet(mark, "Disconnected", Integer.toString(leaver.id()));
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
            positions.put(player.adapter(), player.adapter().rpc.mark());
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

    /** Called by {@link Player.Builder#start()} as soon as the adapter runs. */
    void started(Player player) {
        resources.addFirst(player);
        started.add(player);
        routing.put(player.id(), player);
        relayIceMessages(player);
    }

    Path logDirFor(String login) {
        int starts = startsPerLogin.merge(login, 1, Integer::sum);
        return logDir.resolve(starts == 1 ? login : login + "-" + starts);
    }

    private void connectToPeer(Player local, Player remote, boolean offer) throws Exception {
        if (offer) {
            offerers.put(pair(local, remote), local.id());
        }
        local.adapter().rpc.call("connectToPeer", remote.login(), remote.id(), offer);
    }

    private static void awaitUp(Player a, Player b, Mark mark) throws Exception {
        a.link(b).awaitUp(mark);
        b.link(a).awaitUp(mark);
    }

    /** The server forgets {@code player}: no more ICE messages to it, and it is no longer in the game. */
    private void drop(Player player) {
        routing.remove(player.id(), player);
        members.remove(player);
    }

    /**
     * Forwards {@code from}'s ICE messages to whichever adapter currently runs for the addressed player. Messages for
     * a player with none, or whose adapter died, are dropped, as the server drops them for a player who left.
     */
    private void relayIceMessages(Player from) {
        IceAdapterProcess adapter = from.adapter();
        adapter.rpc.onNotification(n -> {
            if (!n.method().equals("onIceMsg")) {
                return;
            }
            // params: localPlayerId, remotePlayerId, msg
            int remotePlayerId = n.params().get(1).asInt();
            String msg = n.params().get(2).asText();
            adapter.relay("Relaying ICE message " + from.id() + " -> " + remotePlayerId, () -> {
                Player target = routing.get(remotePlayerId);
                if (target == null || !target.adapter().process.isAlive()) {
                    return null;
                }
                try {
                    return target.adapter().rpc.call("iceMsg", from.id(), msg);
                } catch (Exception e) {
                    if (!target.adapter().process.isAlive()) {
                        // Died while the message was on its way, which is what the drop above covers.
                        return null;
                    }
                    throw e;
                }
            });
        });
    }

    private static List<Integer> pair(Player a, Player b) {
        return a.id() < b.id() ? List.of(a.id(), b.id()) : List.of(b.id(), a.id());
    }
}

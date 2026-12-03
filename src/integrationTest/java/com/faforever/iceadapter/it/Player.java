package com.faforever.iceadapter.it;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;

/**
 * One player's machine: an adapter, started the way the FAF client starts it, and usually a mock game attached
 * to it. Created through {@link Lobby#player(String)}; the lobby closes it after the test.
 */
final class Player implements AutoCloseable {

    /** More than the 10 datagrams a game's progress line can lag behind, so some crossed after the call. */
    private static final int MORE_DATAGRAMS = 20;

    private final Lobby lobby;
    private final Builder options;
    private final Path logDir;
    private final IceAdapterProcess adapter;
    private MockGameProcess game;
    private int gameStarts;

    private Player(Lobby lobby, Builder options, Path logDir, IceAdapterProcess adapter) {
        this.lobby = lobby;
        this.options = options;
        this.logDir = logDir;
        this.adapter = adapter;
    }

    int id() {
        return options.id;
    }

    String login() {
        return options.login;
    }

    /** The adapter, for what this class does not cover: its process, ports, and the raw RPC protocol. */
    IceAdapterProcess adapter() {
        return adapter;
    }

    /** The game currently attached to the adapter; {@code null} for a player started without one. */
    MockGameProcess game() {
        return game;
    }

    /** What {@code this} player's adapter knows about its connection to {@code remote}. */
    Link link(Player remote) {
        return new Link(lobby, this, remote);
    }

    /** The adapter's status document. */
    JsonNode status() throws Exception {
        return adapter.control.status();
    }

    /** The {@code relays} block of the adapter's status: one entry per peer it has. */
    JsonNode relays() throws Exception {
        return status().path("relays");
    }

    /** Waits until this player's game has received at least 10 datagrams from {@code sender}. */
    void awaitTrafficFrom(Player sender) throws Exception {
        game.awaitTrafficFrom(sender.id(), 10, Lobby.TIMEOUT);
    }

    /** Waits until this player's game has received 20 more datagrams from {@code sender} than it had by now. */
    void awaitMoreTrafficFrom(Player sender) throws Exception {
        game.awaitMoreTrafficFrom(sender.id(), MORE_DATAGRAMS, Lobby.TIMEOUT);
    }

    /** Forward jumps in {@code sender}'s sequence numbers this player's game has seen, i.e. lost datagrams. */
    long gapsFrom(Player sender) throws Exception {
        return game.gapsFrom(sender.id());
    }

    /** Waits for the adapter to forward {@code expected} from the game after {@code since}. */
    void awaitFromGame(Mark since, GpgNetMessage expected) throws Exception {
        awaitFromGame(since, expected, Lobby.TIMEOUT);
    }

    /** Like {@link #awaitFromGame(Mark, GpgNetMessage)}, waiting up to {@code timeout}. */
    void awaitFromGame(Mark since, GpgNetMessage expected, Duration timeout) throws Exception {
        adapter.events.await(
                since.of(adapter),
                AdapterEvent.FromGame.class,
                fromGame -> fromGame.message().equals(expected),
                "GPGNet " + expected + " from the game",
                timeout);
    }

    /** Passes {@code message} to this player's game, as the client does for the lobby server. */
    void sendToGame(GpgNetMessage message) throws Exception {
        adapter.control.sendToGame(message);
    }

    /** Waits for the adapter to report its game as connected or disconnected after {@code since}. */
    void awaitGameConnection(Mark since, boolean connected) throws Exception {
        adapter.events.await(
                since.of(adapter),
                AdapterEvent.GameConnection.class,
                c -> c.connected() == connected,
                "game " + (connected ? "connected" : "disconnected"),
                Lobby.TIMEOUT);
    }

    /** Asserts that the adapter reported no lost peer connection after {@code since}. */
    void assertNoConnectionLostSince(Mark since) throws Exception {
        try {
            AdapterEvent.PeerConnected lost = adapter.events.await(
                    since.of(adapter),
                    AdapterEvent.PeerConnected.class,
                    event -> !event.connected(),
                    "lost connection",
                    Duration.ZERO);
            throw new AssertionError(login() + "'s adapter reported " + lost);
        } catch (TimeoutException expected) {
            // None, as it should be.
        }
    }

    /** Asserts that the adapter reported no lost connection to any of {@code remotes} after {@code since}. */
    void assertNoConnectionLostToSince(java.util.Collection<Player> remotes, Mark since) throws Exception {
        java.util.Set<Integer> ids = remotes.stream().map(Player::id).collect(java.util.stream.Collectors.toSet());
        try {
            AdapterEvent.PeerConnected lost = adapter.events.await(
                    since.of(adapter),
                    AdapterEvent.PeerConnected.class,
                    event -> !event.connected() && ids.contains(event.remoteId()),
                    "lost connection",
                    Duration.ZERO);
            throw new AssertionError(login() + "'s adapter reported " + lost);
        } catch (TimeoutException expected) {
            // None, as it should be.
        }
    }

    /** Waits for the adapter to log a line matching {@code regex}. */
    void awaitLog(String regex) throws Exception {
        adapter.process.awaitLine(regex, Lobby.TIMEOUT);
    }

    /** Kills the game without letting it shut down; the adapter keeps running. */
    void crashGame() throws InterruptedException {
        game.process.kill();
    }

    /**
     * Starts a game against this player's adapter, as the client does when the player launches it: for a player
     * started {@link Builder#withoutGame()}, or again after the game crashed. It uses the player's game options.
     */
    MockGameProcess startGame() throws Exception {
        game = MockGameProcess.start(adapter, logDir.resolve("game-" + ++gameStarts), options.launchAfter);
        return game;
    }

    /** Kills game and adapter without letting either shut down. */
    void crash() throws InterruptedException {
        if (game != null) {
            game.process.kill();
        }
        adapter.process.kill();
    }

    /** The options this player was started with, to start it again under the same identity. */
    Builder options() {
        return options;
    }

    @Override
    public void close() throws Exception {
        lobby.signalling().detach(this);
        try {
            if (game != null) {
                game.close();
            }
        } finally {
            adapter.close();
        }
    }

    /** How to start a player; {@link Lobby#player(String)} hands one out. */
    static final class Builder {

        private final Lobby lobby;
        private final int id;
        private final String login;
        private final List<String> adapterOptions = new ArrayList<>();
        private final List<Map<String, Object>> iceServers = new ArrayList<>();
        private boolean withGame = true;
        private Duration launchAfter;
        private NetworkLab.Site site;

        Builder(Lobby lobby, int id, String login) {
            this.lobby = lobby;
            this.id = id;
            this.login = login;
        }

        /** The same identity and options as {@code other}, to start a player again after it crashed. */
        Builder(Builder other) {
            this(other.lobby, other.id, other.login);
            adapterOptions.addAll(other.adapterOptions);
            iceServers.addAll(other.iceServers);
            withGame = other.withGame;
            launchAfter = other.launchAfter;
            site = other.site;
        }

        /** Runs adapter and game at {@code site} of the lobby's {@link NetworkLab} instead of on this machine. */
        Builder at(NetworkLab.Site site) {
            this.site = site;
            return this;
        }

        /** Hands {@code coturn} to the adapter as its ICE server, like the client does with FAF's. */
        Builder iceServer(CoturnServer coturn) throws Exception {
            iceServers.add(coturn.iceServer());
            return this;
        }

        /** Hands the adapter {@code entry} as one of its ICE servers, as the client passes it to {@code setIceServers}. */
        Builder iceServer(Map<String, Object> entry) {
            iceServers.add(entry);
            return this;
        }

        /** Only relayed candidates, through the ICE servers given: {@code --force-turn-relay}. */
        Builder relayOnly() {
            adapterOptions.add("--force-turn-relay");
            return this;
        }

        /** Only relayed candidates, through {@code coturn}: {@code --force-turn-relay}. */
        Builder relayOnlyThrough(CoturnServer coturn) throws Exception {
            adapterOptions.add("--force-turn-relay");
            return iceServer(coturn);
        }

        /** How often the offering side sends echo requests, and how long it waits for one before giving up. */
        Builder echo(Duration interval, Duration timeout) {
            adapterOptions.add("--echo-interval-ms=" + interval.toMillis());
            adapterOptions.add("--echo-timeout-ms=" + timeout.toMillis());
            return this;
        }

        /** Any other adapter command line option. */
        Builder adapterOption(String option) {
            adapterOptions.add(option);
            return this;
        }

        /**
         * The game launches its match {@code delay} after it was told to host or join, plays it for 10 s (or twice
         * the delay, if longer), reports the result and exits. Without this it stays in the lobby.
         */
        Builder launchAfter(Duration delay) {
            launchAfter = delay;
            return this;
        }

        /** Only the adapter, no game connected to it. */
        Builder withoutGame() {
            withGame = false;
            return this;
        }

        /**
         * Starts the adapter, attaches it to the lobby's signalling with the ICE servers and, unless {@link
         * #withoutGame()}, starts a game and waits until it is in the lobby.
         */
        Player start() throws Exception {
            Builder options = new Builder(this);
            Path logDir = lobby.logDirFor(login);
            IceAdapterProcess adapter =
                    IceAdapterProcess.start(id, login, lobby.gameId(), logDir, adapterOptions, site);
            Player player = new Player(lobby, options, logDir, adapter);
            lobby.started(player, List.copyOf(iceServers));
            if (withGame) {
                player.game = MockGameProcess.start(adapter, logDir, launchAfter);
                player.awaitFromGame(Mark.START, GpgNetMessage.GameState.LOBBY);
            }
            return player;
        }
    }
}

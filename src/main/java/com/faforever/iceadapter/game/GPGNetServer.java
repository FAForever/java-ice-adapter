package com.faforever.iceadapter.game;

import com.faforever.iceadapter.config.AdapterConfig;
import com.faforever.iceadapter.model.GameState;
import com.faforever.iceadapter.model.GpgnetMessage;
import com.faforever.iceadapter.model.LobbyInitMode;
import com.faforever.iceadapter.port.AdapterObservers;
import com.faforever.iceadapter.port.ClientEvents;
import com.faforever.iceadapter.port.GameConnection;
import com.faforever.iceadapter.port.GameConnectionListener;
import com.faforever.iceadapter.util.LockUtil;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.event.Level;

@Slf4j
public class GPGNetServer implements GameConnection, AutoCloseable {
    // What the game sends while the players set up the lobby: around a thousand lines a game, none of them about
    // connections, so at TRACE
    private static final Set<String> LOBBY_SETUP_COMMANDS =
            Set.of("GameOption", "PlayerOption", "AIOption", "ClearSlot", "GameMods");

    private final Lock lockSocket = new ReentrantLock();

    private AdapterConfig config;
    private ClientEvents clientEvents;
    private GameConnectionListener listener;
    private ServerSocket serverSocket;
    private volatile GPGNetClient currentClient;

    // Used by other services to get a callback on FA connecting
    private volatile CompletableFuture<GPGNetClient> clientFuture = new CompletableFuture<>();

    @Override
    public void send(GpgnetMessage message) {
        clientFuture.thenAccept(
                gpgNetClient -> gpgNetClient.getLobbyFuture().thenRun(() -> gpgNetClient.sendGpgnetMessage(message)));
    }

    @Setter(onMethod_ = @Override)
    private volatile LobbyInitMode lobbyInitMode = LobbyInitMode.NORMAL;

    @Override
    public LobbyInitMode getLobbyInitMode() {
        return lobbyInitMode;
    }

    public void init(
            AdapterConfig config, ClientEvents clientEvents, Executor executor, GameConnectionListener listener) {
        this.config = config;
        this.clientEvents = clientEvents;
        this.listener = listener;

        try {
            this.serverSocket = new ServerSocket(config.gpgnetPort());
            AdapterObservers.all().gpgnetStarted();
        } catch (IOException e) {
            log.error("Couldn't start GPGNetServer", e);
            listener.onServerFailed();
        }

        CompletableFuture.runAsync(this::acceptThread, executor);
        log.info("GPGNetServer started");
    }

    /**
     * Represents a client (a game instance) connected to this GPGNetServer
     */
    @Getter
    public class GPGNetClient {
        private volatile GameState gameState = GameState.NONE;

        private final Socket socket;
        private final Thread listenerThread;
        private volatile boolean stopping = false;
        private FaDataOutputStream gpgnetOut;
        private final Lock lockStream = new ReentrantLock();
        private final CompletableFuture<GPGNetClient> lobbyFuture = new CompletableFuture<>();

        private GPGNetClient(Socket socket) {
            this.socket = socket;

            try {
                gpgnetOut = new FaDataOutputStream(socket.getOutputStream());
            } catch (IOException e) {
                log.error("Could not open the GPGNet output stream to the game", e);
            }
            listenerThread = Thread.ofVirtual().unstarted(this::listenerThread);
        }

        /**
         * Starts reading messages from FA. Call only once this client is {@link GPGNetServer#currentClient}, so the
         * first message already finds it there.
         */
        private void start() {
            listenerThread.start();
        }

        /**
         * Process an incoming message from FA
         */
        private void processGpgnetMessage(String command, List<Object> args) {
            switch (command) {
                case "GameState" -> {
                    gameState = GameState.getByName((String) args.getFirst());
                    log.debug("New GameState: {}", gameState.getName());

                    if (gameState == GameState.IDLE) {
                        sendGpgnetMessage(new GpgnetMessage.CreateLobby(
                                lobbyInitMode.getId(), config.lobbyPort(), config.login(), config.id()));
                    } else if (gameState == GameState.LOBBY) {
                        lobbyFuture.complete(this);
                    }

                    // Under the lock that replacing the client takes: a replaced client's event, carrying the state
                    // of whichever client was current when it was captured, must not overtake its successor's events.
                    GameState reported = gameState;
                    LockUtil.executeWithLock(
                            lockSocket,
                            () -> AdapterObservers.all()
                                    .gameStateChanged(
                                            reported,
                                            GPGNetServer.this.getGameState().orElse(null)));
                }
                case "GameEnded" -> listener.onGameEnded();
                default -> {
                    // No need to log, as we are not processing all messages but just forward them via RPC
                }
            }

            log.atLevel(LOBBY_SETUP_COMMANDS.contains(command) ? Level.TRACE : Level.INFO)
                    .log(
                            "Received GPGNet message: {} {}",
                            command,
                            args.stream().map(Object::toString).collect(Collectors.joining(" ")));
            clientEvents.onGpgNetMessageReceived(command, args);
        }

        /**
         * Send a message to this FA instance via GPGNet
         */
        public void sendGpgnetMessage(GpgnetMessage message) {
            LockUtil.executeWithLock(lockStream, () -> {
                try {
                    gpgnetOut.writeMessage(message.header(), message.args().toArray());
                    log.info(
                            "Sent GPGNet message: {} {}",
                            message.header(),
                            message.args().stream().map(Object::toString).collect(Collectors.joining(" ")));
                } catch (IOException e) {
                    log.error("Error while communicating with FA (output), assuming shutdown", e);
                    GPGNetServer.this.onGpgnetConnectionLost(this);
                }
            });
        }

        /**
         * Listens for incoming messages from FA
         */
        private void listenerThread() {
            log.debug("Listening for GPG messages");
            try (var inputStream = socket.getInputStream();
                    var gpgnetIn = new FaDataInputStream(inputStream)) {
                while (!Thread.currentThread().isInterrupted() && currentClient == this && !stopping) {
                    String command = gpgnetIn.readString();
                    List<Object> args = gpgnetIn.readChunks();

                    processGpgnetMessage(command, args);
                }
            } catch (IOException e) {
                if (stopping) {
                    log.debug("GPGNet input closed after this client was closed", e);
                } else {
                    log.error("Error while communicating with FA (input), assuming shutdown", e);
                }
                GPGNetServer.this.onGpgnetConnectionLost(this);
            } catch (RuntimeException e) {
                // Without this the reader would end silently and leave FA connected but never read again.
                log.error("Unexpected error while processing a GPGNet message from FA, dropping the connection", e);
                GPGNetServer.this.onGpgnetConnectionLost(this);
            }
            log.debug("No longer listening for GPGNet messages from the game");
        }

        public void close() {
            stopping = true;
            this.listenerThread.interrupt();
            log.debug("Closing GPGNetClient");

            try {
                socket.close();
            } catch (IOException e) {
                log.error("Error while closing GPGNetClient socket", e);
            }
        }
    }

    /**
     * Closes all connections to the current client, removes this client.
     * To be called on encountering an error during the communication with the game instance
     * or on receiving an incoming connection request while still connected to a different instance.
     * THIS TRIGGERS A DISCONNECT FROM ALL PEERS AND AN ICE SHUTDOWN.
     *
     * @param client the client whose connection was lost. Nothing happens unless it is still the current one, so a
     *               replaced client's reader, ending because its socket was closed, does not drop its successor.
     */
    private void onGpgnetConnectionLost(GPGNetClient client) {
        LockUtil.executeWithLock(lockSocket, () -> {
            if (client == null || currentClient != client) {
                return;
            }
            log.info("GPGNet connection lost");
            client.close();
            currentClient = null;

            if (clientFuture.isDone()) {
                clientFuture = new CompletableFuture<>();
            }

            clientEvents.onConnectionStateChanged("Disconnected");

            listener.onGameConnectionLost();
            AdapterObservers.all().gpgnetConnectedDisconnected(false, null);
        });
    }

    /**
     * Listens for incoming connections from a game instance
     */
    private void acceptThread() {
        while (!Thread.currentThread().isInterrupted()) {
            log.info("Listening for incoming connections from game");
            try {
                // The socket declaration must not be moved into a try-with-resources block, as the socket must not be
                // closed. It is passed into the GPGNetClient.
                Socket socket = serverSocket.accept();

                LockUtil.executeWithLock(lockSocket, () -> {
                    if (currentClient != null) {
                        onGpgnetConnectionLost(currentClient);
                    }

                    GPGNetClient client = new GPGNetClient(socket);
                    currentClient = client;
                    log.info("GPGNetClient has connected");
                    clientEvents.onConnectionStateChanged("Connected");
                    clientFuture.complete(client);
                    AdapterObservers.all().gpgnetConnectedDisconnected(true, client.getGameState());

                    // Last, so everything above sees the client before its first message is processed.
                    client.start();
                });
            } catch (SocketException e) {
                if (serverSocket.isClosed()) {
                    log.debug("No longer listening for the game: the server is closed");
                } else {
                    log.error("Stopped listening for the game", e);
                }
                // TODO: Clarify
                // If we return here, why do we have the code in a while loop?
                // We could also not return and try to reconnect?
                return;
            } catch (IOException e) {
                log.error("Could not listen on socket", e);
            }
        }
    }

    /**
     * @return whether the game is connected via GPGNET
     */
    @Override
    public boolean isConnected() {
        return currentClient != null;
    }

    @Override
    public String getGameStateString() {
        return getGameState().map(GameState::getName).orElse("");
    }

    @Override
    public Optional<GameState> getGameState() {
        return Optional.ofNullable(currentClient).map(GPGNetClient::getGameState);
    }

    /**
     * Stops the GPGNetServer and thereby the connection to a currently connected client
     */
    public void close() {
        if (currentClient != null) {
            currentClient.close();
            currentClient = null;
            clientFuture = new CompletableFuture<>();
        }

        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException e) {
                log.error("Could not close gpgnet server socket", e);
            }
        }
        log.info("GPGNetServer stopped");
    }
}

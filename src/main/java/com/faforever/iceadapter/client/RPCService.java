package com.faforever.iceadapter.client;

import com.faforever.iceadapter.config.AdapterConfig;
import com.faforever.iceadapter.ice4j.IceServerRegistry;
import com.faforever.iceadapter.model.CandidatesMessage;
import com.faforever.iceadapter.model.GameState;
import com.faforever.iceadapter.port.AdapterObservers;
import com.faforever.iceadapter.port.ClientEvents;
import com.faforever.iceadapter.port.FafRpcCallbacks;
import com.faforever.iceadapter.port.GameConnection;
import com.faforever.iceadapter.util.ProcessUptime;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.extern.slf4j.Slf4j;

/**
 * Handles communication between client and adapter: opens a server for the client to connect to, and serves the one
 * client that does.
 */
@Slf4j
public class RPCService implements ClientEvents, AutoCloseable {

    private static final ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());

    /** Warns after this long without a client: the FAF client itself gives up after about 12 s. */
    static final int NO_CLIENT_WARNING_SECONDS = 15;

    private final CompletableFuture<JsonRpcConnection> client = new CompletableFuture<>();
    private final AtomicBoolean loggedWaitForClient = new AtomicBoolean();
    private ServerSocket serverSocket;
    private long openedNanos;

    /** Opens the server for the client; false if the port could not be opened, so no client can ever connect. */
    public boolean init(
            AdapterConfig config,
            GameConnection gameConnection,
            IceServerRegistry iceServers,
            FafRpcCallbacks callbacks) {
        int port = config.rpcPort();
        log.info("Creating RPC server on port {}", port);

        RPCHandler rpcHandler = new RPCHandler(config, callbacks, gameConnection, iceServers);
        try {
            serverSocket = new ServerSocket(port);
        } catch (IOException e) {
            log.error("Could not open the RPC server on port {}", port, e);
            // Notifications then fail fast instead of waiting for a client that cannot connect.
            client.completeExceptionally(e);
            return false;
        }
        openedNanos = System.nanoTime();
        AdapterObservers.all().rpcStarted(client.thenApply(connection -> String.valueOf(connection.remoteAddress())));
        CompletableFuture.delayedExecutor(NO_CLIENT_WARNING_SECONDS, TimeUnit.SECONDS)
                .execute(() -> warnIfNoClient(port));
        Thread.ofPlatform()
                .name("json-rpc-accept")
                .start(() -> acceptClient(rpcHandler, () -> onClientLost(gameConnection, callbacks)));
        return true;
    }

    /** Waits for the client and serves it. Only one client is ever served: when it goes, the adapter goes. */
    private void acceptClient(RPCHandler rpcHandler, Runnable onClientLost) {
        try (ServerSocket server = serverSocket) {
            Socket socket = server.accept();
            log.info(
                    "RPC client connected from {}, {} ms after the RPC server opened",
                    socket.getRemoteSocketAddress(),
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - openedNanos));
            JsonRpcConnection connection =
                    new JsonRpcConnection(socket, objectMapper, rpcHandler::handle, onClientLost);
            connection.start();
            client.complete(connection);
        } catch (IOException e) {
            if (!serverSocket.isClosed()) {
                log.error("RPC server failed while waiting for the client", e);
            }
            client.completeExceptionally(e);
        }
    }

    private void warnIfNoClient(int port) {
        if (!client.isDone()) {
            log.warn(
                    "No RPC client has connected to port {} in the {} s since the server opened. The FAF client may"
                            + " have given up before it opened; the process started {} ms ago",
                    port,
                    NO_CLIENT_WARNING_SECONDS,
                    ProcessUptime.millis());
        }
    }

    private void onClientLost(GameConnection gameConnection, FafRpcCallbacks callbacks) {
        GameState gameState = gameConnection.getGameState().orElse(null);
        if (gameState == GameState.LAUNCHING) {
            // The connection drops the notifications from here on.
            log.warn("Lost the connection to the FAF client while the game runs, so the adapter keeps running");
            AdapterObservers.all().clientLostWhileGameLaunches();
        } else {
            log.info(
                    "Lost the connection to the FAF client (game state {}), stopping the adapter",
                    gameState == null ? "none" : gameState.getName());
            callbacks.close();
        }
    }

    @Override
    public void onConnectionStateChanged(String newState) {
        notifyClient("onConnectionStateChanged", Arrays.asList(newState));
    }

    @Override
    public void onGpgNetMessageReceived(String header, List<Object> chunks) {
        notifyClient("onGpgNetMessageReceived", Arrays.asList(header, chunks));
    }

    @Override
    public void onIceMsg(CandidatesMessage candidatesMessage) {
        try {
            notifyClient(
                    "onIceMsg",
                    Arrays.asList(
                            candidatesMessage.srcId(),
                            candidatesMessage.destId(),
                            objectMapper.writeValueAsString(candidatesMessage)));
        } catch (JsonProcessingException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public void onIceConnectionStateChanged(long localPlayerId, long remotePlayerId, String state) {
        notifyClient("onIceConnectionStateChanged", Arrays.asList(localPlayerId, remotePlayerId, state));
    }

    @Override
    public void onConnected(long localPlayerId, long remotePlayerId, boolean connected) {
        notifyClient("onConnected", Arrays.asList(localPlayerId, remotePlayerId, connected));
    }

    /** Sends a notification to the client, waiting for it to connect first; dropped once it is gone. */
    private void notifyClient(String method, List<?> params) {
        if (!client.isDone() && loggedWaitForClient.compareAndSet(false, true)) {
            log.warn(
                    "{} waits for the RPC client to connect, and so do the messages after it. The game and the client"
                            + " cannot talk until it does",
                    method);
        }
        try {
            client.get().notify(method, params);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException e) {
            log.warn("No RPC client to send {} to", method, e.getCause());
        }
    }

    @Override
    public void close() {
        try {
            if (serverSocket != null) {
                serverSocket.close();
            }
        } catch (IOException e) {
            log.warn("Could not close the RPC server", e);
        }
        client.thenAccept(JsonRpcConnection::close);
    }
}

package com.faforever.iceadapter.rpc;

import static com.faforever.iceadapter.debug.Debug.debug;

import com.faforever.iceadapter.FafRpcCallbacks;
import com.faforever.iceadapter.debug.Debug;
import com.faforever.iceadapter.debug.InfoWindow;
import com.faforever.iceadapter.gpgnet.GPGNetServer;
import com.faforever.iceadapter.gpgnet.GameState;
import com.faforever.iceadapter.ice.CandidatesMessage;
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
import lombok.extern.slf4j.Slf4j;

/**
 * Handles communication between client and adapter: opens a server for the client to connect to, and serves the one
 * client that does.
 */
@Slf4j
public class RPCService implements AutoCloseable {

    private static final ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
    private static volatile boolean skipRPCMessages = false;

    private final CompletableFuture<JsonRpcConnection> client = new CompletableFuture<>();
    private ServerSocket serverSocket;

    public void init(int port, GPGNetServer gpgNetServer, FafRpcCallbacks callbacks) {
        Debug.RPC_PORT = port;
        log.info("Creating RPC server on port {}", port);

        RPCHandler rpcHandler = new RPCHandler(port, callbacks, gpgNetServer);
        try {
            serverSocket = new ServerSocket(port);
        } catch (IOException e) {
            log.error("Could not open the RPC server on port {}", port, e);
            // Notifications then fail fast instead of waiting for a client that cannot connect.
            client.completeExceptionally(e);
            return;
        }
        debug().rpcStarted(client);
        Thread.ofPlatform()
                .name("json-rpc-accept")
                .start(() -> acceptClient(rpcHandler, () -> onClientLost(gpgNetServer, callbacks)));
    }

    /** Waits for the client and serves it. Only one client is ever served: when it goes, the adapter goes. */
    private void acceptClient(RPCHandler rpcHandler, Runnable onClientLost) {
        try (ServerSocket server = serverSocket) {
            Socket socket = server.accept();
            log.info("RPC client connected from {}", socket.getRemoteSocketAddress());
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

    private void onClientLost(GPGNetServer gpgNetServer, FafRpcCallbacks callbacks) {
        GameState gameState = gpgNetServer.getGameState().orElse(null);
        if (gameState == GameState.LAUNCHING) {
            skipRPCMessages = true;
            log.warn("Lost connection to the RPC client. GameState: LAUNCHING, NOT STOPPING!");
            if (InfoWindow.INSTANCE == null) {
                Debug.ENABLE_INFO_WINDOW = true;
                Debug.init();
            }
            InfoWindow.INSTANCE.show();
        } else {
            log.info(
                    "Lost connection to the RPC client. GameState: {}, Stopping adapter...",
                    gameState == null ? "none" : gameState.getName());
            callbacks.close();
        }
    }

    public void onConnectionStateChanged(String newState) {
        notifyClient("onConnectionStateChanged", Arrays.asList(newState));
    }

    public void onGpgNetMessageReceived(String header, List<Object> chunks) {
        notifyClient("onGpgNetMessageReceived", Arrays.asList(header, chunks));
    }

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

    public void onIceConnectionStateChanged(long localPlayerId, long remotePlayerId, String state) {
        notifyClient("onIceConnectionStateChanged", Arrays.asList(localPlayerId, remotePlayerId, state));
    }

    public void onConnected(long localPlayerId, long remotePlayerId, boolean connected) {
        notifyClient("onConnected", Arrays.asList(localPlayerId, remotePlayerId, connected));
    }

    /** Sends a notification to the client, waiting for it to connect first. */
    private void notifyClient(String method, List<?> params) {
        if (skipRPCMessages) {
            return;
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

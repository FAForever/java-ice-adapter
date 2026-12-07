package com.faforever.iceadapter.client;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketAddress;
import java.util.List;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;

/**
 * The JSON-RPC 2.0 connection to the FAF client. It knows nothing about the methods: every incoming request and
 * notification goes to one {@link Handler}, and the adapter only ever sends notifications, so there are no pending
 * requests to track. Outgoing messages are one JSON object per line; incoming ones may be framed any way.
 */
@Slf4j
public final class JsonRpcConnection implements AutoCloseable {

    /** Handles a request or notification from the client; the result is discarded for a notification. */
    @FunctionalInterface
    public interface Handler {
        JsonNode handle(String method, JsonNode params) throws Exception;
    }

    /** Thrown by a {@link Handler} for a method it does not know. */
    public static final class MethodNotFoundException extends RuntimeException {
        public MethodNotFoundException(String method) {
            super(method);
        }
    }

    private static final int PARSE_ERROR = -32700;
    private static final int METHOD_NOT_FOUND = -32601;
    private static final int INTERNAL_ERROR = -32603;

    private final Socket socket;
    private final OutputStream out;
    private final ObjectMapper objectMapper;
    private final Handler handler;
    private final Runnable onClosed;
    private volatile boolean closed;

    /**
     * @param onClosed runs once when the client closes the connection or it breaks, however it ends: a clean EOF as
     *     well as a reset. Not when this side {@link #close() closes} it.
     */
    JsonRpcConnection(Socket socket, ObjectMapper objectMapper, Handler handler, Runnable onClosed) throws IOException {
        this.socket = socket;
        this.out = socket.getOutputStream();
        this.objectMapper = objectMapper;
        this.handler = handler;
        this.onClosed = onClosed;
    }

    /** Starts reading from the client. */
    void start() {
        Thread.ofPlatform().name("json-rpc-reader").start(this::readLoop);
    }

    public SocketAddress remoteAddress() {
        return socket.getRemoteSocketAddress();
    }

    /**
     * Sends a notification, or drops it once the connection is closed: the adapter may run on without its client (a
     * launched game), with nobody left to tell. A write that fails before the reader noticed is only logged.
     */
    public void notify(String method, List<?> params) {
        if (closed) {
            log.debug("RPC connection closed, dropping {}", method);
            return;
        }
        ObjectNode notification =
                objectMapper.createObjectNode().put("jsonrpc", "2.0").put("method", method);
        notification.set("params", objectMapper.valueToTree(params));
        write(notification);
    }

    @Override
    public void close() {
        closed = true;
        try {
            socket.close();
        } catch (IOException e) {
            log.warn("Could not close the RPC connection", e);
        }
    }

    private void readLoop() {
        // The parser must not close the socket's stream, which closes the socket: a parse error is still to be
        // answered on it. close() in the finally closes the socket.
        try (JsonParser parser =
                objectMapper.createParser(socket.getInputStream()).disable(JsonParser.Feature.AUTO_CLOSE_SOURCE)) {
            while (parser.nextToken() != null) {
                JsonNode message = parser.readValueAsTree();
                if (message.has("method")) {
                    handleCall(message);
                } else {
                    log.debug("Ignoring RPC message that is not a request: {}", message);
                }
            }
            log.info("RPC client closed the connection");
        } catch (JsonProcessingException e) {
            // A streaming parser cannot find the next message after malformed input, so answer as JSON-RPC asks,
            // with no id since none could be read, and end the connection like any other the client broke.
            log.error("RPC client sent malformed JSON, closing the connection: {}", JsonErrors.describe(e));
            write(errorResponse(NullNode.instance, PARSE_ERROR, "Parse error: " + e.getOriginalMessage()));
        } catch (IOException e) {
            if (!closed) {
                log.info("RPC connection lost ({})", e.getMessage());
            }
        } finally {
            // Not closed yet means the client ended it, not this side.
            if (!closed) {
                close();
                onClosed.run();
            }
        }
    }

    private void handleCall(JsonNode message) {
        String method = message.get("method").asText();
        JsonNode id = message.get("id");
        try {
            JsonNode result = handler.handle(method, message.path("params"));
            if (id != null) {
                ObjectNode response = objectMapper.createObjectNode().put("jsonrpc", "2.0");
                response.set("id", id);
                response.set("result", result);
                write(response);
            }
        } catch (MethodNotFoundException e) {
            log.warn("Unknown RPC method {} (id {})", method, id);
            respondWithError(id, METHOD_NOT_FOUND, "Method not found: " + method);
        } catch (Exception e) {
            // Without the params: those of iceMsg hold ICE passwords and addresses, those of setIceServers credentials.
            // A Jackson error quotes them, so it is logged without its message and stack trace.
            Optional<JsonProcessingException> jsonError = JsonErrors.find(e);
            if (jsonError.isPresent()) {
                log.error("RPC call {} (id {}) failed: {}", method, id, JsonErrors.describe(jsonError.get()));
            } else {
                log.error("RPC call {} (id {}) failed", method, id, e);
            }
            respondWithError(id, INTERNAL_ERROR, "Internal error: " + e);
        }
    }

    /** Answers a failed request; a failed notification has no id and gets no answer. */
    private void respondWithError(JsonNode id, int code, String errorMessage) {
        if (id != null) {
            write(errorResponse(id, code, errorMessage));
        }
    }

    private ObjectNode errorResponse(JsonNode id, int code, String errorMessage) {
        ObjectNode response = objectMapper.createObjectNode().put("jsonrpc", "2.0");
        response.set("id", id);
        response.putObject("error").put("code", code).put("message", errorMessage);
        return response;
    }

    private void write(JsonNode message) {
        try {
            byte[] bytes = objectMapper.writeValueAsBytes(message);
            synchronized (out) {
                out.write(bytes);
                out.write('\n');
                out.flush();
            }
        } catch (IOException e) {
            log.warn("Could not send RPC message {}", message.path("method").asText("response"), e);
        }
    }
}

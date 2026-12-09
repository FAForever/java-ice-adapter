package com.faforever.iceadapter.it;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MappingIterator;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The client side of the adapter's JSON-RPC interface, at the wire level. Scenario code goes through {@link
 * AdapterControl} and {@link AdapterEvents}; only tests of the RPC protocol itself use this directly.
 */
final class RpcClient implements AutoCloseable {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Duration CALL_TIMEOUT = Duration.ofSeconds(10);

    private final Socket socket;
    private final OutputStream out;
    private final AtomicLong ids = new AtomicLong();
    private final Map<Long, CompletableFuture<JsonNode>> pending = new ConcurrentHashMap<>();
    private final Consumer<Notification> notifications;

    /** Says what to look at when a call goes unanswered, such as a thread dump of the adapter; empty by default. */
    private volatile Supplier<String> onUnanswered = () -> "";

    /** The first response that answers no pending call, such as a parse error, whose id is null. */
    private final CompletableFuture<JsonNode> unmatchedResponses = new CompletableFuture<>();

    record Notification(String method, JsonNode params) {}

    private RpcClient(Socket socket, Consumer<Notification> notifications) throws IOException {
        this.socket = socket;
        this.out = socket.getOutputStream();
        this.notifications = notifications;
        Thread.ofPlatform().daemon().name("rpc-reader-" + socket.getPort()).start(this::readLoop);
    }

    /**
     * Connects to the adapter's RPC port, retrying while the adapter is still starting up. Every notification goes
     * to {@code notifications}, from the first one on, on the reader thread.
     */
    static RpcClient connect(int port, Duration timeout, Consumer<Notification> notifications)
            throws IOException, InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (true) {
            Socket socket = new Socket();
            try {
                socket.connect(new InetSocketAddress("127.0.0.1", port), 1000);
                return new RpcClient(socket, notifications);
            } catch (IOException e) {
                socket.close();
                if (System.nanoTime() > deadline) {
                    throw new IOException("Adapter JSON-RPC port " + port + " not reachable within " + timeout, e);
                }
                Thread.sleep(200);
            }
        }
    }

    /** Runs {@code clue} when a call times out and adds what it returns to the timeout's message. */
    void onUnanswered(Supplier<String> clue) {
        this.onUnanswered = clue;
    }

    JsonNode call(String method, Object... params) throws Exception {
        long id = ids.incrementAndGet();
        CompletableFuture<JsonNode> response = new CompletableFuture<>();
        pending.put(id, response);
        writeRequest(id, method, params);

        try {
            JsonNode reply = response.get(CALL_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            if (reply.hasNonNull("error")) {
                throw new IllegalStateException(method + " failed: " + reply.get("error"));
            }
            return reply.get("result");
        } catch (TimeoutException e) {
            String clue = onUnanswered.get();
            throw new TimeoutException(
                    method + " got no response within " + CALL_TIMEOUT + (clue.isEmpty() ? "" : "; " + clue));
        } finally {
            pending.remove(id);
        }
    }

    /**
     * Sends a request without waiting for its response, for a call such as {@code quit} that the adapter may not
     * live to answer.
     */
    void send(String method, Object... params) throws IOException {
        writeRequest(ids.incrementAndGet(), method, params);
    }

    /** Writes {@code text} as it is, e.g. malformed JSON. */
    void sendRaw(String text) throws IOException {
        synchronized (out) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
    }

    /** Waits for the first response that answers no pending call, such as a parse error. */
    JsonNode awaitUnmatchedResponse(Duration timeout) throws Exception {
        return unmatchedResponses.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
    }

    private void writeRequest(long id, String method, Object[] params) throws IOException {
        ObjectNode request = MAPPER.createObjectNode();
        request.put("jsonrpc", "2.0");
        request.put("id", id);
        request.put("method", method);
        request.set("params", MAPPER.valueToTree(params));
        synchronized (out) {
            out.write((MAPPER.writeValueAsString(request) + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
    }

    /** Calls {@code status}, which the adapter returns as a JSON document inside a string. */
    JsonNode status() throws Exception {
        JsonNode result = call("status");
        // The jar answers with the status as a JSON string, juice-ice-adapter with the object itself.
        return result.isTextual() ? MAPPER.readTree(result.asText()) : result;
    }

    private void readLoop() {
        try (MappingIterator<JsonNode> messages =
                MAPPER.readerFor(JsonNode.class).readValues(socket.getInputStream())) {
            while (messages.hasNextValue()) {
                JsonNode message = messages.nextValue();
                if (message.has("method")) {
                    notifications.accept(new Notification(message.get("method").asText(), message.get("params")));
                } else if (message.has("id")) {
                    CompletableFuture<JsonNode> response = message.get("id").isNull()
                            ? null
                            : pending.get(message.get("id").asLong());
                    if (response != null) {
                        response.complete(message);
                    } else {
                        unmatchedResponses.complete(message);
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            // The adapter went away; pending calls time out and name the method.
        }
    }

    /** Closes with a TCP reset rather than a FIN, as when the client's connection breaks. */
    void abort() throws IOException {
        socket.setSoLinger(true, 0);
        socket.close();
    }

    @Override
    public void close() throws IOException {
        socket.close();
    }
}

package com.faforever.iceadapter.ice4j;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import lombok.extern.slf4j.Slf4j;
import org.ice4j.Transport;
import org.ice4j.TransportAddress;

/**
 * An ICE server: its STUN and TURN addresses, the TURN credentials, and the round trip to its TURN host. Built from
 * the client's data with {@link #fromClient}, which also starts measuring that round trip.
 *
 * @param roundTripTime the round trip to the host of the first TURN address in milliseconds, empty if unknown (no TURN
 *     address, the ping failed or is disabled)
 */
@Slf4j
public record IceServer(
        List<TransportAddress> stunAddresses,
        List<TransportAddress> turnAddresses,
        String turnUsername,
        String turnCredential,
        CompletableFuture<OptionalDouble> roundTripTime) {

    /**
     * How long gathering waits for the latency ping at most. Where ICMP is blocked, {@code ping} only returns after its
     * own timeout (4 s per echo on Windows), and gathering must not wait for that.
     */
    public static final Duration LATENCY_WAIT = Duration.ofSeconds(1);

    private static final String STUN = "stun";
    private static final String TURN = "turn";
    private static final int DEFAULT_PORT = 3478;

    public IceServer {
        stunAddresses = List.copyOf(stunAddresses);
        turnAddresses = List.copyOf(turnAddresses);
        Objects.requireNonNull(turnUsername, "turnUsername");
        Objects.requireNonNull(turnCredential, "turnCredential");
        Objects.requireNonNull(roundTripTime, "roundTripTime");
    }

    /** A STUN server without TURN, such as the public ones the adapter always adds. */
    static IceServer stunOnly(TransportAddress address) {
        return new IceServer(
                List.of(address), List.of(), "", "", CompletableFuture.completedFuture(OptionalDouble.empty()));
    }

    /**
     * An ICE server as the client hands it over ({@code setIceServers}): {@code urls} (a list or a single string),
     * {@code username} and {@code credential}. URLs need the {@code scheme://host:port} form, which
     * {@link java.net.URI} can read; ICE-Breaker normalizes them to it. Starts measuring the round trip to the host of
     * the first TURN URL with {@code latencyProbe}.
     */
    static IceServer fromClient(Map<String, Object> data, LatencyProbe latencyProbe) {
        List<TransportAddress> stunAddresses = new ArrayList<>();
        List<TransportAddress> turnAddresses = new ArrayList<>();
        String turnHost = null;
        for (String url : urls(data.get("urls"))) {
            URI uri;
            try {
                uri = new URI(url);
            } catch (URISyntaxException | NullPointerException e) {
                log.warn("Invalid ICE server URI: {}", url);
                continue;
            }
            if (uri.getHost() == null) {
                // E.g. "turn:host:3478" without the "//": URI reads it as opaque, without a host.
                log.warn("ICE server URI without a host: {}", url);
                continue;
            }
            String scheme = String.valueOf(uri.getScheme());
            if (!scheme.equals(STUN) && !scheme.equals(TURN)) {
                log.warn("Invalid ICE server protocol: {}", uri);
                continue;
            }
            Transport transport;
            try {
                transport = transport(uri);
            } catch (IllegalArgumentException e) {
                log.warn("Invalid transport in ICE server URI: {}", url);
                continue;
            }
            TransportAddress address =
                    new TransportAddress(uri.getHost(), uri.getPort() == -1 ? DEFAULT_PORT : uri.getPort(), transport);
            if (scheme.equals(STUN)) {
                stunAddresses.add(address);
            } else {
                turnAddresses.add(address);
                if (turnHost == null) {
                    turnHost = uri.getHost();
                }
            }
        }
        CompletableFuture<OptionalDouble> roundTripTime = turnHost == null
                ? CompletableFuture.completedFuture(OptionalDouble.empty())
                : latencyProbe.roundTrip(turnHost);
        return new IceServer(
                stunAddresses,
                turnAddresses,
                Objects.requireNonNullElse((String) data.get("username"), ""),
                Objects.requireNonNullElse((String) data.get("credential"), ""),
                roundTripTime);
    }

    @SuppressWarnings("unchecked")
    private static List<String> urls(Object urls) {
        return switch (urls) {
            case List<?> list -> (List<String>) list;
            case String url -> List.of(url);
            case null, default -> List.of();
        };
    }

    private static Transport transport(URI uri) {
        return Optional.ofNullable(uri.getQuery()).stream()
                .flatMap(query -> Arrays.stream(query.split("&")))
                .map(param -> param.split("="))
                .filter(param -> param.length == 2)
                .filter(param -> param[0].equals("transport"))
                .map(param -> param[1])
                .map(Transport::parse)
                .findFirst()
                .orElse(Transport.UDP);
    }

    /**
     * Whether the measured round trip is below the given latency, waiting for the ping until {@code deadline} at most.
     * An unmeasured, failed or not yet answered ping counts as acceptable. A ping still running is left running, so
     * later checks use its result once it arrives.
     */
    public boolean hasAcceptableLatency(double acceptableLatencyMs, Instant deadline) {
        OptionalDouble rtt;
        try {
            long remainingMillis =
                    Math.max(0, Duration.between(Instant.now(), deadline).toMillis());
            rtt = roundTripTime.get(remainingMillis, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            // Not answered yet means unknown, not slow: ICMP may be blocked (the ping then fails, and a failed ping
            // counts as acceptable), or ping itself started slowly; only an RTT above the wait is misjudged, and only
            // until the ping finishes. Calling the server acceptable costs at most an extra, slow relay candidate;
            // calling it unacceptable could drop the closest TURN server because its ICMP is filtered. With no TURN
            // server acceptable, all are used anyway (TurnServerSelection).
            return true;
        } catch (ExecutionException e) {
            // A failed ping says nothing about the server's latency.
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return true;
        }
        return rtt.isEmpty() || rtt.getAsDouble() < acceptableLatencyMs;
    }
}

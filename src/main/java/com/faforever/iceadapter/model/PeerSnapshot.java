package com.faforever.iceadapter.model;

import org.ice4j.ice.CandidateType;

/**
 * What the diagnostics (debug window, telemetry, {@code status}) show about a peer, taken at one moment. They read this
 * instead of reaching into the peer and ice4j.
 *
 * @param localPort the local port the game sends this peer's data to, -1 once the peer is closed
 * @param localCandidateType the selected pair's local candidate type, null while no pair is selected
 * @param remoteCandidateType the selected pair's remote candidate type, null while no pair is selected
 * @param localAddress the selected pair's local address, null while no pair is selected
 * @param remoteAddress the selected pair's remote address, null while no pair is selected
 * @param averageRttMillis the smoothed round trip of the echoes, 0 until one came back
 * @param lastEchoAnswerAtMillis when the last echo came back (epoch millis), or when the checks started
 * @param echoesReceived how many echoes came back, including invalid ones
 * @param invalidEchoesReceived how many of them had the wrong length
 */
public record PeerSnapshot(
        int remoteId,
        String remoteLogin,
        boolean localOffer,
        int localPort,
        IceState iceState,
        boolean connected,
        CandidateType localCandidateType,
        CandidateType remoteCandidateType,
        String localAddress,
        String remoteAddress,
        float averageRttMillis,
        long lastEchoAnswerAtMillis,
        long echoesReceived,
        long invalidEchoesReceived) {}

package com.faforever.iceadapter.diagnostics.telemetry;

import java.util.UUID;

public record DisconnectFromPeer(UUID messageId, int peerPlayerId) implements OutgoingMessageV1 {}

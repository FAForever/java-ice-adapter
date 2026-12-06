package com.faforever.iceadapter.diagnostics.telemetry;

import java.util.UUID;

public record RegisterAsPeer(UUID messageId, String adapterVersion, String userName) implements OutgoingMessageV1 {}

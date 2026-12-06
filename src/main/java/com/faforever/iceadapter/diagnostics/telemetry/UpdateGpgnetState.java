package com.faforever.iceadapter.diagnostics.telemetry;

import java.util.UUID;

public record UpdateGpgnetState(UUID messageId, String newState) implements OutgoingMessageV1 {}

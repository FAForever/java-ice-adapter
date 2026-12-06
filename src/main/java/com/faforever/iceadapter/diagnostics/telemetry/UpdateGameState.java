package com.faforever.iceadapter.diagnostics.telemetry;

import com.faforever.iceadapter.model.GameState;
import java.util.UUID;

public record UpdateGameState(UUID messageId, GameState newState) implements OutgoingMessageV1 {}

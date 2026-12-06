package com.faforever.iceadapter.diagnostics.telemetry;

import com.faforever.iceadapter.model.CoturnServer;
import java.util.Collection;
import java.util.UUID;

public record UpdateCoturnList(UUID messageId, String connectedHost, Collection<CoturnServer> knownServers)
        implements OutgoingMessageV1 {}

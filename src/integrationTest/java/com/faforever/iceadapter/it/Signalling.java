package com.faforever.iceadapter.it;

import java.util.List;
import java.util.Map;

/**
 * How the adapters of a {@link Lobby} reach each other to set up their peers, and where they get their ICE servers
 * from: today the lobby server through each FAF client ({@link RpcRelaySignalling}), with faf-pioneer's model the
 * icebreaker's REST and SSE API.
 *
 * <p>The lobby decides who can be reached; an implementation asks it for the current adapter of a player and
 * drops what is addressed to a player who has none.
 */
interface Signalling {

    /** Hands {@code player}'s adapter its ICE servers and starts carrying its signalling messages. */
    void attach(Player player, List<Map<String, Object>> iceServers) throws Exception;

    /** Stops carrying {@code player}'s messages, as when its adapter is closed. */
    void detach(Player player);

    /** Messages from {@code player} that could not be delivered, so a test that then times out can say why. */
    List<Exception> failuresFrom(Player player);
}

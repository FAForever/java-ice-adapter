package com.faforever.iceadapter.port;

import com.faforever.iceadapter.model.GameState;
import com.faforever.iceadapter.model.GpgnetMessage;
import com.faforever.iceadapter.model.LobbyInitMode;
import java.util.Optional;

/** The adapter's connection to the game (ForgedAlliance.exe, over GPGNet). */
public interface GameConnection {

    /** Sends {@code message} once a game is connected and in its lobby. */
    void send(GpgnetMessage message);

    /** Whether a game is connected. */
    boolean isConnected();

    /** The connected game's state, empty while no game is connected. */
    Optional<GameState> getGameState();

    /** The connected game's state by name, empty while no game is connected. */
    String getGameStateString();

    /** How the game opens its lobby, sent with {@code CreateLobby}. */
    LobbyInitMode getLobbyInitMode();

    void setLobbyInitMode(LobbyInitMode lobbyInitMode);
}

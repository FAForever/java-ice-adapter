package com.faforever.iceadapter.gpgnet;

/** What {@link GPGNetServer} tells the adapter about the game it serves. */
public interface GameConnectionListener {

    /** The game disconnected or was replaced by another one: its session is over. */
    void onGameConnectionLost();

    /** The game reported that the match has ended. */
    void onGameEnded();

    /** The GPGNet server could not be opened, so no game can ever connect. */
    void onServerFailed();
}

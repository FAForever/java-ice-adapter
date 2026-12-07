package com.faforever.iceadapter;

import com.faforever.iceadapter.app.Main;

/**
 * The main class the FAF client starts: {@code java -cp <jar> com.faforever.iceadapter.IceAdapter --id ...}. The
 * adapter itself lives in {@link com.faforever.iceadapter.app}; this class only keeps that command line working, so
 * do not move or remove it without the client changing first.
 */
public final class IceAdapter {

    private IceAdapter() {}

    public static void main(String[] args) {
        Main.main(args);
    }
}

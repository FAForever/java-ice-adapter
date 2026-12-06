package com.faforever.iceadapter.debug;

import com.faforever.iceadapter.AdapterConfig;
import com.faforever.iceadapter.util.AdapterExecutor;
import java.lang.reflect.InvocationTargetException;
import java.util.concurrent.CompletableFuture;
import java.util.function.IntConsumer;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public class Debug {
    // TODO
    public static boolean ENABLE_DEBUG_WINDOW_LOG_TEXT_AREA =
            false; // disabled as this causes high memory and cpu load, should be replaced by limiting the number of
    // lines in the text area

    public static boolean ENABLE_DEBUG_WINDOW = false;
    public static boolean ENABLE_INFO_WINDOW = false;
    public static int DELAY_UI_MS = 0; // delays the launch of the user interface by X ms

    /**
     * The adapter's settings, for the windows: JavaFX creates them itself, so they cannot be handed the settings.
     */
    private static volatile AdapterConfig config;

    /** Stops the adapter with the given exit status, for the windows' kill buttons. */
    private static volatile IntConsumer shutdown = status -> {};

    /** Runs the windows' background tasks. */
    private static volatile AdapterExecutor executor;

    private static TelemetryDebugger telemetryDebugger;

    private static final DebugFacade debugFacade = new DebugFacade();

    public static void register(Debugger debugger) {
        debugFacade.add(debugger);
    }

    public static void remove(Debugger debugger) {
        debugFacade.remove(debugger);
    }

    public static void init(AdapterConfig config, AdapterExecutor executor, IntConsumer shutdown) {
        Debug.config = config;
        Debug.executor = executor;
        Debug.shutdown = shutdown;
        telemetryDebugger =
                new TelemetryDebugger(config.telemetryServer(), config.gameId(), config.id(), config.login());

        // Debugger window is started and set to debugFuture when either window is requested as the info window can be
        // used to open the debug window
        // This is not used anymore as the debug window is started and hidden in case it is requested via the tray icon
        if (!ENABLE_DEBUG_WINDOW && !ENABLE_INFO_WINDOW) {
            return;
        }

        launchWindows();
    }

    /**
     * Shows the info window, launching the user interface for it if it is not running yet. The launch happens in the
     * background, so the window appears some time after this returns.
     */
    public static void showInfoWindow() {
        if (!isJavaFxSupported()) {
            return;
        }
        if (InfoWindow.INSTANCE != null) {
            InfoWindow.INSTANCE.show();
            return;
        }
        ENABLE_INFO_WINDOW = true;
        DebugWindow debugWindow = DebugWindow.INSTANCE.getNow(null);
        if (debugWindow != null) {
            // The user interface already runs for the debug window, and can only be launched once.
            debugWindow.openInfoWindow();
        } else {
            launchWindows();
        }
    }

    private static void launchWindows() {
        if (isJavaFxSupported()) {
            CompletableFuture.runAsync(
                    () -> {
                        try {
                            Class.forName("com.faforever.iceadapter.debug.DebugWindow")
                                    .getMethod("launchApplication")
                                    .invoke(null);
                        } catch (InvocationTargetException e) {
                            log.info("DebugWindows stopped");
                        } catch (IllegalAccessException | ClassNotFoundException | NoSuchMethodException e) {
                            log.error("Could not create DebugWindow. Running without debug window.", e);
                        }
                    },
                    executor);
        } else {
            log.info("No JavaFX support detected. Running without debug window.");
        }
    }

    public static void close() {
        if (telemetryDebugger != null) {
            telemetryDebugger.close();
            telemetryDebugger = null;
        }
    }

    /** The adapter's executor, for the windows. */
    public static AdapterExecutor executor() {
        return executor;
    }

    /** Stops the adapter, as asked for in one of the windows. */
    public static void stopAdapter(int status) {
        shutdown.accept(status);
    }

    public static AdapterConfig config() {
        return config;
    }

    public static Debugger debug() {
        return debugFacade;
    }

    public static boolean isJavaFxSupported() {
        try {
            Debug.class.getClassLoader().loadClass("javafx.application.Application");
            return true;
        } catch (ClassNotFoundException e) {
            log.warn("Could not create debug window, no JavaFX found.");
            return false;
        }
    }
}

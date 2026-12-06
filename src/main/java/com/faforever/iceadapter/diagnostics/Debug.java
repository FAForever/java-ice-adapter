package com.faforever.iceadapter.diagnostics;

import com.faforever.iceadapter.config.AdapterConfig;
import com.faforever.iceadapter.port.AdapterControl;
import com.faforever.iceadapter.port.AdapterObserver;
import com.faforever.iceadapter.port.AdapterObservers;
import com.faforever.iceadapter.util.AdapterExecutor;
import java.lang.reflect.InvocationTargetException;
import java.util.concurrent.CompletableFuture;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public class Debug {
    /** Whether the info window was asked for after the start ({@code --info-window} asks for it at the start). */
    private static volatile boolean infoWindowRequested = false;

    /**
     * The adapter's settings, for the windows: JavaFX creates them itself, so they cannot be handed the settings.
     */
    private static volatile AdapterConfig config;

    /** What the windows may ask of the adapter: its peers, a reconnect, stopping it. */
    private static volatile AdapterControl control;

    /** Runs the windows' background tasks. */
    private static volatile AdapterExecutor executor;

    private static TelemetryDebugger telemetryDebugger;

    public static void init(AdapterConfig config, AdapterExecutor executor, AdapterControl control) {
        Debug.config = config;
        Debug.executor = executor;
        Debug.control = control;
        telemetryDebugger =
                new TelemetryDebugger(config.telemetryServer(), config.gameId(), config.id(), config.login());
        AdapterObservers.register(new AdapterObserver() {
            @Override
            public void clientLostWhileGameLaunches() {
                showInfoWindow();
            }
        });

        // Debugger window is started and set to debugFuture when either window is requested as the info window can be
        // used to open the debug window
        // This is not used anymore as the debug window is started and hidden in case it is requested via the tray icon
        if (!config.debugWindow() && !config.infoWindow()) {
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
        infoWindowRequested = true;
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
                            Class.forName("com.faforever.iceadapter.diagnostics.DebugWindow")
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
        control.stop(status);
    }

    /** What the windows may ask of the adapter. */
    static AdapterControl control() {
        return control;
    }

    public static AdapterConfig config() {
        return config;
    }

    /** Whether the user interface, when it starts, opens the debug window. */
    static boolean showDebugWindow() {
        return config.debugWindow();
    }

    /** Whether the user interface, when it starts, opens the info window. */
    static boolean showInfoWindowOnStart() {
        return config.infoWindow() || infoWindowRequested;
    }

    /** How long the user interface waits before it shows its windows ({@code --delay-ui}). */
    static int delayUiMs() {
        return config.delayUiMs();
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

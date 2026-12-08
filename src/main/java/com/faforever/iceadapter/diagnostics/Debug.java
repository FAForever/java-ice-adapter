package com.faforever.iceadapter.diagnostics;

import com.faforever.iceadapter.config.AdapterConfig;
import com.faforever.iceadapter.port.AdapterControl;
import com.faforever.iceadapter.port.AdapterObserver;
import com.faforever.iceadapter.port.AdapterObservers;
import com.faforever.iceadapter.util.AdapterExecutor;
import java.awt.GraphicsEnvironment;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import lombok.extern.slf4j.Slf4j;

/**
 * The adapter's windows and its telemetry. The debug and info windows are created on first use, on the Swing thread,
 * and only exist where there is a display.
 */
@Slf4j
public final class Debug {
    private Debug() {}

    private static volatile AdapterConfig config;
    private static volatile AdapterControl control;
    private static volatile AdapterExecutor executor;
    private static volatile AdapterStatus status;
    private static TelemetryDebugger telemetryDebugger;

    // Only touched on the Swing thread
    private static DebugWindow debugWindow;
    private static InfoWindow infoWindow;

    public static void init(AdapterConfig config, AdapterExecutor executor, AdapterControl control) {
        Debug.config = config;
        Debug.executor = executor;
        Debug.control = control;
        // Before the servers start, so a window opened later still shows that they did.
        status = new AdapterStatus();
        AdapterObservers.register(status);
        telemetryDebugger =
                new TelemetryDebugger(config.telemetryServer(), config.gameId(), config.id(), config.login());
        AdapterObservers.register(new AdapterObserver() {
            @Override
            public void clientLostWhileGameLaunches() {
                showInfoWindow();
            }
        });

        if (config.debugWindow() || config.infoWindow()) {
            executor.after(config.delayUiMs(), TimeUnit.MILLISECONDS).execute(() -> {
                if (config.debugWindow()) {
                    showDebugWindow();
                }
                if (config.infoWindow()) {
                    showInfoWindow();
                }
            });
        }
    }

    /** Shows the info window, creating it on first use. Does nothing without a display. */
    public static void showInfoWindow() {
        onSwingThread(() -> {
            if (infoWindow == null) {
                infoWindow = new InfoWindow(config, control, executor, Debug::showDebugWindow);
                log.info("Created the info window");
            }
            infoWindow.show();
        });
    }

    /** Shows the debug window, creating it on first use. Does nothing without a display. */
    static void showDebugWindow() {
        onSwingThread(() -> {
            if (debugWindow == null) {
                debugWindow = new DebugWindow(config, control, status, executor);
                AdapterObservers.register(debugWindow);
                log.info("Created the debug window");
            }
            debugWindow.show();
        });
    }

    private static boolean lookAndFeelSet = false;

    private static void onSwingThread(Runnable task) {
        if (GraphicsEnvironment.isHeadless()) {
            log.info("No display, so no window");
            return;
        }
        SwingUtilities.invokeLater(() -> {
            if (!lookAndFeelSet) {
                lookAndFeelSet = true;
                try {
                    UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
                } catch (Exception e) {
                    log.debug("Keeping Swing's own look and feel", e);
                }
            }
            try {
                task.run();
            } catch (RuntimeException e) {
                log.error("Could not show a window", e);
            }
        });
    }

    public static void close() {
        if (telemetryDebugger != null) {
            telemetryDebugger.close();
            telemetryDebugger = null;
        }
    }
}

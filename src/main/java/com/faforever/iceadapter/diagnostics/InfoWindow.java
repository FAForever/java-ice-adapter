package com.faforever.iceadapter.diagnostics;

import com.faforever.iceadapter.config.AdapterConfig;
import com.faforever.iceadapter.port.AdapterControl;
import java.awt.Component;
import java.awt.Desktop;
import java.awt.Font;
import java.awt.Image;
import java.io.IOException;
import java.net.URI;
import java.util.concurrent.Executor;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingConstants;
import javax.swing.WindowConstants;
import lombok.extern.slf4j.Slf4j;

/**
 * The info window: tells the player to keep the adapter running, and leads to the debug window and the telemetry. It
 * cannot be closed, only minimized to the tray. Only used on the Swing thread.
 */
@Slf4j
final class InfoWindow {

    private static final int CLICKS_TO_CLOSE = 3;

    private final JFrame frame;
    private int closeClicks = 0;

    InfoWindow(AdapterConfig config, AdapterControl control, Executor executor, Runnable showDebugWindow) {
        JPanel content = new JPanel();
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        content.setBackground(FafTheme.BASE);
        content.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        Image logo = Windows.logo().getScaledInstance(70, 70, Image.SCALE_SMOOTH);
        content.add(centered(new JLabel(new ImageIcon(logo))));
        content.add(Box.createVerticalStrut(10));
        // HTML so the text wraps instead of being cut off; explicit color avoids BasicHTML ignoring foreground.
        content.add(centered(new JLabel(
                "<html><body style='width:400px;text-align:center;color:#dcdcdc'>This adapter establishes and monitors"
                        + " your connection to other players in game.<br>Closing it will terminate all connections."
                        + "</body></html>",
                SwingConstants.CENTER)));
        content.add(Box.createVerticalStrut(10));
        JLabel keepRunning = new JLabel("Please keep it running while the game is in progress.");
        keepRunning.setFont(keepRunning.getFont().deriveFont(Font.BOLD));
        keepRunning.setForeground(FafTheme.TEXT);
        content.add(centered(keepRunning));
        content.add(Box.createVerticalStrut(10));

        JButton close = FafTheme.styleDangerButton(new JButton(
                twoLines("Clicking here will close the adapter", "This will disconnect you from the game!")));
        close.setFocusable(false);
        close.addActionListener(e -> {
            closeClicks++;
            if (closeClicks < CLICKS_TO_CLOSE) {
                int left = CLICKS_TO_CLOSE - closeClicks;
                close.setText(twoLines(
                        "This will disconnect you from the game!",
                        "Click %d more time%s.".formatted(left, left == 1 ? "" : "s")));
                close.setMaximumSize(close.getPreferredSize());
                close.revalidate();
            } else {
                executor.execute(() -> control.stop(337));
            }
        });
        content.add(centered(close));
        content.add(Box.createVerticalStrut(10));

        JButton debug = FafTheme.styleButton(new JButton("Show debug window"));
        debug.addActionListener(e -> showDebugWindow.run());
        content.add(centered(debug));
        content.add(Box.createVerticalStrut(5));

        JButton telemetry = FafTheme.styleButton(new JButton("Show telemetry web ui"));
        telemetry.addActionListener(e -> openTelemetry(config, executor));
        content.add(centered(telemetry));
        content.add(Box.createVerticalStrut(10));

        frame = new JFrame("FAF ICE adapter");
        if (TrayIcon.isTrayIconSupported()) {
            JButton minimize = FafTheme.stylePrimaryButton(new JButton("Minimize to system tray"));
            minimize.addActionListener(e -> frame.setVisible(false));
            content.add(centered(minimize));
            frame.getRootPane().setDefaultButton(minimize);
        }

        frame.setIconImages(Windows.icons());
        frame.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        frame.setContentPane(content);
        frame.pack();
        frame.setLocationByPlatform(true);
    }

    void show() {
        frame.setVisible(true);
        frame.toFront();
    }

    private static String twoLines(String first, String second) {
        // Explicit color matches FafTheme.TEXT and survives dynamic setText() updates.
        return "<html><div style='text-align:center;color:#dcdcdc'>" + first + "<br>" + second + "</div></html>";
    }

    private static void openTelemetry(AdapterConfig config, Executor executor) {
        String url = "%s/app.html?gameId=%d&playerId=%d"
                .formatted(config.telemetryServer().replaceFirst("ws", "http"), config.gameId(), config.id());
        executor.execute(() -> {
            try {
                Desktop.getDesktop().browse(URI.create(url));
            } catch (IOException | UnsupportedOperationException e) {
                log.warn("Could not open the telemetry web UI at {}", url, e);
            }
        });
    }

    private static JComponent centered(JComponent component) {
        component.setAlignmentX(Component.CENTER_ALIGNMENT);
        // BoxLayout would otherwise stretch buttons to the window's width.
        component.setMaximumSize(component.getPreferredSize());
        return component;
    }
}

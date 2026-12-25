package com.faforever.iceadapter.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.faforever.iceadapter.model.IceState;
import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import javax.swing.JButton;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingConstants;
import javax.swing.UIManager;
import javax.swing.plaf.metal.MetalLookAndFeel;
import javax.swing.table.TableCellRenderer;
import org.junit.jupiter.api.Test;

class FafThemeTest {

    @Test
    void installsDarkMetalLookAndFeelWithPlainFonts() {
        FafTheme.install();

        assertInstanceOf(MetalLookAndFeel.class, UIManager.getLookAndFeel());
        assertEquals("FAF Dark", MetalLookAndFeel.getCurrentTheme().getName());
        assertEquals(Font.PLAIN, MetalLookAndFeel.getControlTextFont().getStyle());
        assertEquals(Font.PLAIN, MetalLookAndFeel.getSystemTextFont().getStyle());
        assertEquals(Font.PLAIN, MetalLookAndFeel.getUserTextFont().getStyle());
        assertEquals(FafTheme.BASE, UIManager.getColor("Panel.background"));
        assertEquals(FafTheme.TEXT, UIManager.getColor("Label.foreground"));
        assertEquals(FafTheme.BASE, UIManager.getColor("Table.background"));
        assertEquals(FafTheme.TEXT, UIManager.getColor("Table.foreground"));
        assertEquals(FafTheme.ACCENT, UIManager.getColor("Table.selectionBackground"));
        assertEquals(FafTheme.TEXT_STRONG, UIManager.getColor("Table.selectionForeground"));
        assertEquals(FafTheme.DIVIDER, UIManager.getColor("Table.gridColor"));
        assertEquals(FafTheme.SURFACE, UIManager.getColor("TableHeader.background"));
        assertEquals(FafTheme.TEXT, UIManager.getColor("TableHeader.foreground"));
        assertEquals(FafTheme.DIVIDER, UIManager.getColor("Separator.foreground"));
        assertEquals(FafTheme.SURFACE, UIManager.getColor("Separator.background"));
        assertEquals(FafTheme.BASE, UIManager.getColor("Viewport.background"));
        assertEquals(12, UIManager.getInt("ScrollBar.width"));
    }

    @Test
    void mapsEveryIceStateToSemanticColor() {
        assertEquals(FafTheme.GOOD, FafTheme.colorForIceState(IceState.CONNECTED.getMessage()));
        assertEquals(FafTheme.GOOD, FafTheme.colorForIceState(IceState.COMPLETED.getMessage()));
        assertEquals(FafTheme.BAD, FafTheme.colorForIceState(IceState.DISCONNECTED.getMessage()));
        assertEquals(FafTheme.WARN, FafTheme.colorForIceState(IceState.GATHERING.getMessage()));
        assertEquals(FafTheme.WARN, FafTheme.colorForIceState(IceState.AWAITING_CANDIDATES.getMessage()));
        assertEquals(FafTheme.WARN, FafTheme.colorForIceState(IceState.CHECKING.getMessage()));
        assertEquals(FafTheme.TEXT_SECONDARY, FafTheme.colorForIceState(IceState.NEW.getMessage()));
        assertEquals(FafTheme.TEXT_SECONDARY, FafTheme.colorForIceState(""));
        assertEquals(FafTheme.TEXT_SECONDARY, FafTheme.colorForIceState(null));
        assertEquals(FafTheme.TEXT, FafTheme.colorForIceState("unknown-state"));
    }

    @Test
    void mapsConnectedAndStatusBooleans() {
        assertEquals(FafTheme.GOOD, FafTheme.statusColor(true));
        assertEquals(FafTheme.TEXT_SECONDARY, FafTheme.statusColor(false));
        assertEquals(FafTheme.GOOD, FafTheme.colorForConnected(Boolean.TRUE));
        assertEquals(FafTheme.BAD, FafTheme.colorForConnected(Boolean.FALSE));
        assertEquals(FafTheme.TEXT, FafTheme.colorForConnected("other"));
    }

    @Test
    void stylesButtonsScrollPaneAndHeaderSafely() {
        FafTheme.install();

        JButton normal = FafTheme.styleButton(new JButton("Debug"));
        JButton primary = FafTheme.stylePrimaryButton(new JButton("Minimize"));
        JButton danger = FafTheme.styleDangerButton(new JButton("Close"));

        assertEquals(FafTheme.TEXT, normal.getForeground());
        assertEquals(FafTheme.TEXT_STRONG, primary.getForeground());
        assertEquals(FafTheme.TEXT, danger.getForeground());

        JTable table = new JTable(new PeerTableModel());
        FafTheme.styleTableHeader(table.getTableHeader(), PeerTableModel::isNumeric);
        assertEquals(FafTheme.SURFACE, table.getTableHeader().getBackground());
        assertEquals(FafTheme.TEXT, table.getTableHeader().getForeground());
        assertTrue(table.getTableHeader().getReorderingAllowed());

        // TableCellRenderer contract allows table == null.
        TableCellRenderer headerRenderer = table.getTableHeader().getDefaultRenderer();
        Component nullTableHeader = headerRenderer.getTableCellRendererComponent(null, "id", false, false, -1, 0);
        assertEquals(FafTheme.SURFACE, nullTableHeader.getBackground());

        JScrollPane scrollPane = new JScrollPane(table);
        FafTheme.styleScrollPane(scrollPane);
        assertEquals(FafTheme.BASE, scrollPane.getBackground());
        assertEquals(FafTheme.BASE, scrollPane.getViewport().getBackground());
        assertNotNull(scrollPane.getCorner(ScrollPaneConstants.UPPER_RIGHT_CORNER));
        assertFalse(
                scrollPane.getVerticalScrollBar().getUI().getClass().getName().contains("Metal"));
    }

    @Test
    void paintsButtonStatesWithoutCornerArtifacts() {
        FafTheme.install();

        JButton cellButton = FafTheme.styleCellButton(new JButton("reconnect"));
        cellButton.setBackground(FafTheme.ROW_ODD);
        cellButton.setBounds(0, 0, 90, 26);

        BufferedImage image = render(cellButton);
        assertEquals(FafTheme.ROW_ODD.getRGB(), image.getRGB(0, 0));

        JButton primary = FafTheme.stylePrimaryButton(new JButton(""));
        primary.setBounds(0, 0, 60, 24);
        assertEquals(FafTheme.ACCENT.getRGB(), render(primary).getRGB(30, 12));

        primary.getModel().setRollover(true);
        assertEquals(FafTheme.ACCENT_HOVER.getRGB(), render(primary).getRGB(30, 12));

        primary.getModel().setArmed(true);
        primary.getModel().setPressed(true);
        assertEquals(FafTheme.ACCENT_PRESSED.getRGB(), render(primary).getRGB(30, 12));

        primary.setEnabled(false);
        assertEquals(FafTheme.SURFACE.getRGB(), render(primary).getRGB(30, 12));

        JButton danger = FafTheme.styleDangerButton(new JButton(""));
        danger.setBounds(0, 0, 60, 24);
        BufferedImage dangerIdle = render(danger);
        assertEquals(0, (dangerIdle.getRGB(30, 12) >>> 24) & 0xFF);
        assertEquals(FafTheme.DANGER_BORDER.getRGB(), dangerIdle.getRGB(30, 0));

        danger.getModel().setRollover(true);
        assertTrue(((render(danger).getRGB(30, 12) >>> 24) & 0xFF) > 0);

        JButton disabledText = FafTheme.styleButton(new JButton("Disabled"));
        disabledText.setEnabled(false);
        disabledText.setBounds(0, 0, 100, 30);
        BufferedImage disabledImage = render(disabledText);
        assertTrue(containsColor(disabledImage, FafTheme.TEXT_SECONDARY));
        assertEquals(FafTheme.TEXT_SECONDARY, MetalLookAndFeel.getInactiveControlTextColor());
    }

    private static boolean containsColor(BufferedImage image, Color target) {
        int expected = target.getRGB();
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                if (image.getRGB(x, y) == expected) {
                    return true;
                }
            }
        }
        return false;
    }

    @Test
    void colorsPeerTableCellsForSelectionAlternatingRowsAndFocus() {
        FafTheme.install();
        PeerTableModel model = new PeerTableModel();
        model.add(1, "alice", true);
        model.add(2, "bob", false);
        JTable table = new JTable(model);

        TableCellRenderer textRenderer = DebugWindow.cellRenderer(SwingConstants.LEFT);

        // DefaultTableCellRenderer reuses itself across calls, so assert after each call.
        Component even = textRenderer.getTableCellRendererComponent(table, "alice", false, false, 0, 1);
        assertEquals(FafTheme.BASE, even.getBackground());
        assertEquals(FafTheme.TEXT, even.getForeground());

        Component odd = textRenderer.getTableCellRendererComponent(table, "bob", false, false, 1, 1);
        assertEquals(FafTheme.ROW_ODD, odd.getBackground());

        Component selected = textRenderer.getTableCellRendererComponent(
                table, Boolean.FALSE, true, false, 0, PeerTableModel.CONNECTED_COLUMN);
        assertEquals(FafTheme.ACCENT, selected.getBackground());
        assertEquals(FafTheme.TEXT_STRONG, selected.getForeground());

        Component focused = textRenderer.getTableCellRendererComponent(table, "alice", false, true, 0, 1);
        assertNotNull(((javax.swing.JComponent) focused).getBorder());

        Component nullTable = textRenderer.getTableCellRendererComponent(
                null, Boolean.TRUE, false, false, 0, PeerTableModel.CONNECTED_COLUMN);
        assertEquals(FafTheme.GOOD, nullTable.getForeground());

        Component connected = textRenderer.getTableCellRendererComponent(
                table, Boolean.TRUE, false, false, 0, PeerTableModel.CONNECTED_COLUMN);
        assertEquals(FafTheme.GOOD, connected.getForeground());

        Component disconnected = textRenderer.getTableCellRendererComponent(
                table, Boolean.FALSE, false, false, 0, PeerTableModel.CONNECTED_COLUMN);
        assertEquals(FafTheme.BAD, disconnected.getForeground());

        Component stateConnected = textRenderer.getTableCellRendererComponent(
                table, "connected", false, false, 0, PeerTableModel.STATE_COLUMN);
        assertEquals(FafTheme.GOOD, stateConnected.getForeground());

        Component stateSelected = textRenderer.getTableCellRendererComponent(
                table, "disconnected", true, false, 0, PeerTableModel.STATE_COLUMN);
        assertEquals(FafTheme.TEXT_STRONG, stateSelected.getForeground());

        TableCellRenderer buttonRenderer = new DebugWindow.ButtonRenderer();
        Component btnEven = buttonRenderer.getTableCellRendererComponent(
                table, "reconnect", false, false, 0, PeerTableModel.RECONNECT_COLUMN);
        assertEquals(FafTheme.BASE, btnEven.getBackground());

        Component btnOdd = buttonRenderer.getTableCellRendererComponent(
                table, "reconnect", false, false, 1, PeerTableModel.RECONNECT_COLUMN);
        assertEquals(FafTheme.ROW_ODD, btnOdd.getBackground());

        Component btnSelected = buttonRenderer.getTableCellRendererComponent(
                table, "reconnect", true, false, 0, PeerTableModel.RECONNECT_COLUMN);
        assertEquals(FafTheme.ACCENT, btnSelected.getBackground());

        Component btnFocused = buttonRenderer.getTableCellRendererComponent(
                table, "reconnect", false, true, 0, PeerTableModel.RECONNECT_COLUMN);
        assertEquals(FafTheme.BASE, btnFocused.getBackground());
        btnFocused.setBounds(0, 0, 90, 26);
        assertEquals(FafTheme.TEXT_STRONG.getRGB(), render(btnFocused).getRGB(1, 13));
    }

    @Test
    void keepsReadableContrastAcrossPalettePairs() {
        assertTrue(contrastRatio(FafTheme.TEXT, FafTheme.BASE) >= 4.5);
        assertTrue(contrastRatio(FafTheme.TEXT, FafTheme.SURFACE) >= 4.5);
        assertTrue(contrastRatio(FafTheme.TEXT_STRONG, FafTheme.ACCENT) >= 4.5);
        assertTrue(contrastRatio(FafTheme.TEXT_SECONDARY, FafTheme.SURFACE) >= 4.5);
        assertTrue(contrastRatio(FafTheme.GOOD, FafTheme.BASE) >= 4.5);
        assertTrue(contrastRatio(FafTheme.GOOD, FafTheme.SURFACE) >= 4.5);
        assertTrue(contrastRatio(FafTheme.WARN, FafTheme.BASE) >= 4.5);
        // Exact FAF -bad token (#f44336): ~4.37:1 on #212121 and ~4.10:1 on #262626.
        assertTrue(contrastRatio(FafTheme.BAD, FafTheme.BASE) >= 4.0);
        assertTrue(contrastRatio(FafTheme.BAD, FafTheme.ROW_ODD) >= 4.0);
    }

    private static BufferedImage render(Component component) {
        BufferedImage image =
                new BufferedImage(component.getWidth(), component.getHeight(), BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        try {
            component.paint(g);
        } finally {
            g.dispose();
        }
        return image;
    }

    private static double contrastRatio(Color a, Color b) {
        double l1 = relativeLuminance(a);
        double l2 = relativeLuminance(b);
        return (Math.max(l1, l2) + 0.05) / (Math.min(l1, l2) + 0.05);
    }

    private static double relativeLuminance(Color c) {
        return 0.2126 * channel(c.getRed()) + 0.7152 * channel(c.getGreen()) + 0.0722 * channel(c.getBlue());
    }

    private static double channel(int value) {
        double s = value / 255.0;
        return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
    }
}

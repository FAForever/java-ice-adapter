package com.faforever.iceadapter.diagnostics;

import com.faforever.iceadapter.model.IceState;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;
import java.util.function.IntPredicate;
import java.util.stream.Collectors;
import javax.swing.AbstractButton;
import javax.swing.BorderFactory;
import javax.swing.ButtonModel;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingConstants;
import javax.swing.UIManager;
import javax.swing.UnsupportedLookAndFeelException;
import javax.swing.border.Border;
import javax.swing.plaf.ColorUIResource;
import javax.swing.plaf.FontUIResource;
import javax.swing.plaf.basic.BasicButtonUI;
import javax.swing.plaf.basic.BasicScrollBarUI;
import javax.swing.plaf.metal.DefaultMetalTheme;
import javax.swing.plaf.metal.MetalLookAndFeel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.JTableHeader;
import lombok.extern.slf4j.Slf4j;

/** Colors and Swing styling matching downlords-faf-client (theme/colors.css and theme/style.css). */
@Slf4j
final class FafTheme {
    private FafTheme() {}

    // Surfaces (colors.css -fx-base, style.css #FFFFFF12 overlay, live-replay odd row, -divider-color)
    static final Color BASE = new Color(0x212121);
    static final Color SURFACE = new Color(0x313131);
    static final Color ROW_ODD = new Color(0x262626);
    static final Color DIVIDER = new Color(0x424242);

    // Accents (colors.css -fx-accent, style.css .primary-button derive -30% / -60%)
    static final Color ACCENT = new Color(0x2b71d9);
    static final Color ACCENT_HOVER = new Color(0x1e4f98);
    static final Color ACCENT_PRESSED = new Color(0x112d57);

    // Destructive actions (style.css .leave-button: outlined with subtle red tint on hover)
    static final Color DANGER_BG = new Color(0x00000000, true);
    static final Color DANGER_HOVER = new Color(0x30cb0e0e, true);
    static final Color DANGER_PRESSED = new Color(0x55cb0e0e, true);
    static final Color DANGER_BORDER = new Color(0xa03838);

    // Neutral buttons (colors.css -context-menu-color as base, adapted hover/pressed/border)
    static final Color BUTTON_BG = new Color(0x3c3f41);
    static final Color BUTTON_HOVER = new Color(0x4c5052);
    static final Color BUTTON_PRESSED = new Color(0x5b5f62);
    static final Color BUTTON_BORDER = new Color(0x5a5a5a);

    // Text (colors.css -fx-light-text-color, -fx-text-color, style.css .secondary)
    static final Color TEXT = new Color(0xdcdcdc);
    static final Color TEXT_STRONG = new Color(0xffffff);
    static final Color TEXT_SECONDARY = new Color(0x9a9a9a);

    // Semantic status colors (colors.css -good, -warn, -bad)
    static final Color GOOD = new Color(0x4caf50);
    static final Color WARN = new Color(0xff9800);
    static final Color BAD = new Color(0xf44336);

    // Scrollbar thumb (visible neutral grey over BASE, adapted from colors.css SCROLL_BAR_THUMB_COLOR)
    static final Color SCROLL_THUMB = new Color(0x525252);

    private static final int SCROLL_BAR_WIDTH = 12;
    private static final int BUTTON_ARC = 6;
    static final String CELL_FOCUSED_KEY = "faf.cellFocused";
    private static final Insets BUTTON_PADDING = new Insets(6, 14, 6, 14);
    private static final Insets CELL_BUTTON_PADDING = new Insets(1, 8, 1, 8);
    private static final Map<String, IceState> ICE_STATES_BY_MESSAGE =
            Arrays.stream(IceState.values()).collect(Collectors.toMap(IceState::getMessage, Function.identity()));

    /** Installs the cross-platform dark Swing theme so Windows, macOS and Linux paint the same colors. */
    static void install() {
        try {
            MetalLookAndFeel.setCurrentTheme(new FafMetalTheme());
            UIManager.setLookAndFeel(new MetalLookAndFeel());
        } catch (UnsupportedLookAndFeelException e) {
            log.debug("Keeping Swing's current look and feel", e);
            return;
        }

        ColorUIResource base = ui(BASE);
        ColorUIResource surface = ui(SURFACE);
        ColorUIResource divider = ui(DIVIDER);
        ColorUIResource accent = ui(ACCENT);
        ColorUIResource text = ui(TEXT);
        ColorUIResource textStrong = ui(TEXT_STRONG);

        UIManager.put("Panel.background", base);
        UIManager.put("Panel.foreground", text);
        UIManager.put("Label.foreground", text);
        UIManager.put("Label.disabledForeground", ui(TEXT_SECONDARY));

        UIManager.put("Button.background", ui(BUTTON_BG));
        UIManager.put("Button.foreground", text);
        UIManager.put("Button.focus", accent);
        UIManager.put("Button.select", ui(BUTTON_PRESSED));

        UIManager.put("Separator.foreground", divider);
        UIManager.put("Separator.background", surface);

        UIManager.put("Table.background", base);
        UIManager.put("Table.foreground", text);
        UIManager.put("Table.gridColor", divider);
        UIManager.put("Table.selectionBackground", accent);
        UIManager.put("Table.selectionForeground", textStrong);
        UIManager.put("TableHeader.background", surface);
        UIManager.put("TableHeader.foreground", text);

        UIManager.put("ScrollPane.background", base);
        UIManager.put("Viewport.background", base);
        UIManager.put("ScrollBar.background", base);
        UIManager.put("ScrollBar.width", SCROLL_BAR_WIDTH);
    }

    static JButton styleButton(JButton button) {
        return applyButtonStyle(
                button, BUTTON_BG, BUTTON_HOVER, BUTTON_PRESSED, BUTTON_BORDER, TEXT, BUTTON_PADDING, 0, false);
    }

    static JButton styleCellButton(JButton button) {
        return applyButtonStyle(
                button, BUTTON_BG, BUTTON_HOVER, BUTTON_PRESSED, BUTTON_BORDER, TEXT, CELL_BUTTON_PADDING, 1, true);
    }

    static JButton stylePrimaryButton(JButton button) {
        return applyButtonStyle(
                button, ACCENT, ACCENT_HOVER, ACCENT_PRESSED, ACCENT, TEXT_STRONG, BUTTON_PADDING, 0, false);
    }

    static JButton styleDangerButton(JButton button) {
        return applyButtonStyle(
                button, DANGER_BG, DANGER_HOVER, DANGER_PRESSED, DANGER_BORDER, TEXT, BUTTON_PADDING, 0, false);
    }

    static void styleScrollPane(JScrollPane scrollPane) {
        scrollPane.setBackground(BASE);
        scrollPane.getViewport().setBackground(BASE);
        scrollPane.setBorder(BorderFactory.createLineBorder(DIVIDER, 1));
        JPanel corner = new JPanel();
        corner.setBackground(SURFACE);
        corner.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, DIVIDER));
        scrollPane.setCorner(ScrollPaneConstants.UPPER_RIGHT_CORNER, corner);
        scrollPane.getVerticalScrollBar().setUI(new FafScrollBarUI());
        scrollPane.getHorizontalScrollBar().setUI(new FafScrollBarUI());
        scrollPane.getVerticalScrollBar().setUnitIncrement(16);
        scrollPane.getHorizontalScrollBar().setUnitIncrement(16);
    }

    static void styleTableHeader(JTableHeader header, IntPredicate isNumericColumn) {
        header.setBackground(SURFACE);
        header.setForeground(TEXT);
        header.setDefaultRenderer(new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(
                    JTable table, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
                JLabel label = (JLabel) super.getTableCellRendererComponent(table, value, false, false, row, column);
                int modelColumn = table == null ? column : table.convertColumnIndexToModel(column);
                boolean lastColumn = table != null && column == table.getColumnCount() - 1;
                label.setHorizontalAlignment(
                        isNumericColumn.test(modelColumn) ? SwingConstants.RIGHT : SwingConstants.LEFT);
                label.setBackground(SURFACE);
                label.setForeground(TEXT);
                label.setOpaque(true);
                Border gridBorder = BorderFactory.createMatteBorder(0, 0, 1, lastColumn ? 0 : 1, DIVIDER);
                label.setBorder(
                        BorderFactory.createCompoundBorder(gridBorder, BorderFactory.createEmptyBorder(4, 6, 4, 6)));
                return label;
            }
        });
    }

    static Color statusColor(boolean active) {
        return active ? GOOD : TEXT_SECONDARY;
    }

    static Color colorForConnected(Object value) {
        if (Boolean.TRUE.equals(value)) {
            return GOOD;
        }
        if (Boolean.FALSE.equals(value)) {
            return BAD;
        }
        return TEXT;
    }

    static Color colorForIceState(String message) {
        if (message == null || message.isEmpty()) {
            return TEXT_SECONDARY;
        }
        IceState state = ICE_STATES_BY_MESSAGE.get(message);
        if (state == null) {
            return TEXT;
        }
        return switch (state) {
            case NEW -> TEXT_SECONDARY;
            case GATHERING, AWAITING_CANDIDATES, CHECKING -> WARN;
            case CONNECTED, COMPLETED -> GOOD;
            case DISCONNECTED -> BAD;
        };
    }

    private static JButton applyButtonStyle(
            JButton button,
            Color normal,
            Color hover,
            Color pressed,
            Color border,
            Color foreground,
            Insets padding,
            int inset,
            boolean opaque) {
        button.setUI(new FafButtonUI(normal, hover, pressed, border, inset));
        button.setForeground(foreground);
        button.setBackground(BASE);
        button.setRolloverEnabled(true);
        button.setContentAreaFilled(false);
        // After setContentAreaFilled(false), which sets opaque=false.
        button.setOpaque(opaque);
        button.setFocusPainted(false);
        button.setBorder(BorderFactory.createEmptyBorder(
                padding.top + inset, padding.left + inset, padding.bottom + inset, padding.right + inset));
        return button;
    }

    private static ColorUIResource ui(Color color) {
        return new ColorUIResource(color);
    }

    /** Minimal dark Metal theme with plain fonts and dark highlights (DefaultMetalTheme defaults to BOLD). */
    private static final class FafMetalTheme extends DefaultMetalTheme {
        private static final ColorUIResource BASE_UI = ui(BASE);
        private static final ColorUIResource SURFACE_UI = ui(SURFACE);
        private static final ColorUIResource DIVIDER_UI = ui(DIVIDER);
        private static final ColorUIResource ACCENT_UI = ui(ACCENT);
        private static final ColorUIResource TEXT_UI = ui(TEXT);
        private static final ColorUIResource TEXT_STRONG_UI = ui(TEXT_STRONG);
        private static final FontUIResource PLAIN_FONT = new FontUIResource(Font.SANS_SERIF, Font.PLAIN, 12);
        private static final FontUIResource SMALL_FONT = new FontUIResource(Font.SANS_SERIF, Font.PLAIN, 11);

        @Override
        public String getName() {
            return "FAF Dark";
        }

        @Override
        protected ColorUIResource getPrimary1() {
            return DIVIDER_UI;
        }

        @Override
        protected ColorUIResource getPrimary2() {
            return ACCENT_UI;
        }

        @Override
        protected ColorUIResource getPrimary3() {
            return SURFACE_UI;
        }

        @Override
        protected ColorUIResource getSecondary1() {
            return DIVIDER_UI;
        }

        @Override
        protected ColorUIResource getSecondary2() {
            return SURFACE_UI;
        }

        @Override
        protected ColorUIResource getSecondary3() {
            return BASE_UI;
        }

        @Override
        protected ColorUIResource getWhite() {
            return TEXT_STRONG_UI;
        }

        @Override
        protected ColorUIResource getBlack() {
            return TEXT_UI;
        }

        @Override
        public ColorUIResource getControl() {
            return SURFACE_UI;
        }

        @Override
        public ColorUIResource getControlHighlight() {
            return DIVIDER_UI;
        }

        @Override
        public ColorUIResource getControlTextColor() {
            return TEXT_UI;
        }

        @Override
        public ColorUIResource getInactiveControlTextColor() {
            return ui(TEXT_SECONDARY);
        }

        @Override
        public ColorUIResource getSystemTextColor() {
            return TEXT_UI;
        }

        @Override
        public ColorUIResource getUserTextColor() {
            return TEXT_UI;
        }

        @Override
        public ColorUIResource getWindowBackground() {
            return BASE_UI;
        }

        @Override
        public ColorUIResource getFocusColor() {
            return ACCENT_UI;
        }

        @Override
        public FontUIResource getControlTextFont() {
            return PLAIN_FONT;
        }

        @Override
        public FontUIResource getSystemTextFont() {
            return PLAIN_FONT;
        }

        @Override
        public FontUIResource getUserTextFont() {
            return PLAIN_FONT;
        }

        @Override
        public FontUIResource getMenuTextFont() {
            return PLAIN_FONT;
        }

        @Override
        public FontUIResource getWindowTitleFont() {
            return PLAIN_FONT;
        }

        @Override
        public FontUIResource getSubTextFont() {
            return SMALL_FONT;
        }
    }

    /** Flat rounded button matching the FAF client buttons across all platforms. */
    private static final class FafButtonUI extends BasicButtonUI {
        private final Color normal;
        private final Color hover;
        private final Color pressed;
        private final Color border;
        private final int inset;

        private FafButtonUI(Color normal, Color hover, Color pressed, Color border, int inset) {
            this.normal = normal;
            this.hover = hover;
            this.pressed = pressed;
            this.border = border;
            this.inset = inset;
        }

        @Override
        public void paint(Graphics g, JComponent c) {
            AbstractButton button = (AbstractButton) c;
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int w = c.getWidth();
                int h = c.getHeight();
                if (button.isOpaque()) {
                    g2.setColor(button.getBackground());
                    g2.fillRect(0, 0, w, h);
                }
                ButtonModel model = button.getModel();
                Color fill = normal;
                Color stroke = border;
                if (!button.isEnabled()) {
                    fill = SURFACE;
                    stroke = DIVIDER;
                } else if (model.isPressed() && model.isArmed()) {
                    fill = pressed;
                } else if (model.isRollover()) {
                    fill = hover;
                }
                if ((button.hasFocus() || Boolean.TRUE.equals(button.getClientProperty(CELL_FOCUSED_KEY)))
                        && button.isEnabled()) {
                    stroke = TEXT_STRONG;
                }
                int x = inset;
                int y = inset;
                int rw = w - inset * 2 - 1;
                int rh = h - inset * 2 - 1;
                if (fill.getAlpha() > 0) {
                    g2.setColor(fill);
                    g2.fillRoundRect(x, y, rw, rh, BUTTON_ARC, BUTTON_ARC);
                }
                g2.setColor(stroke);
                g2.drawRoundRect(x, y, rw, rh, BUTTON_ARC, BUTTON_ARC);
            } finally {
                g2.dispose();
            }
            super.paint(g, c);
        }

        @Override
        protected void paintText(Graphics g, JComponent c, Rectangle textRect, String text) {
            AbstractButton button = (AbstractButton) c;
            if (button.isEnabled()) {
                super.paintText(g, c, textRect, text);
                return;
            }
            // BasicButtonUI derives disabled text from getBackground(), which is nearly invisible on SURFACE.
            g.setColor(TEXT_SECONDARY);
            java.awt.FontMetrics fm = g.getFontMetrics(button.getFont());
            g.drawString(text, textRect.x + getTextShiftOffset(), textRect.y + fm.getAscent() + getTextShiftOffset());
        }
    }

    /** Slim dark scrollbar without Metal's beveled buttons or dot-pattern thumb. */
    private static final class FafScrollBarUI extends BasicScrollBarUI {
        @Override
        protected JButton createDecreaseButton(int orientation) {
            return zeroButton();
        }

        @Override
        protected JButton createIncreaseButton(int orientation) {
            return zeroButton();
        }

        @Override
        protected void paintTrack(Graphics g, JComponent c, Rectangle trackBounds) {
            g.setColor(BASE);
            g.fillRect(trackBounds.x, trackBounds.y, trackBounds.width, trackBounds.height);
        }

        @Override
        protected void paintThumb(Graphics g, JComponent c, Rectangle thumbBounds) {
            if (thumbBounds.isEmpty() || !scrollbar.isEnabled()) {
                return;
            }
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(isDragging || isThumbRollover() ? TEXT_SECONDARY : SCROLL_THUMB);
                int pad = 2;
                g2.fillRoundRect(
                        thumbBounds.x + pad,
                        thumbBounds.y + pad,
                        Math.max(1, thumbBounds.width - pad * 2),
                        Math.max(1, thumbBounds.height - pad * 2),
                        6,
                        6);
            } finally {
                g2.dispose();
            }
        }

        private static JButton zeroButton() {
            JButton button = new JButton();
            Dimension zero = new Dimension(0, 0);
            button.setPreferredSize(zero);
            button.setMinimumSize(zero);
            button.setMaximumSize(zero);
            button.setFocusable(false);
            button.setBorder(BorderFactory.createEmptyBorder());
            return button;
        }
    }
}

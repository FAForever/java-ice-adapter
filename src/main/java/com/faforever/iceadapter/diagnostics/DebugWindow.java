package com.faforever.iceadapter.diagnostics;

import com.faforever.iceadapter.config.AdapterConfig;
import com.faforever.iceadapter.model.PeerSnapshot;
import com.faforever.iceadapter.model.Version;
import com.faforever.iceadapter.port.AdapterControl;
import com.faforever.iceadapter.port.AdapterObserver;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.concurrent.Executor;
import javax.swing.AbstractAction;
import javax.swing.Action;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.InputMap;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSeparator;
import javax.swing.JTable;
import javax.swing.KeyStroke;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.WindowConstants;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableCellRenderer;

/** The debug window: the adapter's ports and servers, and one table row per peer. Only used on the Swing thread. */
final class DebugWindow implements AdapterObserver {

    private static final int[] COLUMN_WIDTHS = {40, 150, 90, 90, 70, 70, 100, 100, 100, 100, 100, 120};

    private final AdapterControl control;
    private final AdapterStatus status;
    private final JFrame frame;
    private final PeerTableModel peers = new PeerTableModel();
    private final JLabel rpcServer = new JLabel();
    private final JLabel rpcClient = new JLabel();
    private final JLabel gpgnetServer = new JLabel();
    private final JLabel gpgnetClient = new JLabel();
    private final JLabel gameState = new JLabel();

    DebugWindow(AdapterConfig config, AdapterControl control, AdapterStatus status, Executor executor) {
        this.control = control;
        this.status = status;

        JButton close =
                FafTheme.styleDangerButton(new JButton("CLOSE ADAPTER. This will disconnect you from the game!"));
        close.setFocusable(false);
        close.addActionListener(e -> executor.execute(() -> control.stop(337)));

        JPanel top = new JPanel();
        top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
        top.setBackground(FafTheme.SURFACE);
        top.add(row(close));
        top.add(row(
                new JLabel("Version: " + Version.get()),
                new JLabel("User: %s(%d)".formatted(config.login(), config.id())),
                new JLabel("RPC_PORT: " + config.rpcPort()),
                new JLabel("GPGNET_PORT: " + config.gpgnetPort()),
                new JLabel("LOBBY_PORT: " + config.lobbyPort())));
        top.add(separator(SwingConstants.HORIZONTAL));
        top.add(row(rpcServer, rpcClient, separator(SwingConstants.VERTICAL), gpgnetServer, gpgnetClient, gameState));
        top.add(separator(SwingConstants.HORIZONTAL));

        JTable table = new JTable(peers);
        table.setFillsViewportHeight(true);
        // Extra height gives the rounded reconnect button room across OS font metrics and HiDPI scaling.
        table.setRowHeight(table.getRowHeight() + 12);
        table.setBackground(FafTheme.BASE);
        table.setForeground(FafTheme.TEXT);
        table.setSelectionBackground(FafTheme.ACCENT);
        table.setSelectionForeground(FafTheme.TEXT_STRONG);
        for (int i = 0; i < COLUMN_WIDTHS.length; i++) {
            table.getColumnModel().getColumn(i).setPreferredWidth(COLUMN_WIDTHS[i]);
        }
        // Thin lines between rows and columns, which macOS's look leaves out by default
        table.setShowGrid(true);
        table.setGridColor(FafTheme.DIVIDER);
        table.setIntercellSpacing(new Dimension(1, 1));
        FafTheme.styleTableHeader(table.getTableHeader(), PeerTableModel::isNumeric);
        // Text left aligned, numbers right aligned, with a little room to the lines either way
        table.setDefaultRenderer(Object.class, cellRenderer(SwingConstants.LEFT));
        for (int i = 0; i < peers.getColumnCount(); i++) {
            if (PeerTableModel.isNumeric(i)) {
                table.getColumnModel().getColumn(i).setCellRenderer(cellRenderer(SwingConstants.RIGHT));
            }
        }
        table.getColumnModel().getColumn(PeerTableModel.RECONNECT_COLUMN).setCellRenderer(new ButtonRenderer());
        // The reconnect cells only paint a button: a left click, or Space on the cell, does the reconnect.
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (SwingUtilities.isLeftMouseButton(e)) {
                    reconnectAt(table, table.rowAtPoint(e.getPoint()), table.columnAtPoint(e.getPoint()), executor);
                }
            }
        });
        InputMap keys = table.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT);
        KeyStroke space = KeyStroke.getKeyStroke(KeyEvent.VK_SPACE, 0);
        Action spaceElsewhere = table.getActionMap().get(keys.get(space));
        keys.put(space, "reconnectOrSelect");
        table.getActionMap().put("reconnectOrSelect", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                int row = table.getSelectionModel().getLeadSelectionIndex();
                int column = table.getColumnModel().getSelectionModel().getLeadSelectionIndex();
                if (!reconnectAt(table, row, column, executor) && spaceElsewhere != null) {
                    spaceElsewhere.actionPerformed(e);
                }
            }
        });

        JScrollPane scrollPane = new JScrollPane(table);
        FafTheme.styleScrollPane(scrollPane);
        JPanel tablePane = new JPanel(new BorderLayout());
        tablePane.setBackground(FafTheme.BASE);
        tablePane.setBorder(BorderFactory.createEmptyBorder(16, 0, 0, 0));
        tablePane.add(scrollPane, BorderLayout.CENTER);

        JPanel content = new JPanel(new BorderLayout());
        content.setBackground(FafTheme.BASE);
        content.add(top, BorderLayout.NORTH);
        content.add(tablePane, BorderLayout.CENTER);

        frame = new JFrame("FAF ICE adapter - Debugger - Build: %s".formatted(Version.get()));
        frame.setIconImages(Windows.icons());
        frame.setDefaultCloseOperation(WindowConstants.HIDE_ON_CLOSE);
        frame.setContentPane(content);
        frame.setSize(1200, 700);
        frame.setLocationByPlatform(true);

        status.onChange(() -> SwingUtilities.invokeLater(this::showStatus));
        showStatus();
    }

    /** Reconnects the peer in {@code row} if the cell is a reconnect button; whether it was one. */
    private boolean reconnectAt(JTable table, int row, int column, Executor executor) {
        if (row < 0 || column < 0 || table.convertColumnIndexToModel(column) != PeerTableModel.RECONNECT_COLUMN) {
            return false;
        }
        int id = peers.idAt(table.convertRowIndexToModel(row));
        executor.execute(() -> control.reconnectToPeer(id));
        return true;
    }

    /** Shows the window with the peers as they are now. */
    void show() {
        peers.setPeers(control.peerSnapshots());
        showStatus();
        frame.setVisible(true);
        frame.toFront();
    }

    private void showStatus() {
        AdapterStatus.Snapshot s = status.snapshot();
        rpcServer.setText("RPCServer: " + (s.rpcStarted() ? "started" : "new"));
        rpcServer.setForeground(FafTheme.statusColor(s.rpcStarted()));
        rpcClient.setText("RPCClient: " + (s.rpcClient() == null ? "-" : s.rpcClient()));
        rpcClient.setForeground(FafTheme.statusColor(s.rpcClient() != null));
        gpgnetServer.setText("GPGNetServer: " + (s.gpgnetStarted() ? "started" : "new"));
        gpgnetServer.setForeground(FafTheme.statusColor(s.gpgnetStarted()));
        gpgnetClient.setText("GPGNetClient: " + (s.gameConnected() ? "connected" : "-"));
        gpgnetClient.setForeground(FafTheme.statusColor(s.gameConnected()));
        gameState.setText("GameState: " + (s.gameState() == null ? "-" : s.gameState()));
        gameState.setForeground(s.gameState() == null ? FafTheme.TEXT_SECONDARY : FafTheme.TEXT);
    }

    @Override
    public void connectToPeer(int id, String login, boolean localOffer) {
        SwingUtilities.invokeLater(() -> peers.add(id, login, localOffer));
    }

    @Override
    public void disconnectFromPeer(int id) {
        SwingUtilities.invokeLater(() -> peers.remove(id));
    }

    @Override
    public void peerStateChanged(PeerSnapshot peer) {
        SwingUtilities.invokeLater(() -> peers.update(peer));
    }

    @Override
    public void peerConnectivityUpdate(PeerSnapshot peer) {
        SwingUtilities.invokeLater(() -> peers.update(peer));
    }

    static DefaultTableCellRenderer cellRenderer(int alignment) {
        DefaultTableCellRenderer renderer = new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(
                    JTable table, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
                super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
                int modelColumn = table == null ? column : table.convertColumnIndexToModel(column);
                if (isSelected) {
                    setBackground(FafTheme.ACCENT);
                    setForeground(FafTheme.TEXT_STRONG);
                } else {
                    setBackground(row % 2 == 1 ? FafTheme.ROW_ODD : FafTheme.BASE);
                    setForeground(foregroundFor(modelColumn, value));
                }
                if (hasFocus) {
                    setBorder(BorderFactory.createCompoundBorder(
                            BorderFactory.createLineBorder(isSelected ? FafTheme.TEXT_STRONG : FafTheme.ACCENT, 1),
                            BorderFactory.createEmptyBorder(0, 5, 0, 5)));
                } else {
                    setBorder(BorderFactory.createEmptyBorder(0, 6, 0, 6));
                }
                return this;
            }
        };
        renderer.setHorizontalAlignment(alignment);
        return renderer;
    }

    private static Color foregroundFor(int modelColumn, Object value) {
        if (modelColumn == PeerTableModel.CONNECTED_COLUMN) {
            return FafTheme.colorForConnected(value);
        }
        if (modelColumn == PeerTableModel.STATE_COLUMN) {
            return FafTheme.colorForIceState(value == null ? null : String.valueOf(value));
        }
        return FafTheme.TEXT;
    }

    private static JSeparator separator(int orientation) {
        JSeparator separator = new JSeparator(orientation);
        separator.setForeground(FafTheme.DIVIDER);
        separator.setBackground(FafTheme.SURFACE);
        return separator;
    }

    /** A row of components, left aligned with 25 px between them, as the window's header lines. */
    private static JPanel row(Component... components) {
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 25, 0)) {
            // As high as its content is now, not when it was built: the status labels get their text later.
            @Override
            public Dimension getMaximumSize() {
                return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
            }
        };
        row.setOpaque(false);
        row.setBorder(BorderFactory.createEmptyBorder(5, 0, 5, 5));
        for (Component component : components) {
            row.add(component);
        }
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        return row;
    }

    /** Draws the reconnect cells as buttons; the table's mouse listener does the click. */
    static final class ButtonRenderer implements TableCellRenderer {
        private final JButton button = FafTheme.styleCellButton(new JButton());

        @Override
        public Component getTableCellRendererComponent(
                JTable table, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
            button.setText(String.valueOf(value));
            button.setBackground(isSelected ? FafTheme.ACCENT : (row % 2 == 1 ? FafTheme.ROW_ODD : FafTheme.BASE));
            button.putClientProperty(FafTheme.CELL_FOCUSED_KEY, hasFocus);
            return button;
        }
    }
}

package com.faforever.iceadapter.diagnostics;

import com.faforever.iceadapter.model.PeerSnapshot;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import javax.swing.table.AbstractTableModel;

/** The debug window's table: one row per peer, ordered by player id. Only used on the Swing thread. */
final class PeerTableModel extends AbstractTableModel {

    static final int CONNECTED_COLUMN = 2;
    static final int RECONNECT_COLUMN = 3;
    static final int STATE_COLUMN = 6;

    private static final String[] COLUMNS = {
        "id",
        "login",
        "connected",
        "reconnect",
        "local",
        "remote",
        "state",
        "localOffer",
        "average rtt",
        "last recv",
        "echos recv",
        "invalid echos recv"
    };

    /** What a row shows; the snapshot is null until the peer reported its first state. */
    private record Row(int id, String login, boolean localOffer, PeerSnapshot snapshot, long snapshotAtMillis) {}

    private final List<Row> rows = new ArrayList<>();

    /** Replaces all rows with these peers, e.g. when the window is shown. */
    void setPeers(List<PeerSnapshot> peers) {
        rows.clear();
        long now = System.currentTimeMillis();
        for (PeerSnapshot peer : peers) {
            rows.add(new Row(peer.remoteId(), peer.remoteLogin(), peer.localOffer(), peer, now));
        }
        rows.sort(Comparator.comparingInt(Row::id));
        fireTableDataChanged();
    }

    void add(int id, String login, boolean localOffer) {
        remove(id);
        rows.add(new Row(id, login, localOffer, null, 0));
        rows.sort(Comparator.comparingInt(Row::id));
        fireTableDataChanged();
    }

    void remove(int id) {
        if (rows.removeIf(row -> row.id() == id)) {
            fireTableDataChanged();
        }
    }

    void update(PeerSnapshot peer) {
        for (int i = 0; i < rows.size(); i++) {
            Row row = rows.get(i);
            if (row.id() == peer.remoteId()) {
                rows.set(i, new Row(row.id(), row.login(), row.localOffer(), peer, System.currentTimeMillis()));
                fireTableRowsUpdated(i, i);
                return;
            }
        }
    }

    /** Whether the column holds a number, which the table aligns right. */
    static boolean isNumeric(int column) {
        return column == 0 || column >= 8;
    }

    int idAt(int row) {
        return rows.get(row).id();
    }

    @Override
    public int getRowCount() {
        return rows.size();
    }

    @Override
    public int getColumnCount() {
        return COLUMNS.length;
    }

    @Override
    public String getColumnName(int column) {
        return COLUMNS[column];
    }

    @Override
    public Object getValueAt(int rowIndex, int column) {
        Row row = rows.get(rowIndex);
        PeerSnapshot peer = row.snapshot();
        return switch (column) {
            case 0 -> row.id();
            case 1 -> row.login();
            case 2 -> peer != null && peer.connected();
            case RECONNECT_COLUMN -> "reconnect";
            case 4 -> peer == null ? "" : Objects.toString(peer.localCandidateType(), "");
            case 5 -> peer == null ? "" : Objects.toString(peer.remoteCandidateType(), "");
            case 6 -> peer == null ? "" : peer.iceState().getMessage();
            case 7 -> row.localOffer();
            case 8 -> peer == null ? "" : (int) peer.averageRttMillis();
            // How long ago, as of the snapshot: the table changes with the peer's reports, not every second.
            case 9 -> peer == null ? "" : row.snapshotAtMillis() - peer.lastEchoAnswerAtMillis();
            case 10 -> peer == null ? "" : peer.echoesReceived();
            case 11 -> peer == null ? "" : peer.invalidEchoesReceived();
            default -> throw new IndexOutOfBoundsException(column);
        };
    }
}

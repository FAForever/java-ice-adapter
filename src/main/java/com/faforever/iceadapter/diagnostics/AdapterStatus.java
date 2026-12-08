package com.faforever.iceadapter.diagnostics;

import com.faforever.iceadapter.model.GameState;
import com.faforever.iceadapter.port.AdapterObserver;
import java.util.concurrent.CompletableFuture;

/**
 * The state of the adapter's servers, as the debug window shows it. Registered when the adapter starts, before its
 * servers, so a window opened later still shows what happened before it existed.
 */
final class AdapterStatus implements AdapterObserver {

    /** What the debug window shows in its status row, at one moment. */
    record Snapshot(
            boolean rpcStarted, String rpcClient, boolean gpgnetStarted, boolean gameConnected, String gameState) {}

    private volatile Snapshot snapshot = new Snapshot(false, null, false, false, null);
    private volatile Runnable onChange = () -> {};

    Snapshot snapshot() {
        return snapshot;
    }

    /** Runs {@code onChange} on every change, on the thread that reported it. */
    void onChange(Runnable onChange) {
        this.onChange = onChange;
    }

    @Override
    public void rpcStarted(CompletableFuture<String> clientAddress) {
        update(s -> new Snapshot(true, s.rpcClient(), s.gpgnetStarted(), s.gameConnected(), s.gameState()));
        clientAddress.thenAccept(address -> update(
                s -> new Snapshot(s.rpcStarted(), address, s.gpgnetStarted(), s.gameConnected(), s.gameState())));
    }

    @Override
    public void gpgnetStarted() {
        update(s -> new Snapshot(s.rpcStarted(), s.rpcClient(), true, s.gameConnected(), s.gameState()));
    }

    @Override
    public void gpgnetConnectedDisconnected(boolean connected, GameState gameState) {
        update(s -> new Snapshot(s.rpcStarted(), s.rpcClient(), s.gpgnetStarted(), connected, name(gameState)));
    }

    @Override
    public void gameStateChanged(GameState gameState, GameState currentGameState) {
        // The current game's state, not the reported one: a replaced game may still report its last state.
        update(s -> new Snapshot(
                s.rpcStarted(), s.rpcClient(), s.gpgnetStarted(), s.gameConnected(), name(currentGameState)));
    }

    private static String name(GameState gameState) {
        return gameState == null ? null : gameState.getName();
    }

    private synchronized void update(java.util.function.UnaryOperator<Snapshot> change) {
        snapshot = change.apply(snapshot);
        onChange.run();
    }
}

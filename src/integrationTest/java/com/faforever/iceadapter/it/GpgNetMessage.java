package com.faforever.iceadapter.it;

import java.util.Arrays;
import java.util.List;

/**
 * A GPGNet message between the game and the lobby server, as the tests send and expect it. Each message the tests
 * care about has its own type; everything else stays a {@link Raw}. Decoded messages compare by value, so a test can
 * await {@code new ClearSlot(2)} rather than a header and a string.
 */
sealed interface GpgNetMessage {

    String header();

    List<Object> args();

    /** The server tells the game to host on {@code map}. */
    record HostGame(String map) implements GpgNetMessage {
        @Override
        public String header() {
            return "HostGame";
        }

        @Override
        public List<Object> args() {
            return List.of(map);
        }
    }

    /** The game reports its state. */
    record GameState(State state) implements GpgNetMessage {
        static final GameState IDLE = new GameState(State.IDLE);
        static final GameState LOBBY = new GameState(State.LOBBY);
        static final GameState LAUNCHING = new GameState(State.LAUNCHING);
        static final GameState ENDED = new GameState(State.ENDED);

        @Override
        public String header() {
            return "GameState";
        }

        @Override
        public List<Object> args() {
            return List.of(state.wireName);
        }

        enum State {
            IDLE("Idle"),
            LOBBY("Lobby"),
            LAUNCHING("Launching"),
            ENDED("Ended");

            final String wireName;

            State(String wireName) {
                this.wireName = wireName;
            }
        }
    }

    /** The host's game freed {@code slot}, after the player in it left. */
    record ClearSlot(int slot) implements GpgNetMessage {
        @Override
        public String header() {
            return "ClearSlot";
        }

        @Override
        public List<Object> args() {
            return List.of(slot);
        }
    }

    /** The game confirms it dropped {@code playerId}, as FA's lobby answers every {@code DisconnectFromPeer}. */
    record Disconnected(int playerId) implements GpgNetMessage {
        @Override
        public String header() {
            return "Disconnected";
        }

        @Override
        public List<Object> args() {
            return List.of(playerId);
        }
    }

    /** The game's match is over; it reported the results before this. */
    record GameEnded() implements GpgNetMessage {
        @Override
        public String header() {
            return "GameEnded";
        }

        @Override
        public List<Object> args() {
            return List.of();
        }
    }

    /** Any message without a type of its own, with its arguments as text. */
    record Raw(String header, List<Object> args) implements GpgNetMessage {}

    /** The typed message for {@code header} and its arguments as text, or a {@link Raw} one. */
    static GpgNetMessage decode(String header, List<String> args) {
        try {
            return switch (header) {
                case "HostGame" -> new HostGame(args.getFirst());
                case "GameState" ->
                    Arrays.stream(GameState.State.values())
                            .filter(s -> s.wireName.equals(args.getFirst()))
                            .findFirst()
                            .<GpgNetMessage>map(GameState::new)
                            .orElseGet(() -> raw(header, args));
                case "ClearSlot" -> new ClearSlot(Integer.parseInt(args.getFirst()));
                case "Disconnected" -> new Disconnected(Integer.parseInt(args.getFirst()));
                case "GameEnded" -> new GameEnded();
                default -> raw(header, args);
            };
        } catch (RuntimeException e) {
            // Not the arguments the type expects; keep it as it came.
            return raw(header, args);
        }
    }

    private static Raw raw(String header, List<String> args) {
        return new Raw(header, List.copyOf(args));
    }
}

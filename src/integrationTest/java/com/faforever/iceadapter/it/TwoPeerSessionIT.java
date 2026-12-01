package com.faforever.iceadapter.it;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * Two adapters and two games on one machine. No ICE servers are set, so the peers connect over host candidates
 * and the run needs no network beyond the machine itself.
 */
@Timeout(value = 120, unit = TimeUnit.SECONDS)
class TwoPeerSessionIT {

    @RegisterExtension
    final Lobby lobby = new Lobby(4711);

    @Test
    void peersConnectAndForwardGameTrafficBothWays() throws Exception {
        Player alice = lobby.player("alice").start();
        Player bob = lobby.player("bob").start();

        lobby.host(alice);
        lobby.join(bob);

        lobby.awaitTrafficBetween(alice, bob);
        // Nothing on loopback should lose a datagram once the tunnel is up.
        assertThat(alice.gapsFrom(bob)).as("gaps in traffic from bob").isZero();
        assertThat(bob.gapsFrom(alice)).as("gaps in traffic from alice").isZero();
        alice.link(bob).assertConnectedVia("host");
        bob.link(alice).assertConnectedVia("host");
    }

    /**
     * The client tells bob's adapter to join before bob's game is up. The peers connect anyway, and the adapter
     * holds the {@code JoinGame} back until the game reaches its lobby.
     */
    @Test
    void joinerConnectsBeforeItsGameIsUpAndTheGameIsToldToJoinOnceItIs() throws Exception {
        Player alice = lobby.player("alice").start();
        Player bob = lobby.player("bob").withoutGame().start();

        lobby.host(alice);
        lobby.join(bob);

        Mark beforeGame = lobby.mark();
        bob.startGame();
        bob.awaitFromGame(beforeGame, GpgNetMessage.GameState.LOBBY);

        lobby.awaitTrafficBetween(alice, bob);
        alice.link(bob).assertConnectedVia("host");
        bob.link(alice).assertConnectedVia("host");
    }
}

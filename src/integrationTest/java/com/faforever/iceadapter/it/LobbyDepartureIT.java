package com.faforever.iceadapter.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.faforever.iceadapter.it.GpgNetMessage.ClearSlot;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * A player leaves a custom game's lobby: the leaver's client closes its adapter and game, and every remaining
 * client calls {@code disconnectFromPeer}.
 *
 * <p>The mock game answers the resulting {@code DisconnectFromPeer} as FA's lobby does: {@code Disconnected} with
 * the leaver's id, on the host also {@code ClearSlot} with the leaver's slot, and it plays on with whoever
 * remains. The host gives slots in arrival order, so the second player has slot 2 and the third slot 3.
 */
@Timeout(value = 180, unit = TimeUnit.SECONDS)
class LobbyDepartureIT {

    @RegisterExtension
    final Lobby lobby = new Lobby(4713);

    @Test
    void hostDropsAJoinerWhoLeftAndAcceptsTheNextOne() throws Exception {
        Player alice = lobby.player("alice").start();
        lobby.host(alice);

        Player bob = lobby.player("bob").start();
        lobby.join(bob);
        alice.awaitTrafficFrom(bob);

        Mark beforeDeparture = lobby.mark();
        lobby.leave(bob);
        alice.awaitFromGame(beforeDeparture, new ClearSlot(2));

        // The host's lobby stays open, so the next player can take the free slot.
        assertThat(alice.game().process.isAlive())
                .as("host game after its only joiner left")
                .isTrue();
        assertThat(alice.relays()).isEmpty();

        Player carol = lobby.player("carol").start();
        lobby.join(carol);

        lobby.awaitTrafficBetween(alice, carol);
        assertThat(alice.relays()).hasSize(1);
        alice.link(carol).assertConnectedVia("host");
        carol.link(alice).assertConnectedVia("host");
    }

    @Test
    void remainingPlayersKeepTheirConnectionWhenAThirdLeaves() throws Exception {
        Player alice = lobby.player("alice").start();
        Player bob = lobby.player("bob").start();
        Player carol = lobby.player("carol").start();
        lobby.host(alice);
        lobby.join(bob);
        lobby.join(carol);

        // Every game hears from both others: a full mesh, not only links to the host.
        lobby.awaitTrafficBetween(alice, bob);
        lobby.awaitTrafficBetween(alice, carol);
        lobby.awaitTrafficBetween(bob, carol);

        Mark beforeDeparture = lobby.mark();
        lobby.leave(carol);
        alice.awaitFromGame(beforeDeparture, new ClearSlot(3));

        lobby.awaitTrafficResumes(alice, bob);
        assertThat(alice.gapsFrom(bob)).as("gaps in traffic from bob").isZero();
        assertThat(bob.gapsFrom(alice)).as("gaps in traffic from alice").isZero();
        assertThat(alice.relays()).hasSize(1);
        assertThat(bob.relays()).hasSize(1);
        alice.link(bob).assertConnectedVia("host");
        bob.link(alice).assertConnectedVia("host");
    }
}

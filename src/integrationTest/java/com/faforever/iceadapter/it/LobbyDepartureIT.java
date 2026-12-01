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

    private static final int VISITS = 2;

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

    /**
     * The same player joins and leaves twice, each time with a fresh adapter and game under the same id, while a
     * second joiner stays. The adapters that stay create and drop a peer for that id over and over, and each new
     * one has to come up as if it were the first.
     *
     * <p>The host never reuses a slot: carol takes slot 2, and bob slot 3 on his first visit and 4 on his second.
     */
    @Test
    void aPlayerWhoJoinsAndLeavesRepeatedlyIsConnectedEveryTime() throws Exception {
        Player alice = lobby.player("alice").start();
        Player carol = lobby.player("carol").start();
        lobby.host(alice);
        lobby.join(carol);
        lobby.awaitTrafficBetween(alice, carol);

        Player bob = lobby.player("bob").start();
        for (int visit = 1; visit <= VISITS; visit++) {
            if (visit > 1) {
                bob = lobby.restart(bob);
            }
            lobby.join(bob);

            // The others' games count bob's datagrams across visits, so wait for new ones rather than a total.
            lobby.awaitTrafficResumes(alice, bob);
            lobby.awaitTrafficResumes(carol, bob);
            assertThat(alice.relays()).as("alice's relays on visit " + visit).hasSize(2);
            assertThat(carol.relays()).as("carol's relays on visit " + visit).hasSize(2);
            assertThat(bob.relays()).as("bob's relays on visit " + visit).hasSize(2);
            alice.link(bob).assertConnectedVia("host");
            bob.link(alice).assertConnectedVia("host");
            carol.link(bob).assertConnectedVia("host");
            bob.link(carol).assertConnectedVia("host");

            Mark beforeDeparture = lobby.mark();
            lobby.leave(bob);
            alice.awaitFromGame(beforeDeparture, new ClearSlot(2 + visit));

            assertThat(alice.relays()).as("alice's relays after visit " + visit).hasSize(1);
            assertThat(carol.relays()).as("carol's relays after visit " + visit).hasSize(1);
        }

        // Bob coming and going never disturbed the link between the two who stayed.
        lobby.awaitTrafficResumes(alice, carol);
        assertThat(alice.gapsFrom(carol)).as("gaps in traffic from carol").isZero();
        assertThat(carol.gapsFrom(alice)).as("gaps in traffic from alice").isZero();
        alice.link(carol).assertConnectedVia("host");
        carol.link(alice).assertConnectedVia("host");
    }

    /**
     * The client asks to disconnect from a player the adapter has no peer for, such as one that left before its
     * connection was set up. The game still gets the {@code DisconnectFromPeer}, and the peers that exist stay.
     */
    @Test
    void disconnectFromAPlayerWithoutAPeerLeavesTheOthersAlone() throws Exception {
        Player alice = lobby.player("alice").start();
        Player bob = lobby.player("bob").start();
        lobby.host(alice);
        lobby.join(bob);
        alice.awaitTrafficFrom(bob);

        int stranger = 99;
        Mark beforeDisconnect = lobby.mark();
        alice.adapter().control.disconnectFromPeer(stranger);

        alice.awaitFromGame(beforeDisconnect, new GpgNetMessage.Disconnected(stranger));
        lobby.awaitTrafficResumes(alice, bob);
        assertThat(alice.relays()).hasSize(1);
        alice.link(bob).assertConnectedVia("host");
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

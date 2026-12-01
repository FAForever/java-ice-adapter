package com.faforever.iceadapter.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.faforever.iceadapter.it.GpgNetMessage.ClearSlot;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * Four adapters and four games on one machine, connected over host candidates: the smallest lobby in which a
 * joiner has to offer to more than one player besides the host, and in which a departure still leaves a mesh behind.
 */
@Timeout(value = 180, unit = TimeUnit.SECONDS)
class FourPlayerSessionIT {

    @RegisterExtension
    final Lobby lobby = new Lobby(4715);

    @Test
    void everyPlayerConnectsToEveryOtherAndForwardsGameTraffic() throws Exception {
        List<Player> players = startAndJoin("alice", "bob", "carol", "dave");

        assertFullMesh(players);
    }

    /** The host gives slots in arrival order, so bob, the first joiner, has slot 2. */
    @Test
    void remainingThreeKeepTheirMeshWhenAJoinerLeaves() throws Exception {
        List<Player> players = startAndJoin("alice", "bob", "carol", "dave");
        Player alice = players.get(0);
        Player bob = players.get(1);
        awaitTrafficBetweenAll(players);

        Mark beforeDeparture = lobby.mark();
        lobby.leave(bob);
        alice.awaitFromGame(beforeDeparture, new ClearSlot(2));

        List<Player> remaining = List.of(alice, players.get(2), players.get(3));
        for (Player a : remaining) {
            for (Player b : remaining) {
                if (a != b) {
                    a.awaitMoreTrafficFrom(b);
                }
            }
        }
        assertFullMesh(remaining);
    }

    /** Starts one player per login, the first hosting and the others joining in order. */
    private List<Player> startAndJoin(String... logins) throws Exception {
        List<Player> players = new ArrayList<>();
        for (String login : logins) {
            players.add(lobby.player(login).start());
        }
        lobby.host(players.getFirst());
        for (Player joiner : players.subList(1, players.size())) {
            lobby.join(joiner);
        }
        return players;
    }

    private void awaitTrafficBetweenAll(List<Player> players) throws Exception {
        for (int i = 0; i < players.size(); i++) {
            for (int j = i + 1; j < players.size(); j++) {
                lobby.awaitTrafficBetween(players.get(i), players.get(j));
            }
        }
    }

    /**
     * Every game hears from every other without a lost datagram, and every adapter has exactly one connected peer
     * per other player, offered by the side the lobby told to.
     */
    private void assertFullMesh(List<Player> players) throws Exception {
        awaitTrafficBetweenAll(players);
        for (Player local : players) {
            assertThat(local.relays()).as(local.login() + ": relays").hasSize(players.size() - 1);
            for (Player remote : players) {
                if (local == remote) {
                    continue;
                }
                // Nothing on loopback should lose a datagram once the tunnel is up.
                assertThat(local.gapsFrom(remote))
                        .as("gaps in traffic from " + remote.login() + " at " + local.login())
                        .isZero();
                local.link(remote).assertConnectedVia("host");
            }
        }
    }
}

package com.faforever.iceadapter.it;

import com.faforever.iceadapter.it.NetworkLab.Nat;
import com.faforever.iceadapter.it.NetworkLab.PublicStun;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The adapter pings its TURN servers once when it gets them and prefers those below {@code --acceptable-latency}
 * (250 ms); if none is that fast, it uses all of them. The public STUN servers it always adds must not count as fast
 * TURN servers: they once did, so a player whose one ping to the TURN server came back above 250 ms (far away, a busy
 * line at adapter start, one spike, a lost and retried ping) had no TURN server for the whole session, and a pair that
 * needs TURN never connected. Two players behind symmetric NATs, which need TURN; public STUN servers reachable; a
 * {@code ping} that reports a fixed round trip. Runs in the network lab ({@link NetworkLab}).
 */
@Tag("netlab")
@Timeout(value = 4, unit = TimeUnit.MINUTES)
class TurnLatencyFilterIT {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(90);

    @RegisterExtension
    final Lobby lobby = new Lobby(4732);

    /** The round trip the adapters' ping reports for the TURN server, in ms; below the 250 ms limit. */
    @ParameterizedTest(name = "ping reports {0} ms")
    @ValueSource(ints = {100, 240})
    void playersWhoNeedTurnConnect(int pingMillis) throws Exception {
        connect(pingMillis);
    }

    /**
     * A ping above the 250 ms limit to the only TURN server: 300 ms (a far-away player or a spike), and 1200 ms (a lost
     * ping that was retried, as seen at 15 % loss). The TURN server is still used, as no faster one exists.
     */
    @ParameterizedTest(name = "ping reports {0} ms")
    @ValueSource(ints = {300, 1200})
    void playersWhoNeedTurnConnectDespiteASlowPingToIt(int pingMillis) throws Exception {
        connect(pingMillis);
    }

    private void connect(int pingMillis) throws Exception {
        NetworkLab lab = lobby.networkLab();
        lab.publicStunServers(PublicStun.REACHABLE);
        lab.pingReports(Duration.ofMillis(pingMillis));
        Player alice = lobby.player("alice")
                .at(lab.site("alice", Nat.SYMMETRIC))
                .iceServer(lab.iceServer())
                .start();
        Player bob = lobby.player("bob")
                .at(lab.site("bob", Nat.SYMMETRIC))
                .iceServer(lab.iceServer())
                .start();
        lobby.host(alice);

        lobby.join(bob, CONNECT_TIMEOUT);
        lobby.awaitTrafficBetween(alice, bob);
    }
}

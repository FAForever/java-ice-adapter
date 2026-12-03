package com.faforever.iceadapter.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.faforever.iceadapter.it.NetworkLab.Nat;
import com.faforever.iceadapter.it.NetworkLab.PublicStun;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * The adapter always adds three public STUN servers (Cloudflare, Google, sipgate) to the ones the client gives it,
 * and waits for gathering at most 5 s. Whether a player's network answers them, fails them at once, or drops them in
 * silence decides how long gathering takes. Two players behind home routers, with FAF's TURN server (the lab's
 * coturn) reachable throughout. Each run writes how long the link took to {@code connect-time.txt}.
 */
@Tag("netlab")
@Timeout(value = 5, unit = TimeUnit.MINUTES)
class PublicStunIT {

    /** Generous: a real client gives up long before, but the question here is whether it connects at all. */
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(120);

    @RegisterExtension
    final Lobby lobby = new Lobby(4722);

    @Test
    void connectsWhenThePublicStunServersAnswer() throws Exception {
        assertConnects(PublicStun.REACHABLE);
    }

    @Test
    void connectsWhenThePublicStunServersDoNotResolve() throws Exception {
        assertConnects(PublicStun.UNRESOLVABLE);
    }

    /** A firewall that drops the STUN servers' packets without a word, as some corporate and school networks do. */
    @Test
    void connectsWhenThePublicStunServersAreBlackholed() throws Exception {
        assertConnects(PublicStun.BLACKHOLED);
    }

    /** Only Google's server dropped, as in a country that blocks Google. */
    @Test
    void connectsWhenOnlyGooglesStunServerIsBlackholed() throws Exception {
        assertConnects(PublicStun.GOOGLE_BLACKHOLED);
    }

    private void assertConnects(PublicStun publicStun) throws Exception {
        NetworkLab lab = lobby.networkLab();
        lab.publicStunServers(publicStun);
        Player alice = lobby.player("alice")
                .at(lab.site("alice", Nat.HOME_ROUTER))
                .iceServer(lab.iceServer())
                .start();
        Player bob = lobby.player("bob")
                .at(lab.site("bob", Nat.HOME_ROUTER))
                .iceServer(lab.iceServer())
                .start();
        lobby.host(alice);

        long start = System.nanoTime();
        try {
            lobby.join(bob, CONNECT_TIMEOUT);
        } finally {
            Duration took = Duration.ofNanos(System.nanoTime() - start);
            Files.writeString(
                    lobby.logDir().resolve("connect-time.txt"),
                    publicStun + ": link up after " + took.toMillis() + " ms (or gave up)\n",
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        }
        lobby.awaitTrafficBetween(alice, bob);
        assertThat(alice.link(bob).selectedPair()).isNotNull();
    }
}

package com.faforever.iceadapter.it;

import com.faforever.iceadapter.it.NetworkLab.Direction;
import com.faforever.iceadapter.it.NetworkLab.Impairment;
import com.faforever.iceadapter.it.NetworkLab.Nat;
import com.faforever.iceadapter.it.NetworkLab.Site;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * Links that are up, but badly: one direction dead while the other works (an upload saturated by another program,
 * a provider's one-way fault), bufferbloat, Wi-Fi that drops out for a second every few seconds, a link that flaps,
 * heavy loss while connecting. Two players behind home routers; alice hosts, so she offers and runs the echo check
 * that notices a dead link. Runs in the network lab ({@link NetworkLab}).
 */
@Tag("netlab")
@Timeout(value = 6, unit = TimeUnit.MINUTES)
class UnstableLinkIT {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(60);

    /** The adapter's default {@code --echo-timeout-ms}. */
    private static final Duration ECHO_TIMEOUT = Duration.ofSeconds(10);

    /** How long a link may take to carry game traffic again once the network is fine. */
    private static final Duration RECOVERY = Duration.ofSeconds(90);

    @RegisterExtension
    final Lobby lobby = new Lobby(4721);

    @Test
    void offererWhoseUploadDiesForTwentySecondsGetsTheConnectionBack() throws Exception {
        Pair pair = connect();

        pair.aliceSite.uplink().cut(Direction.UPLOAD);
        Thread.sleep(ECHO_TIMEOUT.multipliedBy(2).toMillis());
        pair.aliceSite.uplink().restore(Direction.UPLOAD);

        awaitTrafficBothWays(pair, RECOVERY);
    }

    @Test
    void answererWhoseUploadDiesForTwentySecondsGetsTheConnectionBack() throws Exception {
        Pair pair = connect();

        pair.bobSite.uplink().cut(Direction.UPLOAD);
        Thread.sleep(ECHO_TIMEOUT.multipliedBy(2).toMillis());
        pair.bobSite.uplink().restore(Direction.UPLOAD);

        awaitTrafficBothWays(pair, RECOVERY);
    }

    @Test
    void answererWhoseDownloadDiesForTwentySecondsGetsTheConnectionBack() throws Exception {
        Pair pair = connect();

        pair.bobSite.uplink().cut(Direction.DOWNLOAD);
        Thread.sleep(ECHO_TIMEOUT.multipliedBy(2).toMillis());
        pair.bobSite.uplink().restore(Direction.DOWNLOAD);

        awaitTrafficBothWays(pair, RECOVERY);
    }

    @Test
    void oneWayOutageShorterThanTheEchoTimeoutLeavesTheConnectionAlone() throws Exception {
        Pair pair = connect();

        Mark before = lobby.mark();
        pair.bobSite.uplink().cut(Direction.UPLOAD);
        Thread.sleep(ECHO_TIMEOUT.dividedBy(2).toMillis());
        pair.bobSite.uplink().restore(Direction.UPLOAD);

        awaitTrafficBothWays(pair, Lobby.TIMEOUT);
        pair.assertNoConnectionLostSince(before);
    }

    /** A saturated upload queues seconds of packets: everything arrives, late. */
    @Test
    void bufferbloatOfThreeSecondsLeavesTheConnectionAlone() throws Exception {
        Pair pair = connect();

        Mark before = lobby.mark();
        pair.aliceSite.uplink().impair(Direction.UPLOAD, Impairment.of(Duration.ofSeconds(6), 0));
        keepForwarding(pair, Duration.ofSeconds(30));
        pair.aliceSite.uplink().impair(Direction.UPLOAD, Impairment.NONE);

        awaitTrafficBothWays(pair, Lobby.TIMEOUT);
        pair.assertNoConnectionLostSince(before);
    }

    /** Wi-Fi that drops out for 1.5 s every 5 s, for a minute. */
    @Test
    void shortDropoutsEveryFewSecondsLeaveTheConnectionAlone() throws Exception {
        Pair pair = connect();

        Mark before = lobby.mark();
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (System.nanoTime() < deadline) {
            pair.aliceSite.cut();
            Thread.sleep(1500);
            pair.aliceSite.restore();
            Thread.sleep(3500);
        }

        awaitTrafficBothWays(pair, Lobby.TIMEOUT);
        pair.assertNoConnectionLostSince(before);
    }

    /**
     * Down for longer than the echo timeout, up for a few seconds, down again: every reconnect starts while the link
     * still flaps, and the adapter falls back from host to srflx to relay candidates on repeated attempts. Once the
     * link holds, the connection has to come back.
     */
    @Test
    void linkThatFlapsForAMinuteSettlesIntoAWorkingConnection() throws Exception {
        Pair pair = connect();

        for (int flap = 0; flap < 4; flap++) {
            pair.aliceSite.cut();
            Thread.sleep(ECHO_TIMEOUT.plusSeconds(2).toMillis());
            pair.aliceSite.restore();
            Thread.sleep(4000);
        }

        awaitTrafficBothWays(pair, RECOVERY);
    }

    /** alice's link is dead while bob joins; she has to keep offering until it is back. */
    @Test
    void joinWhileTheOfferersLinkIsDownConnectsOnceItIsBack() throws Exception {
        NetworkLab lab = lobby.networkLab();
        Site aliceSite = lab.site("alice", Nat.HOME_ROUTER);
        Site bobSite = lab.site("bob", Nat.HOME_ROUTER);
        Player alice =
                lobby.player("alice").at(aliceSite).iceServer(lab.iceServer()).start();
        Player bob = lobby.player("bob").at(bobSite).iceServer(lab.iceServer()).start();
        lobby.host(alice);

        aliceSite.cut();
        Mark beforeJoin = lobby.mark();
        // Not lobby.join(), which waits for the link: it cannot come up yet.
        lobby.joinWithoutWaiting(bob);
        Thread.sleep(Duration.ofSeconds(30).toMillis());
        aliceSite.restore();

        Pair pair = new Pair(alice, bob, aliceSite, bobSite);
        alice.link(bob).awaitUp(beforeJoin, RECOVERY);
        bob.link(alice).awaitUp(beforeJoin, RECOVERY);
        awaitTrafficBothWays(pair, Lobby.TIMEOUT);
    }

    /** 15 % loss each way on both links from the start: ICE has to get through anyway. */
    @Test
    void connectsAndForwardsOverHeavilyLossyLinks() throws Exception {
        NetworkLab lab = lobby.networkLab();
        Site aliceSite = lab.site("alice", Nat.HOME_ROUTER);
        Site bobSite = lab.site("bob", Nat.HOME_ROUTER);
        aliceSite.impair(Impairment.of(Duration.ofMillis(60), 15));
        bobSite.impair(Impairment.of(Duration.ofMillis(60), 15));
        Pair pair = connect(lab, aliceSite, bobSite);

        Mark connected = lobby.mark();
        keepForwarding(pair, Duration.ofSeconds(60));
        pair.assertNoConnectionLostSince(connected);
    }

    private record Pair(Player alice, Player bob, Site aliceSite, Site bobSite) {

        void assertNoConnectionLostSince(Mark since) throws Exception {
            alice.assertNoConnectionLostSince(since);
            bob.assertNoConnectionLostSince(since);
        }
    }

    private Pair connect() throws Exception {
        NetworkLab lab = lobby.networkLab();
        return connect(lab, lab.site("alice", Nat.HOME_ROUTER), lab.site("bob", Nat.HOME_ROUTER));
    }

    private Pair connect(NetworkLab lab, Site aliceSite, Site bobSite) throws Exception {
        Player alice =
                lobby.player("alice").at(aliceSite).iceServer(lab.iceServer()).start();
        Player bob = lobby.player("bob").at(bobSite).iceServer(lab.iceServer()).start();
        lobby.host(alice);
        lobby.join(bob, CONNECT_TIMEOUT);
        lobby.awaitTrafficBetween(alice, bob);
        return new Pair(alice, bob, aliceSite, bobSite);
    }

    /** Waits up to {@code timeout} until each game has heard 20 more datagrams from the other than it had. */
    private static void awaitTrafficBothWays(Pair pair, Duration timeout) throws Exception {
        long aliceHad = pair.alice().game().trafficFrom(pair.bob().id());
        long bobHad = pair.bob().game().trafficFrom(pair.alice().id());
        pair.alice().game().awaitTrafficFrom(pair.bob().id(), aliceHad + 20, timeout);
        pair.bob().game().awaitTrafficFrom(pair.alice().id(), bobHad + 20, timeout);
    }

    private static void keepForwarding(Pair pair, Duration duration) throws Exception {
        long deadline = System.nanoTime() + duration.toNanos();
        while (System.nanoTime() < deadline) {
            awaitTrafficBothWays(pair, Lobby.TIMEOUT);
            Thread.sleep(5000);
        }
    }
}

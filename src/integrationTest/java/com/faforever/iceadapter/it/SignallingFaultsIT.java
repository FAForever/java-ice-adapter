package com.faforever.iceadapter.it;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * Signalling messages that are lost or late between two adapters, and how the offerer recovers: it waits 6 s for an
 * answer to its offer, then gives up on the attempt and offers again 5 s later. The answerer never retries on its own;
 * a new offer replaces whatever it was doing.
 *
 * <p>Once the answerer has made a connection attempt, its reconnect escalation stops offering and accepting host
 * candidates for two minutes. Where host candidates are all there is, it falls back to them rather than answer with
 * none; the same recoveries are also checked through coturn, in the tests that carry the {@code turn} tag.
 */
@Timeout(value = 120, unit = TimeUnit.SECONDS)
class SignallingFaultsIT {

    // The offerer's 6 s wait for an answer, the 5 s before it offers again, and the connection itself.
    private static final Duration RE_OFFER = Duration.ofSeconds(45);

    // Longer than the offerer waits for an answer.
    private static final Duration SERVER_LAG = Duration.ofSeconds(8);

    @RegisterExtension
    final Lobby lobby = new Lobby(4716);

    @Test
    void offererOffersAgainWhenItsOfferIsLost() throws Exception {
        Player alice = lobby.player("alice").start();
        Player bob = lobby.player("bob").start();
        lobby.host(alice);

        lobby.signallingFaults().dropNext(alice, bob, 1);
        long start = System.nanoTime();
        lobby.join(bob, RE_OFFER);

        // The first wait (6 s) plus the pause (5 s) and connecting: a lost offer must not cost a longer wait.
        assertThat(Duration.ofNanos(System.nanoTime() - start))
                .as("link up after the lost offer")
                .isLessThan(Duration.ofSeconds(20));
        assertThat(lobby.signallingFaults().sent(alice, bob))
                .as("offers from alice")
                .isGreaterThanOrEqualTo(2);
        lobby.awaitTrafficBetween(alice, bob);
        alice.link(bob).assertConnectedVia("host");
        bob.link(alice).assertConnectedVia("host");
    }

    /**
     * The server may still relay a message from a player the client has already told its adapter to disconnect
     * from. It must not bring the peer back.
     */
    @Test
    void iceMessageForAPeerThatWasDroppedIsIgnored() throws Exception {
        Player alice = lobby.player("alice").start();
        Player bob = lobby.player("bob").start();
        lobby.host(alice);
        lobby.join(bob);
        alice.awaitTrafficFrom(bob);
        String bobsAnswer = bob.adapter()
                .events
                .await(
                        Mark.START.of(bob.adapter()),
                        AdapterEvent.IceMessage.class,
                        message -> message.remoteId() == alice.id(),
                        "bob's answer to alice",
                        Lobby.TIMEOUT)
                .payload();

        Mark beforeDisconnect = lobby.mark();
        alice.adapter().control.disconnectFromPeer(bob.id());
        alice.link(bob).awaitDown(beforeDisconnect);
        alice.link(bob).awaitGone();

        alice.adapter().rpc.call("iceMsg", bob.id(), bobsAnswer);

        alice.awaitLog("Ignored the ICE message from " + bob.id() + ": there is no connection to that player");
        assertThat(alice.relays()).as("alice's relays after the late message").isEmpty();
        assertThat(alice.adapter().process.isAlive()).as("alice's adapter").isTrue();
    }

    /** Like {@link #offererOffersAgainWhenTheAnswerIsLost()}, with host candidates only: no STUN, no TURN. */
    @Test
    void offererOffersAgainWhenTheAnswerIsLostOnHostCandidatesAlone() throws Exception {
        Player alice = lobby.player("alice").start();
        Player bob = lobby.player("bob").start();
        lobby.host(alice);

        lobby.signallingFaults().dropNext(bob, alice, 1);
        lobby.join(bob, RE_OFFER);

        assertThat(lobby.signallingFaults().sent(alice, bob))
                .as("offers from alice")
                .isGreaterThanOrEqualTo(2);
        lobby.awaitTrafficBetween(alice, bob);
        alice.link(bob).assertConnectedVia("host");
        bob.link(alice).assertConnectedVia("host");
    }

    /** Like {@link #connectionComesUpAfterTheOfferWasHeldBackByALagSpike()}, with host candidates only. */
    @Test
    void connectionComesUpAfterALagSpikeOnHostCandidatesAlone() throws Exception {
        Player alice = lobby.player("alice").start();
        Player bob = lobby.player("bob").start();
        lobby.host(alice);

        lobby.signallingFaults().delayNext(alice, bob, SERVER_LAG);
        lobby.join(bob, RE_OFFER);

        assertThat(lobby.signallingFaults().sent(alice, bob))
                .as("offers from alice")
                .isGreaterThanOrEqualTo(2);
        lobby.awaitTrafficBetween(alice, bob);
        alice.link(bob).assertConnectedVia("host");
        bob.link(alice).assertConnectedVia("host");
    }

    /**
     * The answer is lost after the answerer has started checking against the offer. The offerer offers again, and
     * the answerer drops its attempt for the new offer.
     */
    @Test
    @Tag("turn")
    void offererOffersAgainWhenTheAnswerIsLost() throws Exception {
        CoturnServer coturn = lobby.coturn();
        Player alice = lobby.player("alice").relayOnlyThrough(coturn).start();
        Player bob = lobby.player("bob").relayOnlyThrough(coturn).start();
        lobby.host(alice);

        lobby.signallingFaults().dropNext(bob, alice, 1);
        lobby.join(bob, RE_OFFER);

        assertThat(lobby.signallingFaults().sent(alice, bob))
                .as("offers from alice")
                .isGreaterThanOrEqualTo(2);
        lobby.awaitTrafficBetween(alice, bob);
        alice.link(bob).assertConnectedVia("relay");
        bob.link(alice).assertConnectedVia("relay");
    }

    /**
     * A lag spike on the server holds the offer back longer than the offerer waits for an answer. The late offer
     * still reaches the answerer, whose answer then comes back to an offerer that has given up on it, and the
     * offerer's next offer has to replace the answerer's attempt.
     */
    @Test
    @Tag("turn")
    void connectionComesUpAfterTheOfferWasHeldBackByALagSpike() throws Exception {
        CoturnServer coturn = lobby.coturn();
        Player alice = lobby.player("alice").relayOnlyThrough(coturn).start();
        Player bob = lobby.player("bob").relayOnlyThrough(coturn).start();
        lobby.host(alice);

        lobby.signallingFaults().delayNext(alice, bob, SERVER_LAG);
        lobby.join(bob, RE_OFFER);

        assertThat(lobby.signallingFaults().sent(alice, bob))
                .as("offers from alice")
                .isGreaterThanOrEqualTo(2);
        lobby.awaitTrafficBetween(alice, bob);
        alice.link(bob).assertConnectedVia("relay");
        bob.link(alice).assertConnectedVia("relay");
    }
}

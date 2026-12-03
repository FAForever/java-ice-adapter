package com.faforever.iceadapter.it;

import com.faforever.iceadapter.it.NetworkLab.Impairment;
import com.faforever.iceadapter.it.NetworkLab.Nat;
import com.faforever.iceadapter.it.NetworkLab.Site;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.RepetitionInfo;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * A measurement, not a check: how often two players behind home routers, who can connect directly, end up relayed
 * through TURN when their links lose a little, because the adapter nominates whichever pair is validated first. Never
 * fails on the pair; each repetition appends its selected pair to {@code NominationRaceIT-summary.txt} in the
 * integration test log directory. {@code -Pit.nominationRace.lossPercent=N} sets the loss (default 2). Runs in the
 * network lab ({@link NetworkLab}), and only with {@code -PnetlabSlow}.
 */
@Tag("netlab")
@Tag("slow")
@Timeout(value = 3, unit = TimeUnit.MINUTES)
class NominationRaceIT {

    private static final double LOSS = Double.parseDouble(System.getProperty("nominationRace.lossPercent", "2"));

    @RegisterExtension
    final Lobby lobby = new Lobby(4728);

    @RepeatedTest(20)
    void homeRoutersOnLossyLinks(RepetitionInfo repetition) throws Exception {
        NetworkLab lab = lobby.networkLab();
        Site aliceSite = lab.site("alice", Nat.HOME_ROUTER);
        Site bobSite = lab.site("bob", Nat.HOME_ROUTER);
        aliceSite.impair(Impairment.of(Duration.ofMillis(80), LOSS));
        bobSite.impair(Impairment.of(Duration.ofMillis(80), LOSS));
        Player alice =
                lobby.player("alice").at(aliceSite).iceServer(lab.iceServer()).start();
        Player bob = lobby.player("bob").at(bobSite).iceServer(lab.iceServer()).start();
        lobby.host(alice);
        lobby.join(bob, Duration.ofSeconds(60));

        Link.SelectedPair pair = alice.link(bob).selectedPair();
        Path summary = Path.of(System.getProperty("integrationTest.logDir", "build/integration-test-logs"))
                .resolve("NominationRaceIT-summary.txt");
        Files.writeString(
                summary,
                "loss " + LOSS + " %, repetition " + repetition.getCurrentRepetition() + ": "
                        + (pair.relayed() ? "RELAYED " : "direct  ") + pair.localType() + " <-> " + pair.remoteType()
                        + "\n",
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND);
    }
}

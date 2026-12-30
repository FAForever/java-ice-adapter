package com.faforever.iceadapter;

import static com.tngtech.archunit.base.DescribedPredicate.describe;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.Architectures.layeredArchitecture;

import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Set;

/** Rules for the adapter's own code, checked on its compiled classes. Libraries are not checked. */
@AnalyzeClasses(packages = "com.faforever.iceadapter", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    private static final Set<String> REVERSE_LOOKUPS = Set.of("getHostName", "getCanonicalHostName");

    @ArchTest
    static final ArchRule noReverseDnsLookups = noClasses()
            .should()
            .accessTargetWhere(describe("a reverse DNS lookup", ArchitectureTest::isReverseLookup))
            .because("it can block for seconds when the player's DNS server does not answer;"
                    + " use InetSocketAddress.getHostString(), InetAddress.getHostAddress() or LogAddresses.of()");

    /** The dependencies between the packages as CLAUDE.md lists them; keep both in step. */
    @ArchTest
    static final ArchRule packageDependencies = layeredArchitecture()
            .consideringOnlyDependenciesInLayers()
            .layer("root")
            .definedBy("com.faforever.iceadapter")
            .layer("app")
            .definedBy("com.faforever.iceadapter.app..")
            .layer("client")
            .definedBy("com.faforever.iceadapter.client..")
            .layer("config")
            .definedBy("com.faforever.iceadapter.config..")
            .layer("diagnostics")
            .definedBy("com.faforever.iceadapter.diagnostics..")
            .layer("game")
            .definedBy("com.faforever.iceadapter.game..")
            .layer("ice4j")
            .definedBy("com.faforever.iceadapter.ice4j..")
            .layer("model")
            .definedBy("com.faforever.iceadapter.model..")
            .layer("peer")
            .definedBy("com.faforever.iceadapter.peer..")
            .layer("port")
            .definedBy("com.faforever.iceadapter.port..")
            .layer("util")
            .definedBy("com.faforever.iceadapter.util..")
            .whereLayer("root")
            .mayOnlyAccessLayers("app")
            .whereLayer("client")
            .mayOnlyAccessLayers("config", "ice4j", "model", "port", "util")
            .whereLayer("diagnostics")
            .mayOnlyAccessLayers("config", "model", "port", "util")
            .whereLayer("game")
            .mayOnlyAccessLayers("config", "model", "port", "util")
            .whereLayer("peer")
            .mayOnlyAccessLayers("config", "ice4j", "model", "port", "util")
            .whereLayer("ice4j")
            .mayOnlyAccessLayers("model", "port", "util")
            .whereLayer("config")
            .mayOnlyAccessLayers("util")
            .whereLayer("port")
            .mayOnlyAccessLayers("model")
            .whereLayer("model")
            .mayNotAccessAnyLayer()
            .whereLayer("util")
            .mayNotAccessAnyLayer()
            .ensureAllClassesAreContainedInArchitecture();

    private static boolean isReverseLookup(JavaAccess<?> access) {
        // The owner is the type the call is made on, e.g. ice4j's TransportAddress, so subclasses count too
        JavaClass owner = access.getTargetOwner();
        return REVERSE_LOOKUPS.contains(access.getName())
                && (owner.isAssignableTo(InetSocketAddress.class) || owner.isAssignableTo(InetAddress.class));
    }
}

package com.faforever.iceadapter.ice4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class IceServerRegistryTest {

    private static final Map<String, Object> TURN_SERVER = Map.of(
            "urls", List.of("turn://203.0.113.2:3478", "stun://203.0.113.2:3478"),
            "username", "user",
            "credential", "secret");

    @Test
    void isEmptyUntilTheClientSetsServers() {
        IceServerRegistry registry = new IceServerRegistry(0, Runnable::run);

        assertTrue(registry.get().isEmpty());
        assertEquals(0, registry.addressCount());
    }

    @Test
    void addsThePublicStunServersToThoseOfTheClient() {
        IceServerRegistry registry = new IceServerRegistry(0, Runnable::run);

        registry.set(List.of(TURN_SERVER));

        List<IceServer> servers = registry.get();
        assertEquals(4, servers.size());
        assertEquals(
                1, servers.stream().filter(s -> !s.turnAddresses().isEmpty()).count());
        assertEquals(3 + 2, registry.addressCount());
    }

    @Test
    void replacesTheListAsAWholeAndLeavesAnEarlierOneUnchanged() {
        IceServerRegistry registry = new IceServerRegistry(0, Runnable::run);
        registry.set(List.of(TURN_SERVER));
        List<IceServer> before = registry.get();

        registry.set(List.of());

        assertEquals(4, before.size());
        assertEquals(3, registry.get().size());
        assertThrows(UnsupportedOperationException.class, () -> before.clear());
        assertSame(registry.get(), registry.get());
    }
}

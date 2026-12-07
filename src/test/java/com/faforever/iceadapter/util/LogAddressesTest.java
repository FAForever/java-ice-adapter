package com.faforever.iceadapter.util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class LogAddressesTest {

    @Test
    void publicIpv4AddressShowsOnlyItsNetwork() throws Exception {
        assertEquals("86.131.53.0/24:6228", LogAddresses.of(socket("86.131.53.140", 6228)));
    }

    @Test
    void publicIpv6AddressShowsOnlyItsNetwork() throws Exception {
        assertEquals("[2a02:810d:0:0:0:0:0:0/32]:6119", LogAddresses.of(socket("2a02:810d:4b80:1::23", 6119)));
    }

    @Test
    void ipv6LinkLocalAddressShowsOnlyItsNetwork() throws Exception {
        // Its interface id may come from the MAC address
        assertEquals("[fe80:0:0:0:0:0:0:0/32]:6119", LogAddresses.of(socket("fe80::ba4c:c2e:5d95:2dde", 6119)));
    }

    @ParameterizedTest
    @CsvSource({
        "192.168.0.174, 192.168.0.174:6000",
        "10.1.2.3, 10.1.2.3:6000",
        "172.16.5.6, 172.16.5.6:6000",
        "169.254.1.2, 169.254.1.2:6000",
        "100.101.102.103, 100.101.102.103:6000",
        "127.0.0.1, 127.0.0.1:6000",
        "0.0.0.0, 0.0.0.0:6000",
        "::1, [0:0:0:0:0:0:0:1]:6000",
    })
    void addressThatSaysNothingAboutWhereThePlayerIsShowsInFull(String ip, String expected) throws Exception {
        assertEquals(expected, LogAddresses.of(socket(ip, 6000)));
    }

    @Test
    void addressesJustOutsideThePrivateRangesShowOnlyTheirNetwork() throws Exception {
        assertEquals("100.128.0.0/24:6000", LogAddresses.of(socket("100.128.0.9", 6000)));
        assertEquals("172.32.1.0/24:6000", LogAddresses.of(socket("172.32.1.9", 6000)));
    }

    @Test
    void unresolvedAddressShowsItsHostName() {
        assertEquals(
                "turn.example.com:3478", LogAddresses.of(InetSocketAddress.createUnresolved("turn.example.com", 3478)));
    }

    @Test
    void nullStaysNull() {
        assertEquals("null", LogAddresses.of(null));
    }

    private static InetSocketAddress socket(String ip, int port) throws Exception {
        return new InetSocketAddress(InetAddress.getByName(ip), port);
    }
}

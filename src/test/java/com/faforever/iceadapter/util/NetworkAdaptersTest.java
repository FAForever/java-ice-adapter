package com.faforever.iceadapter.util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.faforever.iceadapter.util.NetworkAdapters.Adapter;
import java.net.InetAddress;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class NetworkAdaptersTest {

    @Test
    void ipv4AddressBecomesItsNetwork() throws Exception {
        assertEquals("192.168.1.0/24", NetworkAdapters.prefix(InetAddress.getByName("192.168.1.23"), 24));
        assertEquals("10.0.0.0/8", NetworkAdapters.prefix(InetAddress.getByName("10.20.30.40"), 8));
        assertEquals("100.64.0.0/10", NetworkAdapters.prefix(InetAddress.getByName("100.101.102.103"), 10));
    }

    @Test
    void ipv6AddressBecomesItsNetwork() throws Exception {
        assertEquals(
                "2001:db8:1:2:0:0:0:0/64", NetworkAdapters.prefix(InetAddress.getByName("2001:db8:1:2:a:b:c:d"), 64));
        assertEquals("fe80:0:0:0:0:0:0:0/64", NetworkAdapters.prefix(InetAddress.getByName("fe80::1234:5678"), 64));
    }

    @Test
    void aPrefixOutOfRangeIsClamped() throws Exception {
        assertEquals("192.168.1.23/32", NetworkAdapters.prefix(InetAddress.getByName("192.168.1.23"), 40));
        assertEquals("0.0.0.0/0", NetworkAdapters.prefix(InetAddress.getByName("192.168.1.23"), -1));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "VirtualBox Host-Only Ethernet Adapter",
                "VirtualBox Host-Only Ethernet Adapter #2",
                "VMware Virtual Ethernet Adapter for VMnet8",
                "Hyper-V Virtual Ethernet Adapter",
                "vEthernet (WSL)",
                "vEthernet (Default Switch)",
                "Bluetooth Device (Personal Area Network)",
                "Microsoft Wi-Fi Direct Virtual Adapter #2",
                "Npcap Loopback Adapter",
                "Teredo Tunneling Pseudo-Interface"
            })
    void windowsAdaptersOfVirtualMachinesContainersAndBluetoothAreSkipped(String displayName) {
        assertEquals(true, NetworkAdapters.skipReason(displayName, true).isPresent(), displayName);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Intel(R) Ethernet Connection (7) I219-V",
                "Realtek PCIe GbE Family Controller",
                "Intel(R) Wi-Fi 6 AX201 160MHz",
                "Radmin VPN",
                "LogMeIn Hamachi Virtual Ethernet Adapter",
                "ZeroTier Virtual Port",
                "Tailscale Tunnel",
                "WireGuard Tunnel",
                "TAP-Windows Adapter V9"
            })
    void windowsNetworkCardsAndOverlayVpnsAreKept(String displayName) {
        assertEquals(Optional.empty(), NetworkAdapters.skipReason(displayName, true), displayName);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "vboxnet0", "vmnet8", "bridge100", "awdl0", "llw0", "anpi1", "ap1", "docker0", "br-3f2a9c1d7e5b",
                "veth12ab34c", "virbr0", "podman0", "cni0", "lxcbr0", "lxdbr0", "cali1a2b3c", "flannel.1", "bnep0"
            })
    void macAndLinuxAdaptersOfVirtualMachinesContainersAndBluetoothAreSkipped(String name) {
        assertEquals(true, NetworkAdapters.skipReason(name, false).isPresent(), name);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "en0",
                "en1",
                "eth0",
                "enp3s0",
                "wlan0",
                "wlp2s0",
                "br0",
                "utun3",
                "tun0",
                "tap0",
                "wg0",
                "tailscale0",
                "ztabcdef12",
                "ham0",
                "apple0"
            })
    void macAndLinuxNetworkCardsAndOverlayVpnsAreKept(String name) {
        assertEquals(Optional.empty(), NetworkAdapters.skipReason(name, false), name);
    }

    @Test
    void anAdapterCarryingTheDefaultRouteIsKeptWhateverItsName() throws Exception {
        InetAddress uplink = InetAddress.getByName("192.168.1.23");
        Adapter external = new Adapter("eth2", "vEthernet (External)", List.of(uplink), List.of());
        Adapter wsl = new Adapter("eth3", "vEthernet (WSL)", List.of(InetAddress.getByName("172.20.0.1")), List.of());
        Adapter lan = new Adapter("eth0", "Realtek PCIe GbE Family Controller", List.of(), List.of());

        assertEquals(List.of(wsl), NetworkAdapters.toSkip(List.of(external, wsl, lan), Set.of(uplink), true));
    }

    @Test
    void nothingIsSkippedWhenTheDefaultRouteIsUnknown() throws Exception {
        Adapter bridge = new Adapter(
                "br-0123456789ab", "br-0123456789ab", List.of(InetAddress.getByName("192.168.1.23")), List.of());

        assertEquals(List.of(), NetworkAdapters.toSkip(List.of(bridge), Set.of(), false));
    }

    @Test
    void namesAreMatchedAsIce4jSeesThem() {
        Adapter windows = new Adapter("eth3", "vEthernet (WSL)", List.of(), List.of());
        Adapter linux = new Adapter("docker0", "docker0", List.of(), List.of());

        assertEquals("vEthernet (WSL)", windows.ice4jName(true));
        assertEquals("docker0", linux.ice4jName(false));
    }
}

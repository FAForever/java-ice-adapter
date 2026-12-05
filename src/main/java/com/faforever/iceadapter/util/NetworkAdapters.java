package com.faforever.iceadapter.util;

import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;

/**
 * The network adapters of this PC. Each address of an adapter that is up becomes a host candidate, and the adapter
 * gathers reflexive and relayed candidates from each, so adapters of virtual machines, containers and Bluetooth cost
 * gathering time, TURN allocations and connectivity checks, and never connect two players. Those are skipped by name.
 * Overlay VPNs (Radmin, Hamachi, ZeroTier, ...) are kept: players on the same one connect through it. Addresses are
 * logged as their network ({@code 192.168.1.0/24}) only.
 */
@Slf4j
public final class NetworkAdapters {

    /** Windows display names, which ice4j matches there: the kind of adapter, and a pattern found in the name. */
    private static final List<Rule> WINDOWS_RULES = List.of(
            new Rule("virtual machine or container", "virtualbox|vmware|hyper-v|vethernet \\("),
            new Rule("Bluetooth", "bluetooth"),
            new Rule("Windows extra", "wi-fi direct|npcap loopback|teredo|6to4|isatap"));

    /** macOS and Linux interface names, which ice4j matches there: the kind of adapter, and how the name starts. */
    private static final List<Rule> UNIX_RULES = List.of(
            new Rule("virtual machine", "^(vboxnet|vmnet|virbr|bridge)\\d"),
            new Rule("container", "^(docker|podman|cni|lxcbr|lxdbr)\\d|^(br-|veth|cali|flannel)"),
            new Rule("Bluetooth", "^bnep\\d"),
            new Rule("macOS extra", "^(awdl|llw|anpi|ap)\\d"));

    /**
     * Public addresses to find the default route with: a UDP socket connected to one sends nothing. Java cannot read
     * the routing table, so several destinations in different ranges stand in for "the internet": a route for one of
     * them alone (a VPN's split tunnel) cannot hide the adapter the others leave through.
     */
    private static final List<InetSocketAddress> PUBLIC_ADDRESSES = List.of(
            new InetSocketAddress("1.1.1.1", 53),
            new InetSocketAddress("8.8.8.8", 53),
            new InetSocketAddress("9.9.9.9", 53),
            new InetSocketAddress("208.67.222.222", 53),
            new InetSocketAddress("2606:4700:4700::1111", 53),
            new InetSocketAddress("2001:4860:4860::8888", 53),
            new InetSocketAddress("2620:fe::fe", 53));

    private NetworkAdapters() {}

    /** An adapter: its name, its display name (the same on macOS and Linux), its addresses and their networks. */
    record Adapter(String name, String displayName, List<InetAddress> addresses, List<String> networks) {
        /** The name ice4j's interface filters match against. */
        String ice4jName(boolean windows) {
            return windows ? displayName : name;
        }
    }

    private record Rule(String kind, Pattern pattern) {
        Rule(String kind, String regex) {
            this(kind, Pattern.compile(regex, Pattern.CASE_INSENSITIVE));
        }
    }

    /**
     * Logs every adapter that is up, and returns the names of those ice4j should not gather on; none if
     * {@code skipNone}.
     */
    public static List<String> logAndChooseSkipped(boolean skipNone) {
        boolean windows = isWindows();
        List<Adapter> adapters = list();
        Set<InetAddress> defaultRoute = defaultRouteAddresses();
        List<Adapter> skipped = skipNone ? List.of() : toSkip(adapters, defaultRoute, windows);
        log.info(
                skipNone
                        ? "Network adapters: gathering on all of them (--all-network-adapters)"
                        : defaultRoute.isEmpty()
                                ? "Network adapters: gathering on all of them, since none is known to carry the"
                                        + " default route"
                                : "Network adapters: skipping those of virtual machines, containers and Bluetooth"
                                        + " (--all-network-adapters keeps them)");
        for (Adapter adapter : adapters) {
            Optional<String> kind = skipReason(adapter.ice4jName(windows), windows);
            boolean carriesDefaultRoute = adapter.addresses().stream().anyMatch(defaultRoute::contains);
            String verdict;
            if (skipped.contains(adapter)) {
                verdict = "skipped, " + kind.orElseThrow();
            } else if (!skipNone && kind.isPresent() && carriesDefaultRoute) {
                verdict = "used although its name says " + kind.get() + ": the default route goes through it";
            } else {
                verdict = carriesDefaultRoute ? "used, default route" : "used";
            }
            log.info(
                    "Network adapter {} \"{}\" [{}]: {}",
                    adapter.name(),
                    adapter.displayName(),
                    String.join(", ", adapter.networks()),
                    verdict);
        }
        return skipped.stream().map(adapter -> adapter.ice4jName(windows)).toList();
    }

    /**
     * The adapters to skip: those whose name says so, unless the default route goes through them. None when the
     * default route is unknown: the one to the internet might be among them.
     */
    static List<Adapter> toSkip(List<Adapter> adapters, Set<InetAddress> defaultRoute, boolean windows) {
        if (defaultRoute.isEmpty()) {
            return List.of();
        }
        return adapters.stream()
                .filter(adapter ->
                        skipReason(adapter.ice4jName(windows), windows).isPresent())
                .filter(adapter -> adapter.addresses().stream().noneMatch(defaultRoute::contains))
                .toList();
    }

    /** What kind of adapter {@code name} belongs to, if it is one to skip. */
    static Optional<String> skipReason(String name, boolean windows) {
        return (windows ? WINDOWS_RULES : UNIX_RULES)
                .stream()
                        .filter(rule -> rule.pattern().matcher(name).find())
                        .map(Rule::kind)
                        .findFirst();
    }

    /** Adapters that are up, loopback aside: those ice4j gathers on. */
    private static List<Adapter> list() {
        List<Adapter> adapters = new ArrayList<>();
        try {
            for (NetworkInterface adapter : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (adapter.isUp() && !adapter.isLoopback()) {
                    List<InterfaceAddress> addresses = adapter.getInterfaceAddresses();
                    adapters.add(new Adapter(
                            adapter.getName(),
                            adapter.getDisplayName(),
                            addresses.stream().map(InterfaceAddress::getAddress).toList(),
                            addresses.stream()
                                    .map(address -> prefix(address.getAddress(), address.getNetworkPrefixLength()))
                                    .toList()));
                }
            }
        } catch (SocketException | NullPointerException e) {
            // getNetworkInterfaces returns null when there are none
            log.warn("Could not list the network adapters", e);
        }
        return adapters;
    }

    /** The addresses the OS sends from to the internet: those the routes to any of {@link #PUBLIC_ADDRESSES} use. */
    private static Set<InetAddress> defaultRouteAddresses() {
        Set<InetAddress> addresses = new HashSet<>();
        for (InetSocketAddress target : PUBLIC_ADDRESSES) {
            try (DatagramSocket socket = new DatagramSocket()) {
                socket.connect(target);
                InetAddress local = socket.getLocalAddress();
                if (local != null && !local.isAnyLocalAddress()) {
                    addresses.add(local);
                }
            } catch (SocketException | IllegalArgumentException e) {
                // No route for this address family
            }
        }
        return addresses;
    }

    /** The network {@code address} is in, as {@code 192.168.1.0/24}: the address with its host part zeroed. */
    static String prefix(InetAddress address, int prefixLength) {
        byte[] bytes = address.getAddress();
        int bits = Math.clamp(prefixLength, 0, bytes.length * 8);
        for (int i = 0; i < bytes.length; i++) {
            int keep = Math.clamp(bits - i * 8, 0, 8);
            bytes[i] &= (byte) (0xff << (8 - keep));
        }
        try {
            return InetAddress.getByAddress(bytes).getHostAddress() + "/" + bits;
        } catch (UnknownHostException e) {
            // Cannot happen: the bytes come from an address of the same length
            throw new IllegalStateException(e);
        }
    }

    /** As ice4j decides which name to match (HostCandidateHarvester.isInterfaceAllowed). */
    private static boolean isWindows() {
        String os = System.getProperty("os.name");
        return os == null || os.startsWith("Windows");
    }
}

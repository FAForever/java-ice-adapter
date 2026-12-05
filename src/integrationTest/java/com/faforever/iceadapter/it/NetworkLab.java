package com.faforever.iceadapter.it;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * A small internet built from Linux network namespaces, for adapters that have to connect the way players do: from
 * behind home routers and symmetric NATs, over links with latency, loss and outages, through a coturn that is the only
 * STUN and TURN server they can reach.
 *
 * <p>The internet is a bridge in namespace {@code iceit-inet} on 203.0.113.0/24 (a documentation range, which the
 * adapter treats as public). coturn sits on it at {@link #TURN_IP}. Every {@link Site} gets one public address on it: a
 * public site holds that address itself; a site behind one or more {@link Nat}s has a router namespace per NAT, the
 * outermost holding the public address. Nothing routes between private networks, so a peer behind NAT is reachable only
 * through what its NATs let back in. Namespaces have IPv6 only for {@link #dualStackSite dual-stack sites} (routed
 * by a core router, no NAT) and no DNS; the adapter's built-in public STUN servers resolve as {@link PublicStun}
 * says, by default not at all, which fails fast.
 *
 * <p>Uplinks can be impaired, cut one way or both ({@link Uplink}), addresses changed mid-game ({@link
 * Site#changePublicAddress()}, {@link Site#changeLocalAddress()}), coturn restarted ({@link #restartTurnServer}).
 *
 * <p>Needs root on Linux with {@code ip}, {@code tc}, {@code iptables}, {@code socat} and {@code turnserver}: the
 * container that {@code src/integrationTest/netlab/run.sh} starts, which sets {@code ICE_IT_NETLAB}. Everywhere else
 * the tests that use it are skipped. Get one through {@link Lobby#networkLab()}; it is torn down after the players.
 */
final class NetworkLab implements AutoCloseable {

    static final String ENABLE_ENV = "ICE_IT_NETLAB";
    static final String TURN_IP = "203.0.113.2";
    static final int TURN_PORT = 3478;

    private static final String PREFIX = "iceit-";
    private static final String INTERNET = PREFIX + "inet";
    private static final String TURN = PREFIX + "turn";
    /** Routes IPv6 between the sites' prefixes, as the internet's routers would; IPv4 needs none (one subnet). */
    private static final String CORE = PREFIX + "core";

    private static final String CORE_IPV6 = "2001:db8::1";
    private static final String BRIDGE = "inet0";
    private static final Duration COMMAND_TIMEOUT = Duration.ofSeconds(30);

    /** One NAT a site sits behind. A site can sit behind several, e.g. a home router behind a carrier's NAT. */
    enum Nat {
        /**
         * A typical home router: one public port per local port whoever it talks to (endpoint-independent mapping),
         * only answers from where it sent come back in, and unsolicited packets are dropped. UDP hole punching works
         * between two of these.
         */
        HOME_ROUTER,
        /**
         * Like {@link #HOME_ROUTER}, but without a firewall on its public side: unsolicited packets reach the router
         * itself and leave a conntrack entry behind. A peer's hole-punching packet that arrives before our own first
         * one then makes the router map our packets to that peer to a different public port, so hole punching only
         * works when our side sends first. A real variant of Linux-based routers.
         */
        OPEN_ROUTER,
        /**
         * A new public port for every remote address and port (endpoint-dependent mapping), as on some mobile and
         * carrier-grade networks. Hole punching to anything but a public peer or a full cone fails, so it needs TURN.
         */
        SYMMETRIC,
        /**
         * Everything that comes in goes to the device behind it, the "exposed host" or DMZ setting of a home router:
         * once a port is mapped, anyone can send to it (endpoint-independent filtering).
         */
        FULL_CONE,
        /**
         * A carrier's NAT (CGNAT, RFC 6598): the device behind it gets an address from 100.64.0.0/10. It maps like a
         * {@link #HOME_ROUTER} (RFC 6888 asks for endpoint-independent mapping) and drops unsolicited packets.
         */
        CARRIER_GRADE
    }

    /**
     * What an uplink does to traffic, each way: half the round trip as delay, half the jitter, and the loss. Jitter
     * reorders packets, as {@code netem} does. {@link #NONE} leaves it untouched.
     */
    record Impairment(Duration roundTrip, Duration jitter, double lossPercent) {

        static final Impairment NONE = new Impairment(Duration.ZERO, Duration.ZERO, 0);

        static Impairment of(Duration roundTrip, double lossPercent) {
            return new Impairment(roundTrip, Duration.ZERO, lossPercent);
        }

        /** {@code netem} arguments for one direction. */
        List<String> netem() {
            List<String> args = new ArrayList<>(List.of("netem"));
            if (!roundTrip.isZero()) {
                args.addAll(List.of("delay", roundTrip.dividedBy(2).toMillis() + "ms"));
                if (!jitter.isZero()) {
                    args.add(jitter.dividedBy(2).toMillis() + "ms");
                }
            }
            if (lossPercent > 0) {
                args.addAll(List.of("loss", String.format(Locale.ROOT, "%.2f%%", lossPercent)));
            }
            return args;
        }
    }

    private final Path logDir;
    private final Path commandLog;
    private final List<Site> sites = new ArrayList<>();
    private final Uplink turnUplink = new Uplink(TURN, "turn0", "turnbr");
    private ManagedProcess turnServer;
    private int turnServerStarts = 1;
    private final List<ManagedProcess> stunServers = new ArrayList<>();
    private PublicStun publicStun = PublicStun.UNRESOLVABLE;
    private Path pingDirectory;
    private Path heldPingRelease;

    private NetworkLab(Path logDir) {
        this.logDir = logDir;
        this.commandLog = logDir.resolve("network-lab-commands.log");
    }

    /** Skips the calling test outside the lab container. */
    static void requireAvailable() {
        assumeTrue(
                System.getenv(ENABLE_ENV) != null,
                "needs the network lab container (src/integrationTest/netlab/run.sh), which sets " + ENABLE_ENV);
    }

    /** Builds the internet and starts coturn on it; {@link #close()} removes everything again. */
    static NetworkLab start(Path logDir) throws Exception {
        requireAvailable();
        NetworkLab lab = new NetworkLab(logDir);
        try {
            lab.removeLeftovers();
            lab.buildInternet();
            lab.startTurnServer();
            // A steady ping keeps the TURN latency filter out of tests that are about something else; tests of the
            // ping itself call pingReports, icmpBlocked or realPing. -Pit.netlab.realPing=true gives every test the
            // real ping instead (adapters once dropped their only TURN server after one slow ping,
            // TurnLatencyFilterIT).
            if (!Boolean.getBoolean("netlab.realPing")) {
                lab.pingReports(Duration.ofMillis(50));
            }
            return lab;
        } catch (Throwable e) {
            try {
                lab.close();
            } catch (Exception cleanupFailure) {
                e.addSuppressed(cleanupFailure);
            }
            throw e;
        }
    }

    /** coturn as the client hands it to the adapter, the same way {@link CoturnServer#iceServer()} does. */
    Map<String, Object> iceServer() throws Exception {
        return CoturnServer.iceServer(TURN_IP, TURN_PORT);
    }

    /**
     * Makes the adapter's built-in public STUN servers {@code mode}. Must come before the first site, whose namespaces
     * get the matching {@code /etc/hosts}.
     */
    void publicStunServers(PublicStun mode) throws Exception {
        if (!sites.isEmpty()) {
            throw new IllegalStateException("set the public STUN servers before the first site");
        }
        publicStun = mode;
        if (mode == PublicStun.REACHABLE || mode == PublicStun.GOOGLE_BLACKHOLED) {
            createNamespace(STUN);
            new Uplink(STUN, "stun0", "stunbr").attach(STUN_IP);
            for (int port : new int[] {3478, 19302}) {
                stunServers.add(ManagedProcess.command(
                        "public-stun-" + port,
                        List.of(
                                "ip",
                                "netns",
                                "exec",
                                STUN,
                                "turnserver",
                                "-n",
                                "--stun-only",
                                "--listening-ip=" + STUN_IP,
                                "--listening-port=" + port,
                                "--pidfile=/tmp/" + STUN + "-" + port + ".pid",
                                "--log-file=stdout",
                                "--no-cli",
                                "--no-tls",
                                "--no-dtls"),
                        Map.of(),
                        logDir));
                awaitStun(STUN, STUN_IP, port, stunServers.getLast());
            }
        }
        if (mode == PublicStun.BLACKHOLED || mode == PublicStun.GOOGLE_BLACKHOLED) {
            createNamespace(VOID);
            new Uplink(VOID, "void0", "voidbr").attach(VOID_IP);
            // Answers nothing, not even an ICMP error: the sender only ever sees silence.
            inNamespace(VOID, "iptables", "-A", "INPUT", "-p", "udp", "-j", "DROP");
        }
    }

    /**
     * From now on, adapters find a {@code ping} that answers nothing and gives up after {@code timeout}, as the
     * system {@code ping} does where ICMP is blocked (Windows: 4 s for one echo). The adapter pings its TURN servers
     * once ({@code --ping-count 1}) when it gets them, and gathering waits for that. Affects adapters started after.
     */
    void icmpBlocked(Duration timeout) throws IOException {
        pingDirectory = logDir.resolve("blocked-icmp-bin");
        Files.createDirectories(pingDirectory);
        Path ping = pingDirectory.resolve("ping");
        Files.writeString(
                ping,
                "#!/bin/sh\n# A ping whose echo requests are never answered.\nsleep " + timeout.toMillis() / 1000.0
                        + "\necho \"Request timed out.\"\nexit 1\n");
        ping.toFile().setExecutable(true, false);
    }

    /**
     * From now on, adapters find a {@code ping} that answers nothing until the returned handle is closed, and then
     * gives up as a ping does where ICMP is blocked. For tests that need the adapters' pings still running at a given
     * moment, however long starting the players took. Closing the lab releases it too. Affects adapters started after.
     */
    AutoCloseable heldPing() throws IOException {
        pingDirectory = logDir.resolve("held-ping-bin");
        Files.createDirectories(pingDirectory);
        Path release = pingDirectory.resolve("release");
        Files.deleteIfExists(release);
        Path ping = pingDirectory.resolve("ping");
        Files.writeString(
                ping,
                "#!/bin/sh\n# A ping whose echo requests are never answered, until the test releases it.\n"
                        + "while [ ! -e '" + release + "' ]; do sleep 0.1; done\n"
                        + "echo \"Request timed out.\"\nexit 1\n");
        ping.toFile().setExecutable(true, false);
        heldPingRelease = release;
        return () -> releaseHeldPing(release);
    }

    private static void releaseHeldPing(Path release) throws IOException {
        if (!Files.exists(release)) {
            Files.createFile(release);
        }
    }

    /**
     * From now on, adapters find a {@code ping} that reports {@code roundTrip} for every host, in the output format of
     * Linux's ping, which the adapter parses. The adapter drops TURN servers it measures above
     * {@code --acceptable-latency} (250 ms by default). Affects adapters started after.
     */
    void pingReports(Duration roundTrip) throws IOException {
        pingDirectory = logDir.resolve("fixed-rtt-ping-bin");
        Files.createDirectories(pingDirectory);
        Path ping = pingDirectory.resolve("ping");
        double millis = roundTrip.toNanos() / 1_000_000.0;
        String rtt = String.format(Locale.ROOT, "%.3f", millis);
        Files.writeString(
                ping,
                "#!/bin/sh\n# A ping that always measures " + rtt + " ms.\n"
                        + "echo \"64 bytes from host: icmp_seq=1 ttl=64 time=" + rtt + " ms\"\n"
                        + "echo \"rtt min/avg/max/mdev = " + rtt + "/" + rtt + "/" + rtt + "/0.000 ms\"\n");
        ping.toFile().setExecutable(true, false);
    }

    /** From now on, adapters use the system's real {@code ping} (iputils in the lab image). */
    void realPing() {
        pingDirectory = null;
    }

    /** {@code /etc/hosts} for the namespaces, as {@link #publicStun} wants the STUN servers' names resolved. */
    private String hosts() {
        StringBuilder hosts = new StringBuilder("127.0.0.1 localhost\n");
        String cloudflareAndSipgate = switch (publicStun) {
            case UNRESOLVABLE -> null;
            case REACHABLE, GOOGLE_BLACKHOLED -> STUN_IP;
            case BLACKHOLED -> VOID_IP;
        };
        String google = switch (publicStun) {
            case UNRESOLVABLE -> null;
            case REACHABLE -> STUN_IP;
            case BLACKHOLED, GOOGLE_BLACKHOLED -> VOID_IP;
        };
        if (cloudflareAndSipgate != null) {
            hosts.append(cloudflareAndSipgate).append(" stun.cloudflare.com stun.sipgate.net\n");
            hosts.append(google).append(" stun.l.google.com\n");
        }
        return hosts.toString();
    }

    /**
     * Restarts coturn, down for {@code downtime}: every allocation, permission and channel binding is gone afterwards,
     * as after a maintenance restart of a real TURN server. Its log continues in {@code coturn-2.log} and so on.
     */
    void restartTurnServer(Duration downtime) throws Exception {
        turnServer.close();
        Thread.sleep(downtime.toMillis());
        turnServerStarts++;
        startTurnServer();
    }

    /** The TURN server's link to the internet, to impair or cut like a site's. */
    Uplink turnUplink() {
        return turnUplink;
    }

    /**
     * A new site on the internet, behind {@code nats} from the inside out ({@code HOME_ROUTER, CARRIER_GRADE} is a
     * home router behind a carrier's NAT); none for a public address. The player's LAN is 192.168.N.0/24, N the
     * site's number, unless it sits directly behind a {@link Nat#CARRIER_GRADE}.
     */
    Site site(String name, Nat... nats) throws Exception {
        return site(name, null, nats);
    }

    /**
     * Like {@link #site(String, Nat...)}, with the player's LAN on {@code lanPrefix}.0/24 (e.g. {@code "192.168.1"})
     * and the player at .100, so several sites can have the same LAN, as most players do.
     */
    Site site(String name, String lanPrefix, Nat... nats) throws Exception {
        Site site = new Site(name, sites.size() + 1, lanPrefix, List.of(nats), false);
        sites.add(site);
        site.build();
        return site;
    }

    /** A machine on the internet with a public address. */
    Site publicSite(String name) throws Exception {
        return site(name);
    }

    /**
     * Like {@link #site(String, Nat...)}, with IPv6 as well, the way most providers give it: IPv4 through
     * {@code nats}, IPv6 routed to the player's machine without translation, from 2001:db8::/32 (a documentation
     * prefix). The innermost NAT's router also filters IPv6 statefully, as home routers do, unless it is an {@link
     * Nat#OPEN_ROUTER} or a {@link Nat#FULL_CONE}. {@code HOME_ROUTER, CARRIER_GRADE} is DS-Lite.
     */
    Site dualStackSite(String name, Nat... nats) throws Exception {
        Site site = new Site(name, sites.size() + 1, null, List.of(nats), true);
        sites.add(site);
        site.build();
        return site;
    }

    /**
     * What becomes of the public STUN servers the adapter always adds (stun.cloudflare.com:3478,
     * stun.l.google.com:19302, stun.sipgate.net:3478). Set with {@link #publicStunServers} before the first site.
     */
    enum PublicStun {
        /** The names do not resolve, which fails at once: the default. */
        UNRESOLVABLE,
        /** The names resolve to a STUN server in the lab that answers, as on the open internet. */
        REACHABLE,
        /** The names resolve, but every packet to them is dropped without an answer, as a firewall that blocks them. */
        BLACKHOLED,
        /** Only stun.l.google.com is dropped, as in a country that blocks Google; the others answer. */
        GOOGLE_BLACKHOLED
    }

    private static final String STUN = PREFIX + "stun";
    private static final String STUN_IP = "203.0.113.3";
    private static final String VOID = PREFIX + "void";
    private static final String VOID_IP = "203.0.113.4";

    /** Which way traffic on an {@link Uplink} goes, seen from the site. */
    enum Direction {
        /** From the site to the internet. */
        UPLOAD,
        /** From the internet to the site. */
        DOWNLOAD;

        static final List<Direction> BOTH = List.of(UPLOAD, DOWNLOAD);
    }

    /**
     * A link to the internet bridge: its end in {@code namespace} and its end on the bridge. Each direction has its
     * own impairment and can be cut on its own, as an upload saturated by another program or a provider's one-way
     * fault would; the methods without a direction apply to both.
     */
    final class Uplink {

        private final String namespace;
        private final String device;
        private final String bridgePort;
        private final Map<Direction, Impairment> impairments =
                new java.util.EnumMap<>(Map.of(Direction.UPLOAD, Impairment.NONE, Direction.DOWNLOAD, Impairment.NONE));
        /** Cuts that have not ended yet, per direction: outages may overlap, and each ends on its own. */
        private final Map<Direction, Integer> cuts =
                new java.util.EnumMap<>(Map.of(Direction.UPLOAD, 0, Direction.DOWNLOAD, 0));

        private Uplink(String namespace, String device, String bridgePort) {
            this.namespace = namespace;
            this.device = device;
            this.bridgePort = bridgePort;
        }

        /** From now on, the link delays and drops traffic both ways as {@code impairment} says. */
        synchronized void impair(Impairment impairment) throws Exception {
            for (Direction direction : Direction.BOTH) {
                impair(direction, impairment);
            }
        }

        /** From now on, traffic going {@code direction} is delayed and dropped as {@code impairment} says. */
        synchronized void impair(Direction direction, Impairment impairment) throws Exception {
            impairments.put(direction, impairment);
            if (cuts.get(direction) == 0) {
                applyQdisc(direction, impairment.netem());
            }
        }

        /** Drops everything in and out, as an outage at the provider would: the link itself stays up. */
        synchronized void cut() throws Exception {
            for (Direction direction : Direction.BOTH) {
                cut(direction);
            }
        }

        /**
         * Drops everything going {@code direction} until the matching {@link #restore(Direction)}; the other
         * direction carries on.
         */
        synchronized void cut(Direction direction) throws Exception {
            if (cuts.merge(direction, 1, Integer::sum) == 1) {
                applyQdisc(direction, List.of("netem", "loss", "100%"));
            }
        }

        /** Ends a {@link #cut()}; the link goes back to its impairments once no other cut holds it. */
        synchronized void restore() throws Exception {
            for (Direction direction : Direction.BOTH) {
                restore(direction);
            }
        }

        /** Ends a cut of {@code direction}; traffic flows again once no other cut holds it. */
        synchronized void restore(Direction direction) throws Exception {
            int left = cuts.get(direction);
            if (left == 0) {
                throw new IllegalStateException(direction + " of " + namespace + " is not cut");
            }
            cuts.put(direction, left - 1);
            if (left == 1) {
                applyQdisc(direction, impairments.get(direction).netem());
            }
        }

        private void attach(String address) throws Exception {
            run(
                    "ip",
                    "link",
                    "add",
                    device,
                    "netns",
                    namespace,
                    "type",
                    "veth",
                    "peer",
                    "name",
                    bridgePort,
                    "netns",
                    INTERNET);
            inNamespace(INTERNET, "ip", "link", "set", bridgePort, "master", BRIDGE);
            inNamespace(INTERNET, "ip", "link", "set", bridgePort, "up");
            inNamespace(namespace, "ip", "addr", "add", address + "/24", "dev", device);
            inNamespace(namespace, "ip", "link", "set", device, "up");
        }

        /** Upload leaves through the site's end of the link, download through the bridge's end. */
        private void applyQdisc(Direction direction, List<String> netem) throws Exception {
            String end = direction == Direction.UPLOAD ? namespace : INTERNET;
            String dev = direction == Direction.UPLOAD ? device : bridgePort;
            if (netem.size() == 1) {
                // Nothing to do to the traffic: remove the qdisc, if there is one.
                runAllowingFailure(List.of("ip", "netns", "exec", end, "tc", "qdisc", "del", "dev", dev, "root"));
            } else {
                inNamespace(
                        end,
                        concat(List.of("tc", "qdisc", "replace", "dev", dev, "root"), netem)
                                .toArray(String[]::new));
            }
        }

        private String diagnostics() {
            return "impairments " + impairments + (cuts.values().stream().allMatch(n -> n == 0) ? "" : ", cuts " + cuts)
                    + "\n"
                    + capture(List.of("ip", "netns", "exec", namespace, "tc", "-s", "qdisc", "show", "dev", device))
                    + capture(List.of("ip", "netns", "exec", INTERNET, "tc", "-s", "qdisc", "show", "dev", bridgePort));
        }
    }

    /**
     * One player's network: the namespace its adapter and game run in, the NATs between it and the internet, each in
     * a namespace of its own, and the uplink of the outermost one.
     */
    final class Site {

        private final String name;
        private final int index;
        private final String lanPrefix;
        private final List<Nat> nats;
        private final Uplink uplink;
        private final boolean dualStack;
        /** The player's adapter on its LAN, behind NAT: the one with the default route. */
        private String lanDevice = "eth0";

        private String publicAddress;
        private String localAddress;

        private Site(String name, int index, String lanPrefix, List<Nat> nats, boolean dualStack) {
            this.name = name;
            this.index = index;
            this.nats = nats;
            this.dualStack = dualStack;
            this.lanPrefix = nats.isEmpty() ? null : lanPrefix != null ? lanPrefix : defaultInsidePrefix(0);
            this.uplink = new Uplink(outermostNamespace(), "s" + index + "up", "s" + index + "br");
            this.publicAddress = "203.0.113." + (10 + index);
            this.localAddress = nats.isEmpty() ? publicAddress : this.lanPrefix + ".100";
        }

        /** The namespace the player's processes run in. */
        String namespace() {
            return PREFIX + name;
        }

        /** Environment for the adapter at this site: a {@code PATH} with the blocked {@code ping} if ICMP is blocked. */
        Map<String, String> environment() {
            if (pingDirectory == null) {
                return Map.of();
            }
            return Map.of("PATH", pingDirectory + ":" + System.getenv().getOrDefault("PATH", "/usr/bin:/bin"));
        }

        /** The command prefix that runs a program in this site's namespace. */
        List<String> exec() {
            return List.of("ip", "netns", "exec", namespace());
        }

        /** The address the internet sees this site as. */
        String publicAddress() {
            return publicAddress;
        }

        /** The address the player's machine has. */
        String localAddress() {
            return localAddress;
        }

        /** The player's IPv6 address, or {@code null} for a site without IPv6. */
        String ipv6Address() {
            if (!dualStack) {
                return null;
            }
            return nats.isEmpty() ? uplinkIpv6() : ipv6Prefix(0) + "100";
        }

        /** The outermost namespace's IPv6 address on the internet. */
        private String uplinkIpv6() {
            return "2001:db8::" + Integer.toHexString(0x100 + index);
        }

        /** The IPv6 network inside NAT {@code layer}, ending in "::", e.g. 2001:db8:3:0:: for site 3's LAN. */
        private String ipv6Prefix(int layer) {
            return "2001:db8:" + Integer.toHexString(index) + ":" + layer + "::";
        }

        /** The link of the outermost NAT, or of the player's machine when it is public. */
        Uplink uplink() {
            return uplink;
        }

        /** Shorthand for {@code uplink().impair(impairment)}. */
        void impair(Impairment impairment) throws Exception {
            uplink.impair(impairment);
        }

        /** Shorthand for {@code uplink().cut()}. */
        void cut() throws Exception {
            uplink.cut();
        }

        /** Shorthand for {@code uplink().restore()}. */
        void restore() throws Exception {
            uplink.restore();
        }

        /**
         * The provider hands out a new public address, as after a DSL reconnect: the old one is gone, and the
         * outermost NAT forgets every mapping it had on it.
         */
        void changePublicAddress() throws Exception {
            String next = "203.0.113." + (100 + index);
            if (publicAddress.equals(next)) {
                next = "203.0.113." + (10 + index);
            }
            replaceAddress(outermostNamespace(), uplink.device, publicAddress, next, null);
            if (nats.isEmpty()) {
                localAddress = next;
            }
            publicAddress = next;
        }

        /**
         * The player's machine gets a new address on its LAN, as after a new DHCP lease or a switch to another
         * access point: sockets bound to the old one are dead. Behind NAT only; a public site has {@link
         * #changePublicAddress()}.
         */
        void changeLocalAddress() throws Exception {
            if (nats.isEmpty()) {
                throw new IllegalStateException(this + " is public; use changePublicAddress()");
            }
            String next = lanPrefix + (localAddress.endsWith(".100") ? ".101" : ".100");
            replaceAddress(namespace(), lanDevice, localAddress, next, lanPrefix + ".1");
            localAddress = next;
        }

        /**
         * Gives the player's machine {@code count} more network adapters with private addresses, named as VirtualBox,
         * VMware, libvirt and Docker name theirs on Linux: unless the adapter gathers on all adapters, it skips them by
         * name; otherwise each becomes a host candidate, and the adapter gathers server-reflexive and relayed
         * candidates for each. Nothing answers on them. Call before the player starts.
         */
        void addVirtualAdapters(int count) throws Exception {
            List<String> kinds = List.of("vboxnet", "docker", "virbr", "vmnet", "veth");
            for (int k = 0; k < count; k++) {
                String device = kinds.get(k % kinds.size()) + k;
                inNamespace(namespace(), "ip", "link", "add", device, "type", "dummy");
                inNamespace(namespace(), "ip", "addr", "add", "172." + (16 + k) + "." + index + ".1/24", "dev", device);
                inNamespace(namespace(), "ip", "link", "set", device, "up");
            }
        }

        /**
         * Renames the player's LAN adapter, which carries the default route, as on a PC whose internet goes through a
         * Hyper-V external switch or a Linux bridge: {@code name} may look like an adapter the ICE adapter skips.
         * IPv4 sites only. Call before the player starts.
         */
        void renameLanAdapter(String name) throws Exception {
            if (nats.isEmpty() || dualStack) {
                throw new IllegalStateException(this + " must be behind NAT and IPv4 only");
            }
            inNamespace(namespace(), "ip", "link", "set", lanDevice, "down");
            inNamespace(namespace(), "ip", "link", "set", lanDevice, "name", name);
            inNamespace(namespace(), "ip", "link", "set", name, "up");
            // Taking the link down dropped its routes.
            inNamespace(namespace(), "ip", "route", "add", "default", "via", lanPrefix + ".1");
            lanDevice = name;
        }

        /**
         * Makes {@code port} on the loopback of this site reachable at the returned port on the test's loopback, for
         * the client's RPC connection to the adapter. It goes through a unix socket, so the adapter sees no extra
         * network interface. The connection inside waits for the adapter to listen.
         */
        int forwardLoopbackPort(int port, Path processLogDir, List<AutoCloseable> closeables) throws IOException {
            Path socket = Path.of("/tmp", namespace() + "-" + port + ".sock");
            Files.deleteIfExists(socket);
            ManagedProcess inside = ManagedProcess.command(
                    "rpc-bridge-in-" + name,
                    concat(
                            exec(),
                            List.of(
                                    "socat",
                                    "UNIX-LISTEN:" + socket + ",fork",
                                    "TCP:127.0.0.1:" + port + ",retry=300,interval=0.1")),
                    Map.of(),
                    processLogDir);
            closeables.add(inside);
            awaitFile(socket);
            int outsidePort = ManagedProcess.freeTcpPort();
            ManagedProcess outside = ManagedProcess.command(
                    "rpc-bridge-out-" + name,
                    List.of(
                            "socat",
                            "TCP-LISTEN:" + outsidePort + ",bind=127.0.0.1,reuseaddr,fork",
                            "UNIX-CONNECT:" + socket),
                    Map.of(),
                    processLogDir);
            closeables.add(outside);
            return outsidePort;
        }

        private String routerNamespace(int layer) {
            return namespace() + "-nat" + layer;
        }

        private String outermostNamespace() {
            return nats.isEmpty() ? namespace() : routerNamespace(nats.size() - 1);
        }

        /** The network inside NAT {@code layer}: the player's LAN for layer 0. */
        private String insidePrefix(int layer) {
            return layer == 0 ? lanPrefix : defaultInsidePrefix(layer);
        }

        private String defaultInsidePrefix(int layer) {
            if (nats.get(layer) == Nat.CARRIER_GRADE) {
                return "100.64." + index;
            }
            return layer == 0 ? "192.168." + index : "10." + index + "." + layer;
        }

        /** The device inside NAT {@code layer}: the player, or the NAT one layer further in. */
        private String insideDeviceAddress(int layer) {
            return insidePrefix(layer) + (layer == 0 ? ".100" : ".2");
        }

        private void build() throws Exception {
            createNamespace(namespace(), dualStack);
            for (int layer = 0; layer < nats.size(); layer++) {
                createNamespace(routerNamespace(layer), dualStack);
            }
            uplink.attach(publicAddress);
            if (dualStack) {
                inNamespace(
                        outermostNamespace(),
                        "ip",
                        "-6",
                        "addr",
                        "add",
                        uplinkIpv6() + "/64",
                        "dev",
                        uplink.device,
                        "nodad");
                inNamespace(outermostNamespace(), "ip", "-6", "route", "add", "default", "via", CORE_IPV6);
                inNamespace(
                        CORE,
                        "ip",
                        "-6",
                        "route",
                        "add",
                        "2001:db8:" + Integer.toHexString(index) + "::/48",
                        "via",
                        uplinkIpv6());
            }

            for (int layer = 0; layer < nats.size(); layer++) {
                String router = routerNamespace(layer);
                String inside = "s" + index + "r" + layer;
                String prefix = insidePrefix(layer);
                boolean outermost = layer == nats.size() - 1;
                String outside = outermost ? uplink.device : "s" + index + "o" + layer;

                // The link to what is inside: the player, or the next NAT in.
                String insideNamespace = layer == 0 ? namespace() : routerNamespace(layer - 1);
                String insideDevice = layer == 0 ? "eth0" : "s" + index + "o" + (layer - 1);
                run(
                        "ip",
                        "link",
                        "add",
                        inside,
                        "netns",
                        router,
                        "type",
                        "veth",
                        "peer",
                        "name",
                        insideDevice,
                        "netns",
                        insideNamespace);
                inNamespace(router, "ip", "addr", "add", prefix + ".1/24", "dev", inside);
                inNamespace(router, "ip", "link", "set", inside, "up");
                inNamespace(
                        insideNamespace, "ip", "addr", "add", insideDeviceAddress(layer) + "/24", "dev", insideDevice);
                inNamespace(insideNamespace, "ip", "link", "set", insideDevice, "up");
                inNamespace(insideNamespace, "ip", "route", "add", "default", "via", prefix + ".1");
                // Deleting an address must not take the others on the same network with it.
                inNamespace(insideNamespace, "sysctl", "-qw", "net.ipv4.conf.all.promote_secondaries=1");

                configureNat(router, nats.get(layer), inside, outside, insideDeviceAddress(layer));
                if (dualStack) {
                    routeIpv6(layer, router, inside, outside, insideNamespace, insideDevice);
                }
            }
        }

        /**
         * IPv6 through NAT {@code layer}'s router: no translation, just routing, with the innermost router filtering
         * what comes in unless it lets everything in anyway.
         */
        private void routeIpv6(
                int layer, String router, String inside, String outside, String insideNamespace, String insideDevice)
                throws Exception {
            String prefix = ipv6Prefix(layer);
            String insideAddress = prefix + (layer == 0 ? "100" : "2");
            inNamespace(router, "sysctl", "-qw", "net.ipv6.conf.all.forwarding=1");
            inNamespace(router, "ip", "-6", "addr", "add", prefix + "1/64", "dev", inside, "nodad");
            inNamespace(
                    insideNamespace, "ip", "-6", "addr", "add", insideAddress + "/64", "dev", insideDevice, "nodad");
            inNamespace(insideNamespace, "ip", "-6", "route", "add", "default", "via", prefix + "1");
            // The networks further in are behind the router one layer in.
            for (int further = 0; further < layer; further++) {
                inNamespace(router, "ip", "-6", "route", "add", ipv6Prefix(further) + "/64", "via", insideAddress);
            }
            Nat nat = nats.get(layer);
            if (layer == 0 && nat != Nat.OPEN_ROUTER && nat != Nat.FULL_CONE) {
                inNamespace(router, "ip6tables", "-P", "FORWARD", "DROP");
                inNamespace(router, "ip6tables", "-A", "FORWARD", "-i", inside, "-o", outside, "-j", "ACCEPT");
                inNamespace(
                        router,
                        "ip6tables",
                        "-A",
                        "FORWARD",
                        "-i",
                        outside,
                        "-m",
                        "conntrack",
                        "--ctstate",
                        "ESTABLISHED,RELATED",
                        "-j",
                        "ACCEPT");
            }
        }

        private void configureNat(String router, Nat nat, String inside, String outside, String insideDevice)
                throws Exception {
            inNamespace(router, "sysctl", "-qw", "net.ipv4.ip_forward=1");
            List<String> masquerade = new ArrayList<>(
                    List.of("iptables", "-t", "nat", "-A", "POSTROUTING", "-o", outside, "-j", "MASQUERADE"));
            if (nat == Nat.SYMMETRIC) {
                masquerade.add("--random-fully");
            }
            inNamespace(router, masquerade.toArray(String[]::new));
            inNamespace(router, "iptables", "-P", "FORWARD", "DROP");
            inNamespace(router, "iptables", "-A", "FORWARD", "-i", inside, "-o", outside, "-j", "ACCEPT");
            inNamespace(
                    router,
                    "iptables",
                    "-A",
                    "FORWARD",
                    "-i",
                    outside,
                    "-m",
                    "conntrack",
                    "--ctstate",
                    "ESTABLISHED,RELATED",
                    "-j",
                    "ACCEPT");
            switch (nat) {
                case FULL_CONE -> {
                    // Whatever is not an answer goes to the device inside, on the port it was sent to.
                    inNamespace(
                            router,
                            "iptables",
                            "-t",
                            "nat",
                            "-A",
                            "PREROUTING",
                            "-i",
                            outside,
                            "-p",
                            "udp",
                            "-j",
                            "DNAT",
                            "--to-destination",
                            insideDevice);
                    inNamespace(
                            router,
                            "iptables",
                            "-A",
                            "FORWARD",
                            "-i",
                            outside,
                            "-o",
                            inside,
                            "-p",
                            "udp",
                            "-j",
                            "ACCEPT");
                }
                case OPEN_ROUTER -> {
                    // No firewall: unsolicited packets reach the router itself and are tracked.
                }
                default ->
                    // Dropped before conntrack confirms them, so they leave no entry behind that could make the
                    // router change our mapping (see OPEN_ROUTER).
                    inNamespace(
                            router,
                            "iptables",
                            "-A",
                            "INPUT",
                            "-i",
                            outside,
                            "-m",
                            "conntrack",
                            "--ctstate",
                            "NEW,INVALID",
                            "-j",
                            "DROP");
            }
        }

        /** Adds {@code next} before removing {@code current}, so the network and the default route stay. */
        private void replaceAddress(String namespace, String device, String current, String next, String gateway)
                throws Exception {
            // next joins as a secondary address of the same /24; without promotion, deleting the primary deletes it
            // too, and with it the uplink's only route. Whether promotion is on depends on the host (Fedora: yes,
            // GitHub's Ubuntu runners: no), so set it.
            inNamespace(namespace, "sysctl", "-qw", "net.ipv4.conf." + device + ".promote_secondaries=1");
            inNamespace(namespace, "ip", "addr", "add", next + "/24", "dev", device);
            inNamespace(namespace, "ip", "addr", "del", current + "/24", "dev", device);
            if (gateway != null) {
                inNamespace(namespace, "ip", "route", "replace", "default", "via", gateway);
            }
        }

        /** What the uplink and the NATs did: for the logs of a run. */
        private String diagnostics() {
            StringBuilder out = new StringBuilder();
            out.append("== site ")
                    .append(this)
                    .append(", public ")
                    .append(publicAddress)
                    .append(", local ")
                    .append(localAddress)
                    .append(", uplink ")
                    .append(uplink.diagnostics());
            for (int layer = 0; layer < nats.size(); layer++) {
                String router = routerNamespace(layer);
                out.append("-- NAT ")
                        .append(layer)
                        .append(": ")
                        .append(nats.get(layer))
                        .append('\n');
                out.append(capture(List.of("ip", "netns", "exec", router, "iptables", "-t", "nat", "-L", "-n", "-v")));
                out.append(capture(List.of("ip", "netns", "exec", router, "iptables", "-L", "-n", "-v")));
                out.append(capture(List.of("ip", "netns", "exec", router, "cat", "/proc/net/nf_conntrack")));
                if (dualStack) {
                    out.append(capture(List.of("ip", "netns", "exec", router, "ip6tables", "-L", "-n", "-v")));
                }
            }
            return out.toString();
        }

        @Override
        public String toString() {
            return name + " " + (nats.isEmpty() ? "(public)" : nats.toString()) + (dualStack ? " dual-stack" : "");
        }
    }

    @Override
    public void close() throws Exception {
        try {
            StringBuilder diagnostics = new StringBuilder();
            for (Site site : sites) {
                diagnostics.append(site.diagnostics()).append('\n');
            }
            diagnostics.append("== TURN uplink, ").append(turnUplink.diagnostics());
            Files.writeString(logDir.resolve("network-lab.txt"), diagnostics.toString());
        } catch (Exception ignored) {
            // The diagnostics are a bonus; the teardown below matters.
        }
        if (heldPingRelease != null) {
            releaseHeldPing(heldPingRelease);
        }
        if (turnServer != null) {
            turnServer.close();
        }
        for (ManagedProcess stunServer : stunServers) {
            stunServer.close();
        }
        removeLeftovers();
    }

    private void removeLeftovers() throws Exception {
        String namespaces = execute(List.of("ip", "netns", "list")).output();
        for (String line : namespaces.split("\n")) {
            String namespace = line.split(" ")[0].trim();
            if (namespace.startsWith(PREFIX)) {
                // Kill whatever still runs in there, so the namespace really goes away.
                for (String pid : execute(List.of("ip", "netns", "pids", namespace))
                        .output()
                        .split("\\s+")) {
                    if (pid.matches("\\d+")) {
                        runAllowingFailure(List.of("kill", "-9", pid));
                    }
                }
                runAllowingFailure(List.of("ip", "netns", "delete", namespace));
            }
        }
    }

    private void buildInternet() throws Exception {
        createNamespace(INTERNET);
        inNamespace(INTERNET, "ip", "link", "add", BRIDGE, "type", "bridge");
        // Neighbour discovery is multicast; without snooping the bridge floods it like a hub instead of filtering it.
        inNamespace(INTERNET, "ip", "link", "set", BRIDGE, "type", "bridge", "mcast_snooping", "0");
        inNamespace(INTERNET, "ip", "link", "set", BRIDGE, "up");
        createNamespace(TURN);
        turnUplink.attach(TURN_IP);

        createNamespace(CORE, true);
        run("ip", "link", "add", "core0", "netns", CORE, "type", "veth", "peer", "name", "corebr", "netns", INTERNET);
        inNamespace(INTERNET, "ip", "link", "set", "corebr", "master", BRIDGE);
        inNamespace(INTERNET, "ip", "link", "set", "corebr", "up");
        inNamespace(CORE, "ip", "-6", "addr", "add", CORE_IPV6 + "/64", "dev", "core0", "nodad");
        inNamespace(CORE, "ip", "link", "set", "core0", "up");
        inNamespace(CORE, "sysctl", "-qw", "net.ipv6.conf.all.forwarding=1");
    }

    private void startTurnServer() throws Exception {
        turnServer = ManagedProcess.command(
                turnServerStarts == 1 ? "coturn" : "coturn-" + turnServerStarts,
                List.of(
                        "ip",
                        "netns",
                        "exec",
                        TURN,
                        "turnserver",
                        "-n",
                        "--listening-ip=" + TURN_IP,
                        "--relay-ip=" + TURN_IP,
                        "--listening-port=" + TURN_PORT,
                        "--log-file=stdout",
                        "--verbose",
                        "--no-cli",
                        "--no-tls",
                        "--no-dtls",
                        "--fingerprint",
                        "--use-auth-secret",
                        "--static-auth-secret=" + CoturnServer.SECRET,
                        "--pidfile=/tmp/" + TURN + ".pid",
                        "--realm=faf.test",
                        "--min-port=49160",
                        "--max-port=49999"),
                Map.of(),
                logDir);
        awaitStun(TURN, TURN_IP, TURN_PORT, turnServer);
    }

    /** Waits until the STUN server {@code process} answers at {@code ip:port}, probing from {@code namespace}. */
    private void awaitStun(String namespace, String ip, int port, ManagedProcess process) throws Exception {
        long deadline = System.nanoTime() + COMMAND_TIMEOUT.toNanos();
        while (true) {
            Result probe = execute(List.of(
                    "ip",
                    "netns",
                    "exec",
                    namespace,
                    // The client waits forever for an answer that a server still starting never sends.
                    "timeout",
                    "2",
                    "turnutils_stunclient",
                    "-p",
                    Integer.toString(port),
                    ip));
            if (probe.exitCode() == 0) {
                return;
            }
            if (!process.isAlive() || System.nanoTime() > deadline) {
                throw new IllegalStateException("STUN server did not answer at " + ip + ":" + port + "; see "
                        + process.logFile() + "\n" + probe.output());
            }
            Thread.sleep(200);
        }
    }

    /** A namespace with loopback up, no IPv6, and a resolver that fails at once. */
    private void createNamespace(String namespace) throws Exception {
        createNamespace(namespace, false);
    }

    /** A namespace with loopback up, IPv6 only if {@code ipv6}, and a resolver that fails at once. */
    private void createNamespace(String namespace, boolean ipv6) throws Exception {
        // ip netns exec bind-mounts this over /etc/resolv.conf; nothing answers on the namespace's loopback.
        Path resolvConf = Path.of("/etc/netns", namespace, "resolv.conf");
        Files.createDirectories(resolvConf.getParent());
        Files.writeString(resolvConf, "nameserver 127.0.0.1\noptions timeout:1 attempts:1\n");
        // Bind-mounted over /etc/hosts the same way: how the public STUN servers' names resolve.
        Files.writeString(resolvConf.resolveSibling("hosts"), hosts());
        run("ip", "netns", "add", namespace);
        inNamespace(namespace, "ip", "link", "set", "lo", "up");
        if (!ipv6) {
            inNamespace(namespace, "sysctl", "-qw", "net.ipv6.conf.all.disable_ipv6=1");
            inNamespace(namespace, "sysctl", "-qw", "net.ipv6.conf.default.disable_ipv6=1");
        }
    }

    private void inNamespace(String namespace, String... command) throws Exception {
        run(concat(List.of("ip", "netns", "exec", namespace), List.of(command)).toArray(String[]::new));
    }

    private void run(String... command) throws Exception {
        Result result = execute(List.of(command));
        if (result.exitCode() != 0) {
            throw new IllegalStateException(
                    String.join(" ", command) + " failed with " + result.exitCode() + ":\n" + result.output());
        }
    }

    private void runAllowingFailure(List<String> command) {
        try {
            execute(command);
        } catch (Exception ignored) {
            // Best effort.
        }
    }

    private String capture(List<String> command) {
        try {
            Result result = execute(command);
            return "$ " + String.join(" ", command) + "\n" + result.output() + "\n";
        } catch (Exception e) {
            return "$ " + String.join(" ", command) + "\n" + e + "\n";
        }
    }

    private record Result(int exitCode, String output) {}

    private Result execute(List<String> command) throws IOException, InterruptedException {
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        // Drained on its own thread, so a command that never ends cannot block past the timeout.
        CompletableFuture<String> output = new CompletableFuture<>();
        Thread.ofVirtual().start(() -> {
            try (var in = process.getInputStream()) {
                output.complete(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            } catch (IOException e) {
                output.completeExceptionally(e);
            }
        });
        if (!process.waitFor(COMMAND_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
            throw new IllegalStateException(String.join(" ", command) + " timed out after " + COMMAND_TIMEOUT);
        }
        String text = output.join();
        Files.writeString(
                commandLog,
                "$ " + String.join(" ", command) + "  -> " + process.exitValue() + "\n" + text,
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND);
        return new Result(process.exitValue(), text);
    }

    private static void awaitFile(Path file) throws IOException {
        long deadline = System.nanoTime() + COMMAND_TIMEOUT.toNanos();
        while (!Files.exists(file)) {
            if (System.nanoTime() > deadline) {
                throw new IOException(file + " did not appear within " + COMMAND_TIMEOUT);
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException(e);
            }
        }
    }

    private static List<String> concat(List<String> a, List<String> b) {
        List<String> all = new ArrayList<>(a);
        all.addAll(b);
        return all;
    }
}

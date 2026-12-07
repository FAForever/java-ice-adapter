package com.faforever.iceadapter.util;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;

/**
 * Socket addresses as the logs show them. Players post their logs in public bug reports, and a public address tells
 * where a player, or the players they played with, are. So an IPv4 address outside the private, loopback,
 * link-local and carrier-grade NAT ranges shows only its /24 network, and an IPv6 address other than loopback
 * only its /32 network: that is still enough to tell the provider, or that two addresses are in the same network.
 * The port stays.
 */
public final class LogAddresses {

    static final int IPV4_PREFIX = 24;
    static final int IPV6_PREFIX = 32;

    private LogAddresses() {}

    /** {@code address} as {@code host:port}, with a public host shortened to its network. */
    public static String of(SocketAddress address) {
        if (!(address instanceof InetSocketAddress socketAddress)) {
            return String.valueOf(address);
        }
        InetAddress ip = socketAddress.getAddress();
        if (ip == null) {
            // Unresolved, so a host name and not an address
            return socketAddress.getHostString() + ":" + socketAddress.getPort();
        }
        if (ip instanceof Inet4Address) {
            String host = isShownInFull(ip) ? ip.getHostAddress() : NetworkAdapters.prefix(ip, IPV4_PREFIX);
            return host + ":" + socketAddress.getPort();
        }
        String host = isShownInFull(ip) ? ip.getHostAddress() : NetworkAdapters.prefix(ip, IPV6_PREFIX);
        return "[" + host + "]:" + socketAddress.getPort();
    }

    /**
     * Whether {@code ip} says nothing about where a player is. An IPv6 link-local address does: its interface id
     * may be made from the network card's MAC address.
     */
    static boolean isShownInFull(InetAddress ip) {
        if (ip.isAnyLocalAddress() || ip.isLoopbackAddress()) {
            return true;
        }
        if (!(ip instanceof Inet4Address)) {
            return false;
        }
        byte[] bytes = ip.getAddress();
        boolean carrierGradeNat = (bytes[0] & 0xff) == 100 && (bytes[1] & 0xc0) == 64;
        return ip.isSiteLocalAddress() || ip.isLinkLocalAddress() || carrierGradeNat;
    }
}

package game.discovery;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Picks the network adapter used for multicast discovery: the real Wi-Fi or Ethernet card,
 * not loopback, VPN tunnels or the virtual adapters that VirtualBox, VMware, Hyper-V, WSL and
 * Docker install. Windows does not mark most of those as virtual, so their names are checked too.
 *
 * Override with --iface NAME (or -Dgrid.iface=NAME): an interface name ("wlan0"), part of its
 * display name ("Wi-Fi") or its IPv4 address ("192.168.1.20").
 */
public final class NetworkInterfaceSelector {
    private NetworkInterfaceSelector() {
    }

    /** Adapters whose name or description contains one of these words are never used. */
    private static final Pattern VIRTUAL_NAME = Pattern.compile(
            "vmware|virtualbox|vbox|hyper-v|vethernet|virtual|wsl|docker|vpn|tailscale|zerotier|hamachi"
                    + "|wireguard|wintun|openvpn|bluetooth|npcap|teredo|isatap|6to4|miniport|pseudo|kernel debug"
                    + "|(^|[^a-z])(tap|tun)([^a-z0-9]|\\d|$)");

    /** Words that suggest a physical LAN card; used only to break ties. */
    private static final Pattern PHYSICAL_HINT = Pattern.compile("wi-?fi|wlan|wireless|ethernet|^eth|^en\\d");

    /** One adapter, the IPv4 address we would use on it, and why it was accepted or skipped. */
    public record Candidate(NetworkInterface nif, Inet4Address address, int prefixLength,
                            String skipReason, int score) {
        public boolean usable() {
            return skipReason == null;
        }

        /** e.g. "192.168.1.20/24". */
        public String addressWithPrefix() {
            return address == null ? "-" : address.getHostAddress() + "/" + prefixLength;
        }

        /** e.g. "wlan0 (Intel(R) Wi-Fi 6 AX201)". */
        public String label() {
            return nif.getName() + " (" + nif.getDisplayName() + ")";
        }
    }

    /** The adapter discovery will use. fallback = true means "no LAN adapter found, using loopback". */
    public record Selection(NetworkInterface nif, Inet4Address address, int prefixLength, boolean fallback) {
        public String label() {
            return nif.getName() + " (" + nif.getDisplayName() + ")";
        }

        public String addressWithPrefix() {
            return address.getHostAddress() + "/" + prefixLength;
        }
    }

    /** Uses --iface / -Dgrid.iface when given, otherwise the best automatic choice. */
    public static Selection select(String override) throws SocketException {
        if (override == null || override.isBlank()) override = System.getProperty("grid.iface");
        if (override != null && !override.isBlank()) return selectByName(override.trim());

        List<Candidate> usable = new ArrayList<>();
        for (Candidate c : candidates()) if (c.usable()) usable.add(c);
        if (!usable.isEmpty()) {
            usable.sort(Comparator.comparingInt(Candidate::score).reversed());   // stable: ties keep OS order
            Candidate best = usable.get(0);
            return new Selection(best.nif(), best.address(), best.prefixLength(), false);
        }
        return loopbackFallback();
    }

    /** Every adapter on this machine with the verdict, so the probe can explain its choice. */
    public static List<Candidate> candidates() throws SocketException {
        List<Candidate> result = new ArrayList<>();
        for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            result.add(evaluate(nif));
        }
        return result;
    }

    private static Candidate evaluate(NetworkInterface nif) {
        InterfaceAddress ipv4 = firstIpv4(nif);
        Inet4Address address = ipv4 == null ? null : (Inet4Address) ipv4.getAddress();
        int prefix = ipv4 == null ? 0 : ipv4.getNetworkPrefixLength();
        String reason;
        try {
            reason = skipReason(nif, address);
        } catch (SocketException e) {
            reason = "cannot be queried (" + e.getMessage() + ")";
        }
        int score = 0;
        if (reason == null) {
            if (address.isSiteLocalAddress()) score += 10;   // 10.x, 172.16-31.x, 192.168.x = a LAN
            if (PHYSICAL_HINT.matcher(names(nif)).find()) score += 2;
        }
        return new Candidate(nif, address, prefix, reason, score);
    }

    private static String skipReason(NetworkInterface nif, Inet4Address address) throws SocketException {
        if (!nif.isUp()) return "down";
        if (nif.isLoopback()) return "loopback";
        if (nif.isVirtual()) return "virtual sub-interface";
        if (nif.isPointToPoint()) return "point-to-point (VPN tunnel)";
        if (looksVirtual(nif)) return "virtual/VPN adapter (by name)";
        if (!nif.supportsMulticast()) return "no multicast support";
        if (address == null) return "no IPv4 address";
        if (address.isLinkLocalAddress()) return "only a 169.254.x.x address (no DHCP)";
        return null;
    }

    static boolean looksVirtual(NetworkInterface nif) {
        return VIRTUAL_NAME.matcher(names(nif)).find();
    }

    private static String names(NetworkInterface nif) {
        String display = nif.getDisplayName() == null ? "" : nif.getDisplayName();
        return (nif.getName() + " " + display).toLowerCase(Locale.ROOT);
    }

    private static InterfaceAddress firstIpv4(NetworkInterface nif) {
        for (InterfaceAddress ia : nif.getInterfaceAddresses()) {
            if (ia.getAddress() instanceof Inet4Address) return ia;
        }
        return null;
    }

    private static Selection selectByName(String wanted) throws SocketException {
        String lower = wanted.toLowerCase(Locale.ROOT);
        for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            InterfaceAddress ipv4 = firstIpv4(nif);
            boolean matches = nif.getName().equalsIgnoreCase(wanted)
                    || (nif.getDisplayName() != null && nif.getDisplayName().toLowerCase(Locale.ROOT).contains(lower))
                    || (ipv4 != null && ipv4.getAddress().getHostAddress().equals(wanted));
            if (matches && ipv4 != null && nif.isUp()) {
                return new Selection(nif, (Inet4Address) ipv4.getAddress(), ipv4.getNetworkPrefixLength(), false);
            }
        }
        throw new SocketException("No active IPv4 adapter matches --iface \"" + wanted
                + "\". Run 'Main discover' to list the adapters.");
    }

    /** Single-PC demo: no LAN adapter, so multicast runs over loopback only. */
    private static Selection loopbackFallback() throws SocketException {
        NetworkInterface lo = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress());
        if (lo == null) throw new SocketException("No usable network adapter and no loopback adapter");
        InterfaceAddress ipv4 = firstIpv4(lo);
        if (ipv4 != null) {
            return new Selection(lo, (Inet4Address) ipv4.getAddress(), ipv4.getNetworkPrefixLength(), true);
        }
        try {
            return new Selection(lo, (Inet4Address) InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), 8, true);
        } catch (java.net.UnknownHostException e) {   // impossible: 4 raw bytes need no lookup
            throw new SocketException("Cannot build 127.0.0.1");
        }
    }
}

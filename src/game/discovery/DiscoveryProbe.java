package game.discovery;

import java.net.SocketException;

/**
 * Console helper: "Main discover [--iface NAME]". Shows every network adapter, whether discovery
 * would use it (and why not), and the multicast settings.
 */
public final class DiscoveryProbe {
    private DiscoveryProbe() {
    }

    public static void main(String[] args) throws SocketException {
        String iface = null;
        for (int i = 0; i < args.length; i++) {
            if ("--iface".equals(args[i]) && i + 1 < args.length) iface = args[++i];
        }

        System.out.println("Network adapters:");
        for (NetworkInterfaceSelector.Candidate c : NetworkInterfaceSelector.candidates()) {
            String verdict = c.usable() ? "OK   score " + c.score() : "skip " + c.skipReason();
            System.out.printf("  %-18s %-48s %s%n", c.addressWithPrefix(), shorten(c.label(), 48), verdict);
        }

        NetworkInterfaceSelector.Selection chosen;
        try {
            chosen = NetworkInterfaceSelector.select(iface);
        } catch (SocketException e) {
            System.err.println(e.getMessage());
            System.exit(1);
            return;
        }
        System.out.println();
        System.out.println("Discovery adapter : " + chosen.label()
                + (chosen.fallback() ? "  [loopback fallback: this PC only]" : ""));
        System.out.println("Local address     : " + chosen.addressWithPrefix());
        System.out.println("Multicast group   : " + DiscoveryConfig.GROUP_ADDRESS + ":" + DiscoveryConfig.PORT
                + "  (TTL " + DiscoveryConfig.TTL + ")");
    }

    private static String shorten(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 3) + "...";
    }
}

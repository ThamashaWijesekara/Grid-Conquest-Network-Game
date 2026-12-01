package game.discovery;

import java.io.IOException;
import java.net.SocketException;
import java.time.LocalTime;

/**
 * Console helper: "Main discover [--iface NAME] [--listen]". Shows every network adapter, whether
 * discovery would use it (and why not), and the multicast settings. With --listen it then prints
 * the rooms it hears, live.
 */
public final class DiscoveryProbe {
    private DiscoveryProbe() {
    }

    public static void main(String[] args) throws IOException, InterruptedException {
        String iface = null;
        boolean listen = false;
        for (int i = 0; i < args.length; i++) {
            if ("--iface".equals(args[i]) && i + 1 < args.length) iface = args[++i];
            else if ("--listen".equals(args[i])) listen = true;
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
        if (listen) listen(chosen);
    }

    /** Prints the room list every time it changes. Stop with Ctrl+C. */
    private static void listen(NetworkInterfaceSelector.Selection adapter) throws IOException, InterruptedException {
        System.out.println();
        System.out.println("Listening for rooms (Ctrl+C to stop)...");
        DiscoveryListener listener = new DiscoveryListener(adapter, rooms -> {
            System.out.println(LocalTime.now().withNano(0) + "  " + rooms.size() + " room(s)");
            for (DiscoveredRoom r : rooms) {
                RoomBeacon b = r.beacon();
                System.out.printf("    %-20s %-15s lobby %-5d game %-5d %d/%d %-8s ping %s%n",
                        b.roomName(), b.hostIp(), b.lobbyPort(), b.gamePort(),
                        b.players(), b.maxPlayers(), b.status(), r.pingText());
            }
        });
        listener.start();
        Runtime.getRuntime().addShutdownHook(new Thread(listener::close, "discovery-probe-stop"));
        Thread.currentThread().join();   // runs until Ctrl+C
    }

    private static String shorten(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 3) + "...";
    }
}

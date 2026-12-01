package game.discovery;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Set;

/**
 * Member 5 - Addressing &amp; Network Discovery: every discovery constant in one place.
 *
 * Ports already used by the team (and therefore NOT used here):
 * UDP 9876 (live game events), TCP 9877 (TLS lobby), TCP 9900 (NIO game server).
 */
public final class DiscoveryConfig {
    private DiscoveryConfig() {
    }

    /** Administratively scoped multicast group (239.0.0.0/8 = "this organisation only"). */
    public static final String GROUP_ADDRESS = "239.255.10.10";
    /** UDP port every lobby listens on for room beacons. */
    public static final int PORT = 9878;
    /** Time-to-live 1: beacons never leave the local subnet (no router forwards them). */
    public static final int TTL = 1;

    /** A host announces its room this often. */
    public static final long BEACON_INTERVAL_MS = 1_500;
    /** A room not heard from for this long is removed from the lobby list. */
    public static final long ROOM_TIMEOUT_MS = 5_000;
    /** The lobby measures round-trip time to each room this often. */
    public static final long PING_INTERVAL_MS = 1_000;

    /** Largest datagram we send or accept. Beacons are far smaller than this. */
    public static final int MAX_PACKET_BYTES = 512;

    /** First field of every beacon, so stray traffic on 9878 is ignored. */
    public static final String BEACON_MAGIC = "GCBEACON";
    /** Beacon format version; a listener ignores versions it does not understand. */
    public static final int VERSION = 1;
    /** Ping request (lobby -> host) and reply (host -> lobby): "GCPING|nonce" / "GCPONG|nonce". */
    public static final String PING = "GCPING";
    public static final String PONG = "GCPONG";

    /** How many alternative ports a server tries before letting the OS choose one. */
    public static final int FALLBACK_COUNT = 9;
    /** Ports the team already uses; a fallback never lands on one of these. */
    private static final Set<Integer> TEAM_PORTS = Set.of(9876, 9877, 9878, 9900);

    /**
     * Ports to try when {@code preferred} is busy: the next {@value #FALLBACK_COUNT} numbers that are
     * not a team port, then 0 ("any free port"). The beacon advertises whichever port was bound,
     * so lobbies still find a server that had to move.
     * Example: 9877 -> 9879..9887, 0   and   9900 -> 9901..9909, 0
     */
    public static int[] fallbackPorts(int preferred) {
        int[] ports = new int[FALLBACK_COUNT + 1];
        int n = 0;
        for (int p = preferred + 1; n < FALLBACK_COUNT && p <= 65_535; p++) {
            if (!TEAM_PORTS.contains(p)) ports[n++] = p;
        }
        ports[n++] = 0;
        return Arrays.copyOf(ports, n);
    }

    /** The multicast group as an address. It is a literal, so no DNS lookup happens. */
    public static InetAddress group() {
        try {
            return InetAddress.getByName(GROUP_ADDRESS);
        } catch (UnknownHostException e) {
            throw new IllegalStateException("Invalid multicast group " + GROUP_ADDRESS, e);
        }
    }
}

package game.discovery;

import java.net.InetAddress;
import java.net.UnknownHostException;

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

    /** The multicast group as an address. It is a literal, so no DNS lookup happens. */
    public static InetAddress group() {
        try {
            return InetAddress.getByName(GROUP_ADDRESS);
        } catch (UnknownHostException e) {
            throw new IllegalStateException("Invalid multicast group " + GROUP_ADDRESS, e);
        }
    }
}

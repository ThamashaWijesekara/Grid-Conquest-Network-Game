package game.discovery;

import java.net.InetSocketAddress;

/**
 * What a lobby knows about one room: the latest beacon, where it came from, when it was last
 * heard and the measured round-trip time. Immutable, so it can be handed to the Swing thread.
 *
 * @param source     address and port the beacon was sent from (pings go back here)
 * @param pingMicros last measured round trip in microseconds, or -1 when not (yet) known
 */
public record DiscoveredRoom(RoomBeacon beacon, InetSocketAddress source, long lastSeenMillis, long pingMicros) {

    public String host() {
        return beacon.hostIp();
    }

    /** "0.4 ms", "12 ms" or "-" when no reply has arrived yet. */
    public String pingText() {
        if (pingMicros < 0) return "-";
        if (pingMicros < 10_000) return String.format("%.1f ms", pingMicros / 1000.0);
        return (pingMicros / 1000) + " ms";
    }
}

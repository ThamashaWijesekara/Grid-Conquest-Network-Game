package game.discovery;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.regex.Pattern;

/**
 * One room announcement, as sent over multicast. The wire format is a single UTF-8 line,
 * fields separated by '|' like the rest of the project's protocols:
 *
 * <pre>
 * GCBEACON|1|roomId|roomName|hostIp|lobbyPort|gamePort|players|maxPlayers|status|seq
 * GCBEACON|1|k3f9x2ab|Lab A|192.168.1.20|9877|9900|2|5|PLAYING|41
 * </pre>
 *
 * roomId is random per server run, so two hosts on the same PC are two different rooms.
 * seq increases with every beacon, so a listener can ignore late or duplicated datagrams.
 */
public record RoomBeacon(String roomId, String roomName, String hostIp, int lobbyPort, int gamePort,
                         int players, int maxPlayers, RoomStatus status, long seq) {

    public static final int MAX_NAME_LENGTH = 32;
    public static final String DEFAULT_NAME = "Grid Room";
    private static final int FIELD_COUNT = 11;
    private static final Pattern ROOM_ID = Pattern.compile("[a-z0-9]{8}");
    private static final Pattern IPV4 = Pattern.compile(
            "((25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)");
    private static final SecureRandom RANDOM = new SecureRandom();

    /** Validates every field, so an invalid beacon can neither be built nor decoded. */
    public RoomBeacon {
        if (roomId == null || !ROOM_ID.matcher(roomId).matches()) throw new IllegalArgumentException("bad roomId");
        roomName = cleanName(roomName);
        if (hostIp == null || !IPV4.matcher(hostIp).matches()) throw new IllegalArgumentException("bad hostIp");
        if (!validPort(lobbyPort) || !validPort(gamePort)) throw new IllegalArgumentException("bad port");
        if (maxPlayers < 1 || maxPlayers > 16) throw new IllegalArgumentException("bad maxPlayers");
        if (players < 0 || players > maxPlayers) throw new IllegalArgumentException("bad players");
        if (status == null) throw new IllegalArgumentException("bad status");
        if (seq < 0) throw new IllegalArgumentException("bad seq");
    }

    /** A new random 8-character room id, e.g. "k3f9x2ab". */
    public static String newRoomId() {
        String alphabet = "abcdefghijklmnopqrstuvwxyz0123456789";
        StringBuilder sb = new StringBuilder(8);
        for (int i = 0; i < 8; i++) sb.append(alphabet.charAt(RANDOM.nextInt(alphabet.length())));
        return sb.toString();
    }

    /** Removes '|' and control characters, trims, and shortens to 32 characters. */
    public static String cleanName(String raw) {
        if (raw == null) return DEFAULT_NAME;
        StringBuilder sb = new StringBuilder();
        raw.codePoints()
                .filter(cp -> cp != '|' && !Character.isISOControl(cp))
                .forEach(sb::appendCodePoint);
        String cleaned = sb.toString().trim();
        if (cleaned.codePointCount(0, cleaned.length()) > MAX_NAME_LENGTH) {
            cleaned = cleaned.substring(0, cleaned.offsetByCodePoints(0, MAX_NAME_LENGTH)).trim();
        }
        return cleaned.isEmpty() ? DEFAULT_NAME : cleaned;
    }

    /** True if both beacons say the same thing, ignoring the sequence counter. */
    public boolean sameContentAs(RoomBeacon other) {
        return other != null && equals(new RoomBeacon(other.roomId, other.roomName, other.hostIp,
                other.lobbyPort, other.gamePort, other.players, other.maxPlayers, other.status, seq));
    }

    /** The same room, announced as shutting down. */
    public RoomBeacon closed(long newSeq) {
        return new RoomBeacon(roomId, roomName, hostIp, lobbyPort, gamePort, players, maxPlayers,
                RoomStatus.CLOSED, newSeq);
    }

    public String encode() {
        return String.join("|", DiscoveryConfig.BEACON_MAGIC, String.valueOf(DiscoveryConfig.VERSION),
                roomId, roomName, hostIp, String.valueOf(lobbyPort), String.valueOf(gamePort),
                String.valueOf(players), String.valueOf(maxPlayers), status.name(), String.valueOf(seq));
    }

    public byte[] toBytes() {
        return encode().getBytes(StandardCharsets.UTF_8);
    }

    /** Parses a beacon line. Returns null for anything that is not a valid version-1 beacon. */
    public static RoomBeacon decode(String line) {
        if (line == null || line.length() > DiscoveryConfig.MAX_PACKET_BYTES) return null;
        String[] f = line.split("\\|", -1);
        if (f.length != FIELD_COUNT
                || !DiscoveryConfig.BEACON_MAGIC.equals(f[0])
                || !String.valueOf(DiscoveryConfig.VERSION).equals(f[1])) return null;
        try {
            return new RoomBeacon(f[2], f[3], f[4],
                    Integer.parseInt(f[5]), Integer.parseInt(f[6]),
                    Integer.parseInt(f[7]), Integer.parseInt(f[8]),
                    RoomStatus.parse(f[9]), Long.parseLong(f[10]));
        } catch (IllegalArgumentException e) {   // also covers NumberFormatException
            return null;
        }
    }

    private static boolean validPort(int port) {
        return port >= 1 && port <= 65_535;
    }
}

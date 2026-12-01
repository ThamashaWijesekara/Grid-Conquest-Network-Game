package game.discovery;

/** Member 5 self-test. Run: java -cp build\classes game.discovery.DiscoverySelfTest */
public final class DiscoverySelfTest {
    private DiscoverySelfTest() {
    }

    public static void main(String[] args) {
        testEncodeDecode();
        testRejectsBadBeacons();
        testNameCleaning();
        testStatus();
        System.out.println("All discovery checks passed");
    }

    private static RoomBeacon sample() {
        return new RoomBeacon("k3f9x2ab", "Lab A", "192.168.1.20", 9877, 9900, 2, 5, RoomStatus.PLAYING, 41);
    }

    private static void testEncodeDecode() {
        RoomBeacon beacon = sample();
        String line = beacon.encode();
        require(line.equals("GCBEACON|1|k3f9x2ab|Lab A|192.168.1.20|9877|9900|2|5|PLAYING|41"),
                "unexpected wire format: " + line);
        require(beacon.equals(RoomBeacon.decode(line)), "decode(encode(b)) != b");

        RoomBeacon closed = beacon.closed(42);
        require(closed.status() == RoomStatus.CLOSED && closed.seq() == 42, "closed() wrong");
        require(closed.equals(RoomBeacon.decode(closed.encode())), "CLOSED beacon round trip failed");
        require(RoomBeacon.newRoomId().matches("[a-z0-9]{8}"), "bad generated room id");
    }

    private static void testRejectsBadBeacons() {
        String good = sample().encode();
        String[] bad = {
                null, "", "hello", "GCPING|123",
                good.replace("GCBEACON", "XXBEACON"),                // wrong magic
                good.replace("GCBEACON|1|", "GCBEACON|2|"),          // unknown version
                good + "|extra",                                     // too many fields
                good.replace("|41", ""),                             // too few fields
                good.replace("192.168.1.20", "999.1.1.1"),           // invalid IP
                good.replace("192.168.1.20", "evil.example.com"),    // host names are not allowed
                good.replace("|9877|", "|0|"),                       // port out of range
                good.replace("|9900|", "|70000|"),
                good.replace("|2|5|", "|6|5|"),                      // more players than seats
                good.replace("|2|5|", "|-1|5|"),
                good.replace("PLAYING", "DANCING"),                  // unknown status
                good.replace("|41", "|-1"),                          // negative seq
                good.replace("|41", "|abc"),                         // not a number
                good.replace("k3f9x2ab", "K3F9|2AB"),                // bad room id
                good + "x".repeat(DiscoveryConfig.MAX_PACKET_BYTES), // oversized
        };
        for (String line : bad) {
            require(RoomBeacon.decode(line) == null, "accepted invalid beacon: " + line);
        }
    }

    private static void testNameCleaning() {
        require(RoomBeacon.cleanName("  Lab|A\n ").equals("LabA"), "'|' or control chars not removed");
        require(RoomBeacon.cleanName(null).equals(RoomBeacon.DEFAULT_NAME), "null name not defaulted");
        require(RoomBeacon.cleanName(" | ").equals(RoomBeacon.DEFAULT_NAME), "empty name not defaulted");
        require(RoomBeacon.cleanName("x".repeat(100)).length() == RoomBeacon.MAX_NAME_LENGTH, "long name not cut");

        RoomBeacon tricky = new RoomBeacon("abcdefgh", "Room|9999|evil", "10.0.0.5", 9877, 9900,
                0, 5, RoomStatus.WAITING, 0);
        require(tricky.roomName().equals("Room9999evil"), "name injection not cleaned");
        require(tricky.equals(RoomBeacon.decode(tricky.encode())), "cleaned name broke the round trip");
    }

    private static void testStatus() {
        require(RoomStatus.of(1, 5, false) == RoomStatus.WAITING, "1 player should be WAITING");
        require(RoomStatus.of(3, 5, false) == RoomStatus.PLAYING, "3 players should be PLAYING");
        require(RoomStatus.of(5, 5, false) == RoomStatus.FULL, "5/5 should be FULL");
        require(RoomStatus.of(3, 5, true) == RoomStatus.FINISHED, "game over should be FINISHED");
        require(RoomStatus.WAITING.joinable() && RoomStatus.PLAYING.joinable(), "open rooms not joinable");
        require(!RoomStatus.FULL.joinable() && !RoomStatus.CLOSED.joinable(), "closed rooms joinable");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}

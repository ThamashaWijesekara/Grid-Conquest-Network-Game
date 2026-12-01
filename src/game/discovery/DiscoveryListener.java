package game.discovery;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.StandardProtocolFamily;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.MembershipKey;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Lobby side of discovery. One background thread ("discovery-listener") with a NIO {@link Selector}
 * watching two {@link DatagramChannel}s:
 * <ul>
 *   <li><b>beacon channel</b>: bound to port 9878 and joined to 239.255.10.10 on the chosen adapter
 *       (the join returns a {@link MembershipKey}). SO_REUSEADDR lets several lobbies on one PC listen.</li>
 *   <li><b>ping channel</b>: a private, randomly numbered port. Pongs are unicast, and a unicast
 *       datagram to a shared port would reach only one of those lobbies.</li>
 * </ul>
 * Rooms are removed on a CLOSED beacon or after 5 s of silence. Every change is reported to
 * {@code onChange} (called on the listener thread) as an immutable, sorted list.
 */
public final class DiscoveryListener implements AutoCloseable {
    /** A ping without a reply for this long makes the room's ping unknown again. */
    private static final long PING_STALE_MS = 3 * DiscoveryConfig.PING_INTERVAL_MS;

    private final NetworkInterfaceSelector.Selection adapter;
    private final Consumer<List<DiscoveredRoom>> onChange;
    private final ByteBuffer buffer = ByteBuffer.allocate(DiscoveryConfig.MAX_PACKET_BYTES);
    private final SecureRandom random = new SecureRandom();

    /** Only touched by the listener thread. */
    private final Map<String, Entry> rooms = new HashMap<>();

    private DatagramChannel beaconChannel;
    private DatagramChannel pingChannel;
    private MembershipKey membership;
    private Selector selector;
    private Thread thread;
    private volatile boolean running;
    private volatile List<DiscoveredRoom> snapshot = List.of();
    private volatile long beaconsReceived;

    /** Mutable per-room state, private to the listener thread. */
    private static final class Entry {
        RoomBeacon beacon;
        InetSocketAddress source;
        long lastSeen;
        long pingMicros = -1;
        String pendingNonce;
        long pingSentNanos;
        long lastPongMillis;
    }

    public DiscoveryListener(NetworkInterfaceSelector.Selection adapter, Consumer<List<DiscoveredRoom>> onChange) {
        this.adapter = adapter;
        this.onChange = onChange;
    }

    public void start() throws IOException {
        beaconChannel = DatagramChannel.open(StandardProtocolFamily.INET);
        beaconChannel.setOption(StandardSocketOptions.SO_REUSEADDR, true);
        beaconChannel.bind(new InetSocketAddress(DiscoveryConfig.PORT));    // wildcard: required for multicast on Windows
        beaconChannel.setOption(StandardSocketOptions.IP_MULTICAST_IF, adapter.nif());
        membership = beaconChannel.join(DiscoveryConfig.group(), adapter.nif());
        beaconChannel.configureBlocking(false);

        pingChannel = DatagramChannel.open(StandardProtocolFamily.INET);
        pingChannel.bind(new InetSocketAddress(0));
        pingChannel.configureBlocking(false);

        selector = Selector.open();
        beaconChannel.register(selector, SelectionKey.OP_READ);
        pingChannel.register(selector, SelectionKey.OP_READ);

        running = true;
        thread = new Thread(this::loop, "discovery-listener");
        thread.setDaemon(true);
        thread.start();
    }

    /** Rooms currently visible, sorted by name. Safe to call from any thread. */
    public List<DiscoveredRoom> rooms() {
        return snapshot;
    }

    /** Valid beacons received since start; shown in the lobby's Network Info panel. */
    public long beaconsReceived() {
        return beaconsReceived;
    }

    public NetworkInterfaceSelector.Selection adapter() {
        return adapter;
    }

    private void loop() {
        long nextPing = 0;
        while (running) {
            try {
                selector.select(250);
                if (!running) break;
                for (SelectionKey key : selector.selectedKeys()) {
                    if (key.channel() == beaconChannel) readBeacons();
                    else readPongs();
                }
                selector.selectedKeys().clear();

                long now = System.currentTimeMillis();
                boolean changed = expireRooms(now);
                if (now >= nextPing) {
                    changed |= sendPings(now);
                    nextPing = now + DiscoveryConfig.PING_INTERVAL_MS;
                }
                if (changed) publish();
            } catch (IOException e) {
                if (running) System.err.println("discovery: " + e.getMessage());
            }
        }
    }

    private void readBeacons() throws IOException {
        boolean changed = false;
        SocketAddress from;
        while ((from = receive(beaconChannel)) != null) {
            RoomBeacon beacon = RoomBeacon.decode(text());
            if (beacon == null || !(from instanceof InetSocketAddress source)) continue;
            beaconsReceived++;

            Entry entry = rooms.get(beacon.roomId());
            if (beacon.status() == RoomStatus.CLOSED) {
                if (entry != null && beacon.seq() > entry.beacon.seq()) {
                    rooms.remove(beacon.roomId());
                    changed = true;
                }
                continue;
            }
            if (entry == null) {
                entry = new Entry();
                rooms.put(beacon.roomId(), entry);
            } else if (beacon.seq() <= entry.beacon.seq()) {
                continue;                                           // late or duplicated datagram
            }
            boolean contentChanged = !beacon.sameContentAs(entry.beacon);
            entry.beacon = beacon;
            entry.source = source;
            entry.lastSeen = System.currentTimeMillis();
            changed |= contentChanged;
        }
        if (changed) publish();
    }

    private void readPongs() throws IOException {
        boolean changed = false;
        SocketAddress from;
        while ((from = receive(pingChannel)) != null) {
            long now = System.nanoTime();
            String[] p = text().split("\\|", -1);
            if (p.length != 2 || !DiscoveryConfig.PONG.equals(p[0])) continue;
            for (Entry e : rooms.values()) {
                if (p[1].equals(e.pendingNonce) && from.equals(e.source)) {
                    e.pingMicros = Math.max(1, (now - e.pingSentNanos) / 1_000);
                    e.pendingNonce = null;
                    e.lastPongMillis = System.currentTimeMillis();
                    changed = true;
                }
            }
        }
        if (changed) publish();
    }

    /** Sends one ping per room; returns true if a ping became unknown (no reply for 3 s). */
    private boolean sendPings(long now) throws IOException {
        boolean changed = false;
        for (Entry e : rooms.values()) {
            if (e.pingMicros >= 0 && now - e.lastPongMillis > PING_STALE_MS) {
                e.pingMicros = -1;
                changed = true;
            }
            e.pendingNonce = Long.toString(random.nextLong() & Long.MAX_VALUE, 36);
            e.pingSentNanos = System.nanoTime();
            pingChannel.send(ByteBuffer.wrap((DiscoveryConfig.PING + "|" + e.pendingNonce)
                    .getBytes(StandardCharsets.UTF_8)), e.source);
        }
        return changed;
    }

    private boolean expireRooms(long now) {
        return rooms.values().removeIf(e -> now - e.lastSeen > DiscoveryConfig.ROOM_TIMEOUT_MS);
    }

    private SocketAddress receive(DatagramChannel channel) throws IOException {
        buffer.clear();
        SocketAddress from = channel.receive(buffer);
        buffer.flip();
        return from;
    }

    private String text() {
        return StandardCharsets.UTF_8.decode(buffer).toString();
    }

    private void publish() {
        List<DiscoveredRoom> list = new ArrayList<>();
        for (Entry e : rooms.values()) {
            list.add(new DiscoveredRoom(e.beacon, e.source, e.lastSeen, e.pingMicros));
        }
        list.sort(Comparator.comparing((DiscoveredRoom r) -> r.beacon().roomName().toLowerCase())
                .thenComparing(r -> r.beacon().roomId()));
        snapshot = List.copyOf(list);
        onChange.accept(snapshot);
    }

    /** Leaves the multicast group and closes both channels. Safe to call twice. */
    @Override
    public synchronized void close() {
        if (!running) return;
        running = false;
        selector.wakeup();
        try {
            thread.join(1_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        membership.drop();
        try {
            selector.close();
            beaconChannel.close();
            pingChannel.close();
        } catch (IOException ignored) {
        }
    }
}

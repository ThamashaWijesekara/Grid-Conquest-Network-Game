package game.discovery;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.StandardProtocolFamily;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.charset.StandardCharsets;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.regex.Pattern;

/**
 * Host side of discovery. One background thread ("discovery-beacon") with a NIO {@link Selector}:
 * <ul>
 *   <li>every 1.5 s it multicasts a {@link RoomBeacon} with the live player count to 239.255.10.10:9878;</li>
 *   <li>in between it answers "GCPING|nonce" datagrams with "GCPONG|nonce" so lobbies can measure ping.</li>
 * </ul>
 * {@link #close()} announces CLOSED (three times, because UDP may drop a datagram) so lobbies
 * remove the room at once instead of waiting for the 5 s timeout.
 */
public final class BeaconBroadcaster implements AutoCloseable {
    private static final Pattern NONCE = Pattern.compile("[a-z0-9]{1,16}");

    private final NetworkInterfaceSelector.Selection adapter;
    private final String roomId = RoomBeacon.newRoomId();
    private final String roomName;
    private final int lobbyPort;
    private final int gamePort;
    private final int maxPlayers;
    private final IntSupplier players;
    private final BooleanSupplier gameOver;
    private final Consumer<String> log;
    private final InetSocketAddress groupAddress =
            new InetSocketAddress(DiscoveryConfig.group(), DiscoveryConfig.PORT);
    private final ByteBuffer buffer = ByteBuffer.allocate(DiscoveryConfig.MAX_PACKET_BYTES);

    private DatagramChannel channel;
    private Selector selector;
    private Thread thread;
    private volatile boolean running;
    private volatile long seq;
    private boolean closed;

    /**
     * @param players  read on every beacon, e.g. the game server's live player count
     * @param gameOver read on every beacon; true is advertised as FINISHED
     */
    public BeaconBroadcaster(NetworkInterfaceSelector.Selection adapter, String roomName, int lobbyPort,
                             int gamePort, int maxPlayers, IntSupplier players, BooleanSupplier gameOver,
                             Consumer<String> log) {
        this.adapter = adapter;
        this.roomName = RoomBeacon.cleanName(roomName);
        this.lobbyPort = lobbyPort;
        this.gamePort = gamePort;
        this.maxPlayers = maxPlayers;
        this.players = players;
        this.gameOver = gameOver;
        this.log = log;
    }

    public void start() throws IOException {
        channel = DatagramChannel.open(StandardProtocolFamily.INET);
        channel.setOption(StandardSocketOptions.IP_MULTICAST_IF, adapter.nif());   // send out of the LAN adapter
        channel.setOption(StandardSocketOptions.IP_MULTICAST_TTL, DiscoveryConfig.TTL);
        channel.setOption(StandardSocketOptions.IP_MULTICAST_LOOP, true);           // lobbies on this PC see it too
        channel.bind(new InetSocketAddress(adapter.address(), 0));                 // any free port: pings come back here
        channel.configureBlocking(false);
        selector = Selector.open();
        channel.register(selector, SelectionKey.OP_READ);

        running = true;
        thread = new Thread(this::loop, "discovery-beacon");
        thread.setDaemon(true);
        thread.start();
        log.accept("discovery: announcing room \"" + roomName + "\" (" + roomId + ") from "
                + adapter.address().getHostAddress() + " on " + adapter.label() + " to "
                + DiscoveryConfig.GROUP_ADDRESS + ":" + DiscoveryConfig.PORT + " every "
                + DiscoveryConfig.BEACON_INTERVAL_MS + " ms");
    }

    public String roomId() {
        return roomId;
    }

    /** The beacon that would be sent right now. */
    public RoomBeacon currentBeacon() {
        int count = Math.max(0, Math.min(players.getAsInt(), maxPlayers));
        boolean over = gameOver.getAsBoolean();
        return new RoomBeacon(roomId, roomName, adapter.address().getHostAddress(), lobbyPort, gamePort,
                count, maxPlayers, RoomStatus.of(count, maxPlayers, over), seq);
    }

    private void loop() {
        long nextBeacon = 0;
        while (running) {
            try {
                long now = System.currentTimeMillis();
                if (now >= nextBeacon) {
                    send(currentBeacon());
                    seq++;
                    nextBeacon = now + DiscoveryConfig.BEACON_INTERVAL_MS;
                }
                selector.select(Math.max(1, nextBeacon - System.currentTimeMillis()));
                if (!running) break;
                selector.selectedKeys().clear();
                answerPings();
            } catch (IOException e) {
                if (running) log.accept("discovery: " + e.getMessage());
            }
        }
    }

    /** Drains every waiting datagram; answers well-formed pings, ignores everything else. */
    private void answerPings() throws IOException {
        while (true) {
            buffer.clear();
            SocketAddress from = channel.receive(buffer);
            if (from == null) return;                                   // nothing left (non-blocking)
            buffer.flip();
            String line = StandardCharsets.UTF_8.decode(buffer).toString();
            String[] p = line.split("\\|", -1);
            if (p.length == 2 && DiscoveryConfig.PING.equals(p[0]) && NONCE.matcher(p[1]).matches()) {
                channel.send(ByteBuffer.wrap((DiscoveryConfig.PONG + "|" + p[1])
                        .getBytes(StandardCharsets.UTF_8)), from);
            }
        }
    }

    private void send(RoomBeacon beacon) throws IOException {
        channel.send(ByteBuffer.wrap(beacon.toBytes()), groupAddress);
    }

    /** Stops the thread, then announces CLOSED three times, 50 ms apart. Safe to call twice. */
    @Override
    public synchronized void close() {
        if (closed || channel == null) return;
        closed = true;
        running = false;
        selector.wakeup();
        try {
            thread.join(2_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        try {
            RoomBeacon goodbye = currentBeacon().closed(seq + 1);
            for (int i = 0; i < 3; i++) {
                send(goodbye);
                if (i < 2) Thread.sleep(50);
            }
            log.accept("discovery: room \"" + roomName + "\" announced CLOSED");
        } catch (IOException | InterruptedException e) {
            log.accept("discovery: could not announce CLOSED (" + e.getMessage() + ")");
        }
        try {
            selector.close();
            channel.close();
        } catch (IOException ignored) {
        }
    }
}

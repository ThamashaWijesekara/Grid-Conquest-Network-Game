package game.discovery;

import game.security.SecureLobbyServer;
import game.security.SecurityConfig;
import game.server.GameServer;
import game.server.Protocol;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;

/**
 * "Main host": starts everything a room needs in ONE process, so the beacon can advertise the
 * ports that were really bound:
 * <ol>
 *   <li>the secure TLS lobby (Member 4) - port 9877, or a fallback if busy;</li>
 *   <li>the NIO game server (Member 3) - port 9900, or a fallback; JOIN requires the lobby token;</li>
 *   <li>the multicast beacon (Member 5) with the live player count.</li>
 * </ol>
 * Ctrl+C or "quit" announces CLOSED before exiting.
 */
public final class DiscoveryHost {
    private DiscoveryHost() {
    }

    private static final String USAGE = "Usage: Main host [--room NAME] [--lobby-port N] [--game-port N]"
            + " [--max-players N] [--iface NAME]";

    public static void main(String[] args) throws Exception {
        String room = defaultRoomName();
        int lobbyPort = SecurityConfig.LOBBY_PORT;
        int gamePort = Protocol.DEFAULT_PORT;
        int maxPlayers = Protocol.DEFAULT_MAX_PLAYERS;
        String iface = null;
        try {
            for (int i = 0; i < args.length; i++) {
                switch (args[i]) {
                    case "--room" -> room = args[++i];
                    case "--lobby-port" -> lobbyPort = Integer.parseInt(args[++i]);
                    case "--game-port" -> gamePort = Integer.parseInt(args[++i]);
                    case "--max-players" -> maxPlayers = Integer.parseInt(args[++i]);
                    case "--iface" -> iface = args[++i];
                    default -> throw new IllegalArgumentException(args[i]);
                }
            }
        } catch (RuntimeException e) {    // unknown flag, missing value or not a number
            System.err.println(USAGE);
            System.exit(2);
        }

        if (!ClassroomTls.useDefaultKeyStore()) {
            System.err.println(ClassroomTls.missingMessage());
            System.exit(1);
        }
        NetworkInterfaceSelector.Selection adapter;
        try {
            adapter = NetworkInterfaceSelector.select(iface);
        } catch (SocketException e) {
            System.err.println(e.getMessage());
            System.exit(1);
            return;
        }

        // 1. Secure lobby: bind first (so the real port is known), then accept on its own thread.
        SecureLobbyServer lobby = new SecureLobbyServer(lobbyPort, DiscoveryConfig.fallbackPorts(lobbyPort));
        int actualLobbyPort = lobby.bind();
        Thread lobbyThread = new Thread(() -> {
            try {
                lobby.start();
            } catch (IOException e) {
                System.err.println("secure lobby stopped: " + e.getMessage());
            }
        }, "secure-lobby");
        lobbyThread.setDaemon(true);
        lobbyThread.start();

        // 2. Game server, accepting only players who logged in at the lobby above.
        GameServer.Config cfg = new GameServer.Config();
        cfg.port = gamePort;
        cfg.fallbackPorts = DiscoveryConfig.fallbackPorts(gamePort);
        cfg.maxPlayers = maxPlayers;
        cfg.requireLobbyTokens();
        GameServer server = new GameServer(cfg);
        server.start();
        int actualGamePort = server.getPort();

        // 3. Beacon with the ports that were actually bound and the live player count.
        BeaconBroadcaster beacon = new BeaconBroadcaster(adapter, room, actualLobbyPort, actualGamePort,
                maxPlayers, server::playerCount, server::isGameOver, System.out::println);
        beacon.start();

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            beacon.close();       // CLOSED first, while the network is certainly still up
            server.stop();
        }, "host-shutdown"));

        printBanner(beacon, adapter, lobbyPort, actualLobbyPort, gamePort, actualGamePort);
        Thread console = new Thread(() -> console(beacon), "host-console");
        console.setDaemon(true);
        console.start();
        server.awaitStop();
    }

    private static void printBanner(BeaconBroadcaster beacon, NetworkInterfaceSelector.Selection adapter,
                                    int lobbyWanted, int lobbyPort, int gameWanted, int gamePort) {
        RoomBeacon b = beacon.currentBeacon();
        System.out.println();
        System.out.println("=== Grid Conquest room \"" + b.roomName() + "\" is open ===");
        System.out.println("  Host IP       : " + b.hostIp() + "  (" + adapter.label() + ")"
                + (adapter.fallback() ? "  [loopback only: this PC]" : ""));
        System.out.println("  Secure lobby  : TLS port " + lobbyPort + moved(lobbyWanted, lobbyPort));
        System.out.println("  Game server   : TCP port " + gamePort + moved(gameWanted, gamePort));
        System.out.println("  Discovery     : " + DiscoveryConfig.GROUP_ADDRESS + ":" + DiscoveryConfig.PORT
                + ", every " + DiscoveryConfig.BEACON_INTERVAL_MS + " ms, TTL " + DiscoveryConfig.TTL);
        System.out.println("  Commands      : status | quit   (Ctrl+C also closes the room)");
        System.out.println();
    }

    private static String moved(int wanted, int actual) {
        return wanted == actual ? "" : "  (port " + wanted + " was busy)";
    }

    private static void console(BeaconBroadcaster beacon) {
        try (BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = in.readLine()) != null) {
                switch (line.trim().toLowerCase()) {
                    case "status" -> System.out.println(beacon.currentBeacon().encode());
                    case "quit", "exit" -> System.exit(0);     // runs the shutdown hook -> CLOSED
                    case "" -> { }
                    default -> System.out.println("commands: status | quit");
                }
            }
        } catch (IOException ignored) {
        }
    }

    /** "Room on LAB-PC-07", from the Windows computer name, else a generic name. */
    private static String defaultRoomName() {
        String pc = System.getenv("COMPUTERNAME");
        if (pc == null || pc.isBlank()) pc = System.getenv("HOSTNAME");
        return pc == null || pc.isBlank() ? RoomBeacon.DEFAULT_NAME : "Room on " + pc;
    }
}

# Grid Conquest Arena (Java Network Programming Project)

## Implemented Modules
- **UDP Real-Time Sync (`game.udp`)**: Live hover position, dice roll broadcast, cell claims, join events, and turn handoff over UDP (`DatagramSocket` / `DatagramPacket`).
- **Interactive Game Board (`game.ui.InteractiveGridFrame`)**: 10x10 territory capture grid with dice roll animation, fair turn rotation, and score tracking.
- **Secure Lobby (`game.security`)**: TLS login, salted PBKDF2 password hashing, expiring authentication tokens, HMAC-SHA256 packet integrity, replay protection, and packet validation.
- **Multi-Threaded NIO Game Server (`game.server`)**: one Java NIO `Selector` thread for all sockets, a worker thread pool for game logic, and a lock-protected authoritative `GameRoom` (server-rolled dice, turn order, turn timer) hosting up to 5 concurrent players over TCP. Details in [`docs/MEMBER3_SERVER.md`](docs/MEMBER3_SERVER.md).
- **LAN Discovery & Lobby (`game.discovery`)**: rooms announce themselves by NIO multicast (`DatagramChannel`, `Selector`, `MembershipKey`) and appear in a Swing lobby with live player counts and ping; adapter selection with `NetworkInterface`, manual addresses checked with `InetAddress`, and port fallback for the lobby and game server. See [Member 05](#member-05-lan-discovery--lobby).

## Pending Group Modules (To Integrate)
- **Member 02**: TCP Programming (reliable state/move channel)

## Member 04 Security Flow

1. A player logs in to the lobby over an encrypted `SSLSocket` connection.
2. The lobby verifies a salted PBKDF2 password hash and returns a signed 30-minute token.
3. Every UDP message contains the token, timestamp, random nonce, and HMAC-SHA256 signature.
4. Receivers reject invalid tokens, changed packets, player impersonation, packets older than 10 seconds, replayed packets, and invalid game values.

This is intentionally a small classroom implementation. Users are stored in memory and `P1` through `P5` have the demo password `player123`.

## Compile and Run

Requirements: JDK 17 or newer and PowerShell.

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\setup-security.ps1
New-Item -ItemType Directory -Force build\classes | Out-Null
javac -d build\classes (Get-ChildItem -Recurse src -Filter *.java | ForEach-Object FullName)
```

Start the secure lobby in the first terminal:

```powershell
java "-Djavax.net.ssl.keyStore=config/grid-conquest.p12" "-Djavax.net.ssl.keyStorePassword=changeit" -cp build\classes Main server
```

Start each player in another terminal. The same local certificate is used as the classroom trust store:

```powershell
java "-Djavax.net.ssl.trustStore=config/grid-conquest.p12" "-Djavax.net.ssl.trustStorePassword=changeit" -cp build\classes Main P1 RED
```

Use `P2 BLUE`, `P3 GREEN`, and so on for other players. This opens the LAN lobby (see [Member 05](#member-05-lan-discovery--lobby)), which finds rooms on other computers by itself; add `--classic` for the original dialogs, which log in to `localhost`. Copy only the trusted certificate/trust store to clients. Never copy a production server's private key.

All machines must set the same `GRID_SECURITY_SECRET` environment variable. The included default exists only to make the classroom demonstration easy to run.

## Security Test

```powershell
java -cp build\classes game.security.SecuritySelfTest
```

The test verifies correct and incorrect passwords, modified tokens, modified packets, replayed packets, and lobby authentication. With the TLS server running, test the real secure socket too:

```powershell
java "-Djavax.net.ssl.trustStore=config/grid-conquest.p12" "-Djavax.net.ssl.trustStorePassword=changeit" -cp build\classes game.security.SecuritySelfTest tls
```

## Member 03 Multi-Threaded NIO Game Server

Compile as shown above, then start the server (default TCP port `9900`, all network interfaces):

```powershell
java -cp build\classes Main game-server
```

Optional flags: `--port N`, `--workers N`, `--max-players N`, `--turn-seconds N`, `--idle-seconds N`, `--require-token`, `--quiet`.
`--idle-seconds N` drops connections silent for `N` seconds (`0` by default, since waiting for your turn is silent).
With `--require-token` a client must present the token issued by the secure lobby in `JOIN|id|token`
(same `GRID_SECURITY_SECRET` as the lobby). Type `status`, `players`, `kick <id>` or `quit` in the server console.

Play without opening GUI windows - one terminal per scripted player (arguments: host, port, id, think-time in ms):

```powershell
java -cp build\classes Main game-bot 127.0.0.1 9900 P1 300
java -cp build\classes Main game-bot 127.0.0.1 9900 P2 300
java -cp build\classes Main game-bot 127.0.0.1 9900 P3 300
```

Against a server started with `--require-token`, add `auto` as a fifth argument so each bot signs its own token.

Automated concurrency tests (join races, rule enforcement, turn-timer races, disconnect hand-over, 8000-message hover flood, 900-connection churn, lobby-token checks). Exit code `0` means every check passed:

```powershell
java -cp build\classes Main game-stress
```

Current integration status: the GUI still plays through the UDP layer. The server's event names (`JOIN`, `HOVER`, `DICE`, `CLAIM`, `TURN_DONE`) match `UdpEventListener` one-to-one, and `game.server.demo.BotClient` is a working reference for a client that talks to the server.

## Member 05 LAN Discovery & Lobby

Players no longer need to know the server's IP address. A host announces its room on the local network,
and every player's lobby window lists the rooms it hears.

### Run it

Compile as shown above. On the host computer, one command starts the secure lobby, the game server
(lobby token required) and the room announcements together:

```powershell
java -cp build\classes Main host --room "Lab A"
```

Optional flags: `--lobby-port N`, `--game-port N`, `--max-players N`, `--iface NAME`.
Type `status` to see the current announcement, and `quit` (or Ctrl+C) to close the room.

On each player's computer, open the lobby:

```powershell
java -cp build\classes Main P1 RED
```

Pick the room, enter the password (`player123` for `P1`-`P5`) and press **JOIN ROOM**. The lobby logs in at
that room's secure lobby over TLS, then opens the game connected to that room's game server.
If multicast is blocked on the network, type the host's IP address under **Connect by address** instead.

`Main host` and the lobby use `config/grid-conquest.p12` automatically when no `-Djavax.net.ssl...` options
are given, so every computer needs that file (from `setup-security.ps1` on the host) and the same
`GRID_SECURITY_SECRET`.

### How it works

| Part | Detail |
|---|---|
| Multicast group | `239.255.10.10`, UDP port `9878`, TTL `1` (never leaves the local subnet) |
| Announcement | every 1.5 s: `GCBEACON\|1\|roomId\|name\|hostIp\|lobbyPort\|gamePort\|players\|max\|status\|seq` |
| Status | `WAITING`, `PLAYING`, `FULL`, `FINISHED`, `CLOSED` (players read live from the game server) |
| Room removed | at once on a `CLOSED` announcement (sent on `quit` / Ctrl+C), or after 5 s of silence |
| Ping | the lobby sends `GCPING\|nonce` to each room once a second; the host answers `GCPONG\|nonce` |
| Port fallback | if busy, the lobby tries `9879`-`9887` and the game server `9901`-`9909`, then any free port; the announcement carries the ports actually used |
| Adapter | the real Wi-Fi/Ethernet card: loopback, VPN, VirtualBox/VMware/Hyper-V/WSL/Docker and Bluetooth adapters are skipped |

Both ends use one background thread each with a non-blocking `DatagramChannel` and a `Selector`.
The lobby's channel joins the group on the chosen adapter (`channel.join(group, nif)` returns a
`MembershipKey`, dropped when the lobby closes) and uses `SO_REUSEADDR`, so several lobbies can run on one computer.

### Troubleshooting

List the network adapters, the one discovery picked and why, then watch for rooms in the console:

```powershell
java -cp build\classes Main discover --listen
```

- **No rooms appear on other computers**: all computers must be on the same Wi-Fi or switch. Allow Java when
  Windows Firewall asks (Private networks), or add the rules below in an administrator PowerShell.
- **The wrong adapter is used**: pass `--iface` with a name or IP from `Main discover`, for example `--iface 192.168.1.20`.
- **Multicast is blocked** (common on campus Wi-Fi): use **Connect by address** with the host's IP.

```powershell
netsh advfirewall firewall add rule name="Grid Conquest UDP" dir=in action=allow protocol=UDP localport="9876,9878"
netsh advfirewall firewall add rule name="Grid Conquest TCP" dir=in action=allow protocol=TCP localport="9877,9879-9887,9900-9909"
```

### Self-test

```powershell
java -cp build\classes game.discovery.DiscoverySelfTest
```

Checks the announcement format (round trip, rejection of malformed packets, name cleaning, status rules)
and port fallback for the game server and the secure lobby.

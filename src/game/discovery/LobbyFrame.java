package game.discovery;

import game.security.SecureLobbyClient;
import game.ui.InteractiveGridFrame;

import javax.net.ssl.SSLException;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.JTableHeader;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.regex.Pattern;

/**
 * The LAN lobby window (Member 5). Replaces the old JOptionPane dialogs:
 * <ul>
 *   <li>a live table of rooms found by multicast discovery, with ping;</li>
 *   <li>a Network Info panel: this PC's IP, adapter and the multicast group;</li>
 *   <li>manual host + port entry, checked with {@link InetAddress}, for networks that block multicast;</li>
 *   <li>player ID, colour and password, then login at the chosen room's secure lobby and
 *       hand-off to {@link InteractiveGridFrame} with the room's host and game port.</li>
 * </ul>
 */
public final class LobbyFrame extends JFrame {
    private static final long serialVersionUID = 1L;

    // Same palette as InteractiveGridFrame, so the lobby and the game look like one app.
    private static final Color BG_DARK = new Color(8, 12, 21);
    private static final Color PANEL_DARK = new Color(15, 23, 42);
    private static final Color CARD_DARK = new Color(24, 34, 56);
    private static final Color BORDER = new Color(51, 65, 85);
    private static final Color TEXT = new Color(226, 232, 240);
    private static final Color MUTED = new Color(148, 163, 184);
    private static final Color ACCENT_GOLD = new Color(250, 204, 21);
    private static final Color ACCENT_GREEN = new Color(34, 197, 94);
    private static final Color ACCENT_CYAN = new Color(56, 189, 248);
    private static final Color ACCENT_RED = new Color(248, 113, 113);

    private static final Pattern PLAYER_ID = Pattern.compile("[A-Z0-9_]{2,16}");
    private static final String[] COLORS = {"RED", "BLUE", "GREEN", "PURPLE", "ORANGE"};

    /** Where Join will log in: a discovered room or a manually entered address. */
    private record Target(String label, String host, int lobbyPort, int gamePort, String roomId) {
    }

    private final transient RoomTableModel model = new RoomTableModel();
    private final JTable table = new JTable(model);
    private final JLabel searchLabel = new JLabel();

    private final JLabel ipValue = infoValue("-");
    private final JLabel adapterValue = infoValue("-");
    private final JLabel groupValue = infoValue(DiscoveryConfig.GROUP_ADDRESS + ":" + DiscoveryConfig.PORT
            + "  ·  TTL " + DiscoveryConfig.TTL);
    private final JLabel listenerValue = infoValue("starting...");
    private String listenerState = "starting...";

    private final JTextField hostField = new JTextField();
    private final JTextField lobbyPortField = new JTextField("9877", 5);
    private final JTextField gamePortField = new JTextField("9900", 5);
    private final JButton useAddressButton = new JButton("Use address");

    private final JTextField idField = new JTextField();
    private final JComboBox<String> colorBox = new JComboBox<>(COLORS);
    private final JPasswordField passwordField = new JPasswordField();
    private final JLabel targetLabel = new JLabel("Choose a room or enter an address");
    private final JButton joinButton = new JButton("JOIN ROOM");
    private final JLabel messageLabel = new JLabel(" ");

    private transient DiscoveryListener listener;
    private transient Target target;
    private boolean busy;
    private boolean restoringSelection;

    private LobbyFrame(String playerId, String color, String iface) {
        setTitle("GRID CONQUEST // LAN Lobby");
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setSize(1080, 740);                      // same size as the game window
        setMinimumSize(new Dimension(900, 600));
        setLocationRelativeTo(null);
        getContentPane().setBackground(BG_DARK);
        setLayout(new BorderLayout(14, 14));

        add(buildHeader(), BorderLayout.NORTH);
        add(buildRoomsCard(), BorderLayout.CENTER);
        add(buildSidePanel(), BorderLayout.EAST);
        add(buildMessageBar(), BorderLayout.SOUTH);

        if (playerId != null) idField.setText(playerId.trim().toUpperCase());
        if (color != null) colorBox.setSelectedItem(color.trim().toUpperCase());
        if (!ClassroomTls.useDefaultTrustStore()) showMessage(ClassroomTls.missingMessage(), ACCENT_RED);

        startDiscovery(iface);
        new Timer(1_000, e -> refreshNetworkInfo()).start();
        refreshJoinButton();
    }

    /** Entry point used by InteractiveGridFrame.main: "Main [ID] [COLOUR] [--iface NAME]". */
    public static void open(String[] args) {
        String id = null;
        String color = null;
        String iface = null;
        List<String> positional = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            if ("--iface".equals(args[i]) && i + 1 < args.length) iface = args[++i];
            else if (!args[i].startsWith("--")) positional.add(args[i]);
        }
        if (!positional.isEmpty()) id = positional.get(0);
        if (positional.size() > 1) color = positional.get(1);

        String finalId = id;
        String finalColor = color;
        String finalIface = iface;
        SwingUtilities.invokeLater(() -> new LobbyFrame(finalId, finalColor, finalIface).setVisible(true));
    }

    // =====================================================================================
    //  Discovery
    // =====================================================================================

    private void startDiscovery(String iface) {
        try {
            NetworkInterfaceSelector.Selection adapter = NetworkInterfaceSelector.select(iface);
            ipValue.setText(adapter.addressWithPrefix());
            String name = adapter.nif().getDisplayName();
            adapterValue.setText(name.length() > 30 ? name.substring(0, 29) + "…" : name);
            adapterValue.setToolTipText(adapter.label());
            listener = new DiscoveryListener(adapter, rooms -> SwingUtilities.invokeLater(() -> showRooms(rooms)));
            listener.start();
            listenerState = adapter.fallback() ? "loopback only" : "listening";
            listenerValue.setForeground(adapter.fallback() ? ACCENT_GOLD : ACCENT_GREEN);
            refreshNetworkInfo();
        } catch (Exception e) {
            listener = null;
            listenerState = "unavailable";
            listenerValue.setText(listenerState);
            listenerValue.setForeground(ACCENT_RED);
            showMessage("Discovery unavailable (" + e.getMessage() + "). Enter the host address manually.",
                    ACCENT_GOLD);
        }
        updateSearchLabel();
    }

    private void showRooms(List<DiscoveredRoom> rooms) {
        String selectedId = target == null ? null : target.roomId();
        model.setRooms(rooms);
        updateSearchLabel();
        if (selectedId == null) return;

        int row = model.indexOf(selectedId);
        if (row < 0) {                                   // the room we picked has gone (CLOSED or timed out)
            target = null;
            table.clearSelection();
            showMessage("That room has closed. Pick another one.", ACCENT_GOLD);
        } else {
            restoringSelection = true;                    // not a user click: keep the current message
            table.getSelectionModel().setSelectionInterval(row, row);   // keep the selection across refreshes
            restoringSelection = false;
            target = targetFor(model.get(row));
        }
        refreshJoinButton();
    }

    private void onRowSelected() {
        int row = table.getSelectedRow();
        if (row < 0 || busy || restoringSelection) return;
        DiscoveredRoom room = model.get(row);
        target = targetFor(room);
        if (room.beacon().status().joinable()) showMessage(" ", TEXT);
        else showMessage("\"" + room.beacon().roomName() + "\" is " + room.beacon().status() + " and cannot be joined.",
                ACCENT_GOLD);
        refreshJoinButton();
    }

    private static Target targetFor(DiscoveredRoom room) {
        RoomBeacon b = room.beacon();
        return new Target(b.roomName(), b.hostIp(), b.lobbyPort(), b.gamePort(), b.roomId());
    }

    private void refreshNetworkInfo() {
        if (listener != null) {
            listenerValue.setText(listenerState + "  ·  " + listener.beaconsReceived() + " beacons heard");
        }
    }

    private void updateSearchLabel() {
        int n = model.getRowCount();
        if (listener == null) searchLabel.setText("Discovery is off - use the manual address on the right.");
        else if (n == 0) searchLabel.setText("Searching for rooms on " + DiscoveryConfig.GROUP_ADDRESS + "...  "
                + "(start one with: Main host --room \"My Room\")");
        else searchLabel.setText(n + (n == 1 ? " room" : " rooms") + " found on this network");
    }

    // =====================================================================================
    //  Manual address
    // =====================================================================================

    /** Checks the typed address with InetAddress on a background thread (a host name may need DNS). */
    private void useManualAddress() {
        String rawHost = hostField.getText().trim();
        String lobbyText = lobbyPortField.getText().trim();
        int colon = rawHost.lastIndexOf(':');
        if (colon > 0 && rawHost.indexOf(':') == colon) {          // "192.168.1.20:9879" typed in one field
            lobbyText = rawHost.substring(colon + 1);
            rawHost = rawHost.substring(0, colon);
            hostField.setText(rawHost);
            lobbyPortField.setText(lobbyText);
        }
        int lobbyPort = parsePort(lobbyText);
        int gamePort = parsePort(gamePortField.getText().trim());
        if (rawHost.isEmpty()) {
            showMessage("Enter the host's IP address, e.g. 192.168.1.20", ACCENT_RED);
            return;
        }
        if (lobbyPort < 0 || gamePort < 0) {
            showMessage("Ports must be numbers from 1 to 65535.", ACCENT_RED);
            return;
        }

        String host = rawHost;
        useAddressButton.setEnabled(false);
        showMessage("Checking " + host + " ...", MUTED);
        new SwingWorker<InetAddress, Void>() {
            @Override
            protected InetAddress doInBackground() throws Exception {
                return InetAddress.getByName(host);
            }

            @Override
            protected void done() {
                useAddressButton.setEnabled(true);
                try {
                    InetAddress address = get();
                    String problem = unusableReason(address);
                    if (problem != null) {
                        showMessage(host + " " + problem, ACCENT_RED);
                        return;
                    }
                    String ip = address.getHostAddress();
                    table.clearSelection();
                    target = new Target(host.equals(ip) ? ip : host + " (" + ip + ")", ip, lobbyPort, gamePort, null);
                    showMessage("Address OK: " + ip + ". Enter your password and join.", ACCENT_GREEN);
                    passwordField.requestFocusInWindow();
                } catch (ExecutionException e) {
                    showMessage("Unknown host \"" + host + "\". Check the IP address.", ACCENT_RED);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                refreshJoinButton();
            }
        }.execute();
    }

    /** Null if the address can be a game host, otherwise why not. */
    private static String unusableReason(InetAddress a) {
        if (a.isAnyLocalAddress()) return "is a wildcard address (0.0.0.0), not a host.";
        if (a.isMulticastAddress()) return "is a multicast group, not a host.";
        if (a.isLinkLocalAddress()) return "is a link-local (169.254.x.x) address; that PC has no proper LAN address.";
        return null;
    }

    private static int parsePort(String text) {
        try {
            int port = Integer.parseInt(text);
            return port >= 1 && port <= 65_535 ? port : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    // =====================================================================================
    //  Join: secure login, then hand-off to the game window
    // =====================================================================================

    private void join() {
        if (busy || target == null) return;
        String id = idField.getText().trim().toUpperCase();
        idField.setText(id);
        if (!PLAYER_ID.matcher(id).matches()) {
            showMessage("Player ID: 2-16 characters, letters, digits or _ (e.g. P1).", ACCENT_RED);
            return;
        }
        char[] password = passwordField.getPassword();
        if (password.length == 0) {
            showMessage("Enter your password.", ACCENT_RED);
            return;
        }

        Target t = target;
        String colorName = (String) colorBox.getSelectedItem();
        busy = true;
        refreshJoinButton();
        showMessage("Logging in to " + t.host() + ":" + t.lobbyPort() + " over TLS ...", MUTED);

        new SwingWorker<String, Void>() {
            @Override
            protected String doInBackground() throws Exception {
                try {
                    return new SecureLobbyClient(t.host(), t.lobbyPort()).login(id, password);
                } finally {
                    Arrays.fill(password, '\0');
                }
            }

            @Override
            protected void done() {
                busy = false;
                try {
                    String response = get();
                    if (response != null && response.startsWith("AUTH_OK|")) {
                        String token = response.substring("AUTH_OK|".length());
                        openGame(id, colorName, token, t);
                        return;
                    }
                    showMessage(response != null && response.startsWith("AUTH_FAILED")
                            ? "Wrong player ID or password." : "Login refused: " + response, ACCENT_RED);
                } catch (ExecutionException e) {
                    showMessage(explain(e.getCause(), t), ACCENT_RED);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                passwordField.setText("");
                refreshJoinButton();
            }
        }.execute();
    }

    private void openGame(String id, String colorName, String token, Target t) {
        if (listener != null) listener.close();     // leave the multicast group: we are in a game now
        dispose();
        new InteractiveGridFrame(id, InteractiveGridFrame.parseColorArg(colorName), token, t.host(), t.gamePort())
                .setVisible(true);
    }

    private static String explain(Throwable e, Target t) {
        String where = t.host() + ":" + t.lobbyPort();
        if (e instanceof ConnectException) return "No secure lobby is listening at " + where + ".";
        if (e instanceof NoRouteToHostException || e instanceof SocketTimeoutException)
            return "Cannot reach " + where + " (wrong IP or a firewall).";
        if (e instanceof UnknownHostException) return "Unknown host " + t.host() + ".";
        if (e instanceof SSLException) return "TLS failed: this PC does not trust the lobby's certificate "
                + "(copy config/grid-conquest.p12 from the host).";
        return "Cannot reach the secure lobby: " + e.getMessage();
    }

    private void refreshJoinButton() {
        boolean joinable = target != null && !busy
                && (target.roomId() == null || roomStillJoinable(target.roomId()));
        joinButton.setEnabled(joinable);
        joinButton.setText(busy ? "CONNECTING..." : "JOIN ROOM");
        targetLabel.setText(target == null ? "Choose a room or enter an address"
                : "<html><b>" + escape(target.label()) + "</b><br>" + target.host()
                + " &middot; lobby " + target.lobbyPort() + " &middot; game " + target.gamePort() + "</html>");
    }

    private boolean roomStillJoinable(String roomId) {
        int row = model.indexOf(roomId);
        return row >= 0 && model.get(row).beacon().status().joinable();
    }

    private void showMessage(String text, Color color) {
        messageLabel.setText(text);
        messageLabel.setForeground(color);
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    // =====================================================================================
    //  Layout
    // =====================================================================================

    private JPanel buildHeader() {
        JPanel header = new JPanel(new BorderLayout());
        header.setBackground(PANEL_DARK);
        header.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, new Color(36, 48, 72)),
                new EmptyBorder(12, 20, 12, 20)));

        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        left.setOpaque(false);
        JLabel title = new JLabel("GRID CONQUEST ARENA");
        title.setFont(new Font("SansSerif", Font.BOLD, 21));
        title.setForeground(Color.WHITE);
        JLabel badge = new JLabel("LAN LOBBY");
        badge.setOpaque(true);
        badge.setBackground(new Color(30, 58, 138));
        badge.setForeground(ACCENT_CYAN);
        badge.setFont(new Font("SansSerif", Font.BOLD, 11));
        badge.setBorder(new EmptyBorder(3, 8, 3, 8));
        left.add(title);
        left.add(badge);
        header.add(left, BorderLayout.WEST);
        return header;
    }

    private JPanel buildRoomsCard() {
        JPanel card = card("ROOMS ON THIS NETWORK");
        card.setBorder(BorderFactory.createCompoundBorder(new EmptyBorder(0, 18, 0, 0), card.getBorder()));

        table.setBackground(CARD_DARK);
        table.setForeground(TEXT);
        table.setGridColor(BORDER);
        table.setRowHeight(30);
        table.setFont(new Font("SansSerif", Font.PLAIN, 13));
        table.setSelectionBackground(new Color(30, 58, 138));
        table.setSelectionForeground(Color.WHITE);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setFillsViewportHeight(true);
        table.setShowVerticalLines(false);
        table.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) onRowSelected();
        });
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2) passwordField.requestFocusInWindow();
            }
        });
        table.setDefaultRenderer(Object.class, new RoomCellRenderer());
        int[] widths = {190, 120, 100, 70, 90, 70};
        for (int i = 0; i < widths.length; i++) table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);

        JTableHeader header = table.getTableHeader();
        header.setBackground(PANEL_DARK);
        header.setForeground(MUTED);
        header.setFont(new Font("SansSerif", Font.BOLD, 11));
        header.setReorderingAllowed(false);

        JScrollPane scroll = new JScrollPane(table);
        scroll.getViewport().setBackground(CARD_DARK);
        scroll.setBorder(new LineBorder(BORDER, 1, true));

        searchLabel.setForeground(MUTED);
        searchLabel.setFont(new Font("SansSerif", Font.PLAIN, 12));
        searchLabel.setBorder(new EmptyBorder(8, 2, 0, 0));

        card.add(scroll, BorderLayout.CENTER);
        card.add(searchLabel, BorderLayout.SOUTH);
        return card;
    }

    /** Three cards at their natural height; scrolls instead of cutting off JOIN on small screens. */
    private JComponent buildSidePanel() {
        JPanel side = new WidthTrackingPanel();
        side.setLayout(new BoxLayout(side, BoxLayout.Y_AXIS));
        side.setBackground(BG_DARK);
        side.setBorder(new EmptyBorder(0, 0, 0, 18));
        JPanel[] cards = {buildNetworkInfo(), buildManualCard(), buildPlayerCard()};
        for (int i = 0; i < cards.length; i++) {
            cards[i].setMaximumSize(new Dimension(Integer.MAX_VALUE, cards[i].getPreferredSize().height));
            if (i > 0) side.add(Box.createVerticalStrut(10));
            side.add(cards[i]);
        }
        side.add(Box.createVerticalGlue());

        JScrollPane scroll = new JScrollPane(side, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setBorder(null);
        scroll.getViewport().setBackground(BG_DARK);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        scroll.setPreferredSize(new Dimension(360, 0));
        return scroll;
    }

    private JPanel buildNetworkInfo() {
        JPanel card = card("NETWORK INFO");
        JPanel grid = new JPanel(new GridBagLayout());
        grid.setOpaque(false);
        addRow(grid, 0, "Local IP", ipValue);
        addRow(grid, 1, "Adapter", adapterValue);
        addRow(grid, 2, "Multicast", groupValue);
        addRow(grid, 3, "Discovery", listenerValue);
        card.add(grid, BorderLayout.CENTER);
        return card;
    }

    private JPanel buildManualCard() {
        JPanel card = card("CONNECT BY ADDRESS");
        JPanel grid = new JPanel(new GridBagLayout());
        grid.setOpaque(false);
        styleField(hostField);
        styleField(lobbyPortField);
        styleField(gamePortField);
        hostField.setToolTipText("IP address or host name, e.g. 192.168.1.20 (or 192.168.1.20:9879)");
        styleButton(useAddressButton, new Color(51, 65, 85), TEXT);
        useAddressButton.setText("Use");
        useAddressButton.addActionListener(e -> useManualAddress());
        hostField.addActionListener(e -> useManualAddress());
        JPanel hostRow = new JPanel(new BorderLayout(6, 0));
        hostRow.setOpaque(false);
        hostRow.add(hostField, BorderLayout.CENTER);
        hostRow.add(useAddressButton, BorderLayout.EAST);
        addRow(grid, 0, "Host IP", hostRow);

        JPanel ports = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        ports.setOpaque(false);
        ports.add(lobbyPortField);
        ports.add(smallLabel("  game "));
        ports.add(gamePortField);
        addRow(grid, 1, "Lobby port", ports);
        card.add(grid, BorderLayout.CENTER);
        return card;
    }

    private JPanel buildPlayerCard() {
        JPanel card = card("PLAYER");
        JPanel grid = new JPanel(new GridBagLayout());
        grid.setOpaque(false);
        styleField(idField);
        styleField(passwordField);
        colorBox.setFont(new Font("SansSerif", Font.PLAIN, 13));
        addRow(grid, 0, "Player ID", idField);
        addRow(grid, 1, "Colour", colorBox);
        addRow(grid, 2, "Password", passwordField);

        JLabel hint = smallLabel("Demo accounts: P1-P5 / player123");
        GridBagConstraints h = new GridBagConstraints();
        h.gridx = 1;
        h.gridy = 3;
        h.anchor = GridBagConstraints.WEST;
        grid.add(hint, h);

        targetLabel.setForeground(TEXT);
        targetLabel.setFont(new Font("SansSerif", Font.PLAIN, 12));
        targetLabel.setBorder(new EmptyBorder(10, 0, 8, 0));

        styleButton(joinButton, ACCENT_GREEN, BG_DARK);
        joinButton.setFont(new Font("SansSerif", Font.BOLD, 15));
        joinButton.addActionListener(e -> join());
        passwordField.addActionListener(e -> join());

        JPanel bottom = new JPanel(new BorderLayout());
        bottom.setOpaque(false);
        bottom.add(targetLabel, BorderLayout.NORTH);
        bottom.add(joinButton, BorderLayout.CENTER);

        card.add(grid, BorderLayout.CENTER);
        card.add(bottom, BorderLayout.SOUTH);
        return card;
    }

    private JPanel buildMessageBar() {
        JPanel bar = new JPanel(new BorderLayout());
        bar.setBackground(PANEL_DARK);
        bar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, new Color(36, 48, 72)),
                new EmptyBorder(10, 20, 12, 20)));
        messageLabel.setFont(new Font("SansSerif", Font.BOLD, 13));
        bar.add(messageLabel, BorderLayout.CENTER);
        return bar;
    }

    /** Always as wide as its scroll pane, so long text is cut instead of scrolling sideways. */
    private static final class WidthTrackingPanel extends JPanel implements Scrollable {
        private static final long serialVersionUID = 1L;

        @Override
        public Dimension getPreferredScrollableViewportSize() {
            return getPreferredSize();
        }

        @Override
        public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) {
            return 16;
        }

        @Override
        public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) {
            return visible.height;
        }

        @Override
        public boolean getScrollableTracksViewportWidth() {
            return true;
        }

        @Override
        public boolean getScrollableTracksViewportHeight() {
            return false;
        }
    }

    private static JPanel card(String title) {
        JPanel card = new JPanel(new BorderLayout(0, 8));
        card.setBackground(PANEL_DARK);
        card.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(new Color(36, 48, 72), 1, true), new EmptyBorder(12, 14, 12, 14)));
        card.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel label = new JLabel(title);
        label.setFont(new Font("SansSerif", Font.BOLD, 11));
        label.setForeground(MUTED);
        card.add(label, BorderLayout.NORTH);
        return card;
    }

    private static void addRow(JPanel grid, int row, String name, JComponent value) {
        GridBagConstraints l = new GridBagConstraints();
        l.gridx = 0;
        l.gridy = row;
        l.anchor = GridBagConstraints.WEST;
        l.insets = new Insets(3, 0, 3, 10);
        grid.add(smallLabel(name), l);
        GridBagConstraints v = new GridBagConstraints();
        v.gridx = 1;
        v.gridy = row;
        v.weightx = 1;
        v.fill = GridBagConstraints.HORIZONTAL;
        v.insets = new Insets(3, 0, 3, 0);
        grid.add(value, v);
    }

    private static JLabel smallLabel(String text) {
        JLabel label = new JLabel(text);
        label.setForeground(MUTED);
        label.setFont(new Font("SansSerif", Font.PLAIN, 12));
        return label;
    }

    private static JLabel infoValue(String text) {
        JLabel label = new JLabel(text);
        label.setForeground(TEXT);
        label.setFont(new Font("SansSerif", Font.BOLD, 12));
        return label;
    }

    private static void styleField(JTextField field) {
        field.setBackground(CARD_DARK);
        field.setForeground(Color.WHITE);
        field.setCaretColor(Color.WHITE);
        field.setFont(new Font("SansSerif", Font.PLAIN, 13));
        field.setBorder(BorderFactory.createCompoundBorder(new LineBorder(BORDER, 1, true), new EmptyBorder(4, 6, 4, 6)));
    }

    private static void styleButton(JButton button, Color bg, Color fg) {
        button.setBackground(bg);
        button.setForeground(fg);
        button.setFocusPainted(false);
        button.setFont(new Font("SansSerif", Font.BOLD, 12));
        button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    }

    // =====================================================================================
    //  Room table
    // =====================================================================================

    private static final class RoomTableModel extends AbstractTableModel {
        private static final long serialVersionUID = 1L;
        private static final String[] COLUMNS = {"Room", "Host", "Lobby / Game", "Players", "Status", "Ping"};
        private transient List<DiscoveredRoom> rooms = List.of();

        void setRooms(List<DiscoveredRoom> newRooms) {
            rooms = newRooms;
            fireTableDataChanged();
        }

        DiscoveredRoom get(int row) {
            return rooms.get(row);
        }

        int indexOf(String roomId) {
            for (int i = 0; i < rooms.size(); i++) {
                if (rooms.get(i).beacon().roomId().equals(roomId)) return i;
            }
            return -1;
        }

        @Override
        public int getRowCount() {
            return rooms.size();
        }

        @Override
        public int getColumnCount() {
            return COLUMNS.length;
        }

        @Override
        public String getColumnName(int column) {
            return COLUMNS[column];
        }

        @Override
        public Object getValueAt(int row, int column) {
            DiscoveredRoom r = rooms.get(row);
            RoomBeacon b = r.beacon();
            return switch (column) {
                case 0 -> b.roomName();
                case 1 -> b.hostIp();
                case 2 -> b.lobbyPort() + " / " + b.gamePort();
                case 3 -> b.players() + " / " + b.maxPlayers();
                case 4 -> b.status().name();
                default -> r.pingText();
            };
        }
    }

    /** Greys out rooms that cannot be joined and colours the status and ping columns. */
    private final class RoomCellRenderer extends DefaultTableCellRenderer {
        private static final long serialVersionUID = 1L;

        @Override
        public Component getTableCellRendererComponent(JTable t, Object value, boolean selected, boolean focus,
                                                       int row, int column) {
            super.getTableCellRendererComponent(t, value, selected, false, row, column);
            setBorder(new EmptyBorder(0, 8, 0, 8));
            DiscoveredRoom room = model.get(row);
            boolean joinable = room.beacon().status().joinable();
            if (!selected) setBackground(CARD_DARK);
            Color fg = joinable ? TEXT : MUTED;
            if (column == 4) fg = switch (room.beacon().status()) {
                case WAITING -> ACCENT_CYAN;
                case PLAYING -> ACCENT_GREEN;
                default -> MUTED;
            };
            if (column == 5) fg = pingColor(room.pingMicros());
            if (column == 0) setFont(getFont().deriveFont(Font.BOLD));
            setForeground(selected ? Color.WHITE : fg);
            return this;
        }

        private Color pingColor(long micros) {
            if (micros < 0) return MUTED;
            if (micros < 20_000) return ACCENT_GREEN;
            return micros < 100_000 ? ACCENT_GOLD : ACCENT_RED;
        }
    }
}

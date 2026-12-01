package game.discovery;

/** What a room beacon says about the game. */
public enum RoomStatus {
    /** Fewer than two players: waiting for opponents. */
    WAITING,
    /** A game is running and there is still a free seat. */
    PLAYING,
    /** Every seat is taken. */
    FULL,
    /** The board is complete; someone has to RESET before playing again. */
    FINISHED,
    /** The host shut down cleanly. Lobbies remove the room at once. */
    CLOSED;

    /** Can a player join a room in this state? */
    public boolean joinable() {
        return this == WAITING || this == PLAYING;
    }

    /** Derives the status from the live numbers of a running game server. */
    public static RoomStatus of(int players, int maxPlayers, boolean gameOver) {
        if (gameOver) return FINISHED;
        if (players >= maxPlayers) return FULL;
        return players < 2 ? WAITING : PLAYING;
    }

    /** Parses a status field, or returns null for anything unknown. */
    public static RoomStatus parse(String text) {
        for (RoomStatus s : values()) {
            if (s.name().equals(text)) return s;
        }
        return null;
    }
}

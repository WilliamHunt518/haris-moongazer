package server.strattac.duo;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * Many duo games at once on one HARIS server. Each room holds an engine and two seats (strategic, tactical). A seat
 * is held by a player, identified only by a random token the browser keeps for the game, or by a partner agent run on
 * the server. The simulator's main loop steps every room; finished and abandoned rooms are removed after a while.
 */
public class DuoRooms {

    /** Something that plays a seat on the server (the simple AI, later the LLM partner). */
    public interface Agent {
        String kind();
        void act(DuoEngine engine, String role);
    }

    public static final class Seat {
        public final String role;
        public String kind;            // human, ai, open
        public transient String token;
        public transient Agent agent;
        public long lastSeenMs;
        public boolean takenOver;

        Seat(String role, String kind) { this.role = role; this.kind = kind; }
    }

    public static final class Room {
        public final String id;
        public final DuoEngine engine;
        public final Map<String, Seat> seats = new LinkedHashMap<>();
        public final long createdMs = System.currentTimeMillis();
        public long endedMs;
        private BufferedWriter log;

        Room(String id, DuoEngine engine) { this.id = id; this.engine = engine; }

        public Seat seatForToken(String token) {
            if (token == null) return null;
            for (Seat s : seats.values()) if (token.equals(s.token)) return s;
            return null;
        }
    }

    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);
    private static final com.google.gson.Gson GSON = new com.google.gson.GsonBuilder().serializeNulls().create();
    private static final SecureRandom RANDOM = new SecureRandom();

    public long endedRoomTtlMs = 10 * 60_000L;
    public long maxRoomAgeMs = 45 * 60_000L;
    public int maxRooms = 300;

    private final Map<String, Room> rooms = new ConcurrentHashMap<>();
    private final Map<String, Object> rulesJson;
    private final Map<String, Object> duoBlock;
    private final Path logDir;
    private final Logger logger;

    /**
     * @param duoBlock the scenario's {@code strattac.duo} block (rule overrides)
     * @param logDir   where each room's events are written as JSONL, or null for no files
     */
    public DuoRooms(Map<String, Object> duoBlock, Path logDir, Logger logger) {
        this.duoBlock = duoBlock;
        this.rulesJson = DuoRules.from(duoBlock).toJson();
        this.logDir = logDir;
        this.logger = logger;
    }

    public Map<String, Object> rulesJson() { return rulesJson; }

    /**
     * Opens a room. {@code seatKinds} maps each role to "human" (a token is issued), "ai" or "open" (no one yet).
     * Returns the room and the tokens, by role.
     */
    public synchronized Map<String, Object> create(Map<String, String> seatKinds, Long seed, Map<String, Agent> agents) {
        cleanup();
        if (rooms.size() >= maxRooms) throw new IllegalStateException("The server is full; please try again in a few minutes");
        String id = randomId(10);
        long s = seed != null ? seed : (RANDOM.nextInt() & 0x7fffffffL);
        Room[] holder = new Room[1];
        DuoEngine engine = new DuoEngine(DuoRules.from(duoBlock), s, e -> write(holder[0], e));
        Room room = new Room(id, engine);
        holder[0] = room;
        Map<String, String> tokens = new LinkedHashMap<>();
        for (String role : new String[]{DuoRules.STRATEGIC, DuoRules.TACTICAL}) {
            String kind = seatKinds.getOrDefault(role, "open");
            Seat seat = new Seat(role, kind);
            if ("human".equals(kind)) { seat.token = randomId(24); seat.lastSeenMs = System.currentTimeMillis(); tokens.put(role, seat.token); }
            if (agents != null && agents.get(role) != null) { seat.agent = agents.get(role); seat.kind = seat.agent.kind(); }
            else if ("ai".equals(kind)) seat.agent = DuoRules.STRATEGIC.equals(role) ? new DuoAI.Strategic(s) : new DuoAI.Tactical(s);
            room.seats.put(role, seat);
        }
        openLog(room);
        rooms.put(id, room);
        write(room, DuoEngine.map("seq", 0, "t", 0.0, "type", "room_created", "seats", seatSummary(room)));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("roomId", id);
        out.put("seed", s);
        out.put("tokens", tokens);
        return out;
    }

    public Room room(String id) { return id == null ? null : rooms.get(id); }

    public int size() { return rooms.size(); }

    /** Steps every room and lets server-side agents act. Called from the simulator's main loop. */
    public void step(double dt) {
        for (Room r : rooms.values()) {
            r.engine.step(dt);
            if ("playing".equals(r.engine.phase()))
                for (Seat s : r.seats.values()) if (s.agent != null) {
                    // Under the engine's lock, so agents read a state no player action is changing
                    synchronized (r.engine) {
                        try { s.agent.act(r.engine, s.role); }
                        catch (RuntimeException e) { logger.warning("Duo agent failed in room " + r.id + ": " + e); }
                    }
                }
            if ("ended".equals(r.engine.phase()) && r.endedMs == 0) { r.endedMs = System.currentTimeMillis(); closeLog(r); }
        }
    }

    /** A player's action; the token decides which role it is. */
    public Map<String, Object> action(String roomId, String token, Map<String, Object> action) {
        Room r = room(roomId);
        if (r == null) return DuoEngine.map("ok", false, "error", "No such game");
        Seat seat = r.seatForToken(token);
        if (seat == null) return DuoEngine.map("ok", false, "error", "Not a player in this game");
        if (seat.agent != null) return DuoEngine.map("ok", false, "error", "Your seat has been handed to the AI");
        seat.lastSeenMs = System.currentTimeMillis();
        String type = action.get("type") instanceof String s ? s : "";
        if ("DUO_START".equals(type)) { r.engine.start(); return DuoEngine.map("ok", true); }
        Map<String, Object> a = new LinkedHashMap<>(action);
        a.remove("room"); a.remove("token");
        a.put("role", seat.role);
        return r.engine.dispatch(a);
    }

    /** The room's state for one player (their role is added as "you"). */
    public String stateJson(String roomId, String token) {
        Room r = room(roomId);
        if (r == null) return null;
        Seat seat = r.seatForToken(token);
        if (seat != null) seat.lastSeenMs = System.currentTimeMillis();
        String state = r.engine.snapshotJson();
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("room", r.id);
        extra.put("you", seat == null ? null : seat.role);
        extra.put("seats", seatSummary(r));
        String head = GSON.toJson(extra);
        // Merge: {"room":...,"you":...,"seats":..., <engine state>}
        return head.substring(0, head.length() - 1) + "," + state.substring(1);
    }

    public Map<String, Object> seatSummary(Room r) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Seat s : r.seats.values()) out.put(s.role, DuoEngine.map("kind", s.kind, "takenOver", s.takenOver));
        return out;
    }

    /** Puts an agent in a seat (a fallback partner, or taking over from a player who left). */
    public void handOver(Room r, String role, Agent agent, String reason) {
        Seat s = r.seats.get(role);
        s.agent = agent;
        s.kind = agent.kind();
        s.token = null;
        s.takenOver = true;
        write(r, DuoEngine.map("seq", 0, "t", r.engine.time(), "type", "seat_handover", "role", role, "to", agent.kind(), "reason", reason));
    }

    public synchronized void cleanup() {
        long now = System.currentTimeMillis();
        List<String> gone = new ArrayList<>();
        for (Room r : rooms.values()) {
            boolean ended = r.endedMs > 0 && now - r.endedMs > endedRoomTtlMs;
            boolean stale = now - r.createdMs > maxRoomAgeMs;
            if (ended || stale) gone.add(r.id);
        }
        for (String id : gone) { Room r = rooms.remove(id); if (r != null) closeLog(r); }
    }

    public synchronized void closeAll() {
        for (Room r : rooms.values()) closeLog(r);
        rooms.clear();
    }

    // ---- Logs ------------------------------------------------------------------------------------------------

    private void openLog(Room r) {
        if (logDir == null) return;
        try {
            Files.createDirectories(logDir);
            Path file = logDir.resolve(FILE_TIME.format(Instant.now()) + "_" + r.id + "_" + r.engine.seed + ".jsonl");
            r.log = Files.newBufferedWriter(file, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            logger.warning("Could not open duo log: " + e);
        }
    }

    private void write(Room r, Map<String, Object> event) {
        if (r == null || r.log == null) return;
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("room", r.id);
        e.put("wallClock", Instant.now().toString());
        e.putAll(event);
        synchronized (r) {
            try {
                if (r.log == null) return;
                r.log.write(GSON.toJson(e));
                r.log.newLine();
                r.log.flush();
            } catch (IOException ex) {
                logger.warning("Could not write duo log: " + ex);
            }
        }
    }

    private void closeLog(Room r) {
        synchronized (r) {
            if (r.log == null) return;
            try { r.log.close(); } catch (IOException ignored) {}
            r.log = null;
        }
    }

    private static String randomId(int n) {
        String abc = "abcdefghijkmnpqrstuvwxyz23456789";
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) sb.append(abc.charAt(RANDOM.nextInt(abc.length())));
        return sb.toString();
    }
}

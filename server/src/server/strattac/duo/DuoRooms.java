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
        /** What it is doing now, for the partner's view of its screen; null if it has nothing to show. */
        default Map<String, Object> activity(DuoEngine engine) { return null; }
    }

    public static final class Seat {
        public final String role;
        public String kind;            // human, ai, open
        public transient String token;
        public transient Agent agent;
        public long lastSeenMs;
        public boolean takenOver;
        /** Game actions this seat's player sent that the engine accepted (not start, pings or previews). */
        public int actions;
        /** Whether the player has answered (or skipped) the end questions. */
        public boolean answered;
        /** Whether the player's page has fetched the game at least once. */
        public boolean joined;
        /** Whether the player pressed Start (an AI seat is always ready). */
        public boolean ready;
        /** Why the AI has this seat: "no_partner" (nobody came) or "left" (the player went quiet); null otherwise. */
        public String handoverReason;
        /** Whether this seat waits to be filled by matchmaking (an "open" seat in a matchable room). */
        boolean matchable;

        Seat(String role, String kind) { this.role = role; this.kind = kind; }
    }

    public static final class Room {
        public final String id;
        public final DuoEngine engine;
        public final Map<String, Seat> seats = new LinkedHashMap<>();
        public long createdMs;
        long order;            // creation order, so the longest-waiting player is matched first
        /** When the first player pressed Start, while waiting for the other (0 until then). */
        long firstReadyMs;
        /** Counts changes to the seats, so pollers see a partner join, press Start or be replaced. */
        public int rev;
        public long endedMs;
        /** The generated team name shown on the leaderboard. */
        public final String name = DuoResults.teamName();
        boolean recorded;
        /** A practice round: scripted, not scored or kept, and the AI moves a little slower so it can be watched. */
        public boolean tutorial;
        /** Practice rounds only: the game stands still while the tutorial explains part of the screen. */
        public volatile boolean held;
        // How human tactical plans compare with the simple AI's plan for the same team at the same moment
        int planCompares, bothComplete, humanOnlyIncomplete, aiOnlyIncomplete;
        double finishDiffSum;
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

    /** A seat with nobody in it (not matched, or a link not opened) is given to the AI after this long. */
    public long partnerWaitMs = 60_000L;
    /** A player whose page has not been heard from for this long, before or during the game, is replaced by the AI. */
    public long silenceMs = 20_000L;
    /** Once one player has pressed Start, the game starts anyway after this long. */
    public long startWaitMs = 60_000L;
    /** Wall-clock milliseconds; tests replace it. */
    public java.util.function.LongSupplier clock = System::currentTimeMillis;

    public long endedRoomTtlMs = 10 * 60_000L;
    public long maxRoomAgeMs = 45 * 60_000L;
    public int maxRooms = 300;

    private final Map<String, Room> rooms = new ConcurrentHashMap<>();
    private long roomsCreated = 0;
    private final Map<String, Object> rulesJson;
    private final Map<String, Object> duoBlock;
    private final Path logDir;
    private final Logger logger;
    private final DuoResults results;
    /** Actions that count as taking part in the game. */
    private static final java.util.Set<String> GAME_ACTIONS = java.util.Set.of(
            "DUO_DISPATCH", "DUO_PLAN", "DUO_RELEASE", "DUO_REQUEST", "DUO_CANCEL_REQUEST");

    /**
     * @param duoBlock the scenario's {@code strattac.duo} block (rule overrides)
     * @param logDir   where each room's events are written as JSONL, or null for no files
     */
    public DuoRooms(Map<String, Object> duoBlock, Path logDir, Logger logger) {
        this(duoBlock, logDir, null, logger);
    }

    /** @param resultsFile where finished games and end answers are kept for the comparison, or null for memory only */
    public DuoRooms(Map<String, Object> duoBlock, Path logDir, Path resultsFile, Logger logger) {
        this.duoBlock = duoBlock;
        this.rulesJson = DuoRules.from(duoBlock).toJson();
        this.logDir = logDir;
        this.logger = logger;
        this.results = new DuoResults(resultsFile, logger);
    }

    public DuoResults results() { return results; }

    /** The chatting partner's model, or null when chat is not available (no API key). */
    public DuoChat.Model chatModel;

    public boolean chatAvailable() { return chatModel != null; }

    public Map<String, Object> rulesJson() {
        Map<String, Object> out = new LinkedHashMap<>(rulesJson);
        out.put("chat", chatAvailable());
        out.put("chatLimit", DuoChat.gameLimit);
        return out;
    }

    /**
     * Opens a room. {@code seatKinds} maps each role to "human" (a token is issued), "ai" or "open" (no one yet).
     * Returns the room and the tokens, by role.
     */
    public synchronized Map<String, Object> create(Map<String, String> seatKinds, Long seed, Map<String, Agent> agents) {
        return create(seatKinds, seed, agents, false);
    }

    /** As above; {@code tutorial} opens a practice round (see DuoGen.tutorialPlan). */
    public synchronized Map<String, Object> create(Map<String, String> seatKinds, Long seed, Map<String, Agent> agents, boolean tutorial) {
        cleanup();
        if (rooms.size() >= maxRooms) throw new IllegalStateException("The server is full; please try again in a few minutes");
        String id = randomId(10);
        long s = seed != null ? seed : (RANDOM.nextInt() & 0x7fffffffL);
        Room[] holder = new Room[1];
        DuoRules rules = DuoRules.from(duoBlock);
        if (tutorial) rules.duration = 900;   // no clock pressure: the player finishes the steps, then leaves
        DuoEngine engine = new DuoEngine(rules, s, e -> write(holder[0], e), tutorial);
        Room room = new Room(id, engine);
        room.tutorial = tutorial;
        double pace = tutorial ? 1.3 : 1;   // times each partner's own pace (DuoAI.Strategic.PACE, Tactical.PACE)
        room.createdMs = clock.getAsLong();
        room.order = ++roomsCreated;
        holder[0] = room;
        Map<String, String> tokens = new LinkedHashMap<>();
        for (String role : new String[]{DuoRules.STRATEGIC, DuoRules.TACTICAL}) {
            String kind = seatKinds.getOrDefault(role, "open");
            Seat seat = new Seat(role, "chat".equals(kind) && chatModel == null ? "ai" : kind);
            if ("human".equals(kind)) { seat.token = randomId(24); seat.lastSeenMs = room.createdMs; tokens.put(role, seat.token); }
            if (agents != null && agents.get(role) != null) { seat.agent = agents.get(role); seat.kind = seat.agent.kind(); }
            else if ("chat".equals(kind) && chatModel != null) {
                DuoChat c = new DuoChat(role, s, chatModel);
                c.onLine = l -> write(holder[0], DuoEngine.map("seq", 0, "t", l.t(), "type", "chat", "who", l.who(), "text", l.text()));
                seat.agent = c;
                seat.kind = c.kind();
            }
            else if ("ai".equals(kind) || "chat".equals(kind)) seat.agent = DuoRules.STRATEGIC.equals(role) ? new DuoAI.Strategic(s, DuoAI.Strategic.PACE * pace) : new DuoAI.Tactical(s, DuoAI.Tactical.PACE * pace);
            if (seat.agent != null) seat.ready = seat.joined = true;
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
        long now = clock.getAsLong();
        for (Room r : rooms.values()) {
            supervise(r, now);
            if (r.held) continue;
            r.engine.step(dt);
            if ("playing".equals(r.engine.phase()))
                for (Seat s : r.seats.values()) if (s.agent != null) {
                    // Under the engine's lock, so agents read a state no player action is changing
                    synchronized (r.engine) {
                        try { s.agent.act(r.engine, s.role); }
                        catch (RuntimeException e) { logger.warning("Duo agent failed in room " + r.id + ": " + e); }
                    }
                }
            if ("ended".equals(r.engine.phase()) && r.endedMs == 0) { record(r); r.endedMs = clock.getAsLong(); closeLog(r); }
        }
    }

    /** A player's action; the token decides which role it is. */
    public Map<String, Object> action(String roomId, String token, Map<String, Object> action) {
        Room r = room(roomId);
        if (r == null) return DuoEngine.map("ok", false, "error", "No such game");
        Seat seat = r.seatForToken(token);
        if (seat == null) return DuoEngine.map("ok", false, "error", "Not a player in this game");
        String type = action.get("type") instanceof String s ? s : "";
        if ("DUO_ANSWERS".equals(type)) return answers(r, seat, action);
        if (seat.agent != null) return DuoEngine.map("ok", false, "error", "Your seat has been handed to the AI");
        seen(r, seat);
        if ("DUO_CHAT".equals(type)) {
            DuoChat chat = chatPartner(r, seat);
            if (chat == null) return DuoEngine.map("ok", false, "error", "Your partner can't chat");
            return chat.say(r.engine, action.get("text") instanceof String t ? t : "");
        }
        if ("DUO_HOLD".equals(type)) {
            if (!r.tutorial) return DuoEngine.map("ok", false, "error", "Only a practice round can be paused");
            r.held = Boolean.TRUE.equals(action.get("on"));
            r.rev++;
            return DuoEngine.map("ok", true);
        }
        if ("DUO_START".equals(type)) {
            synchronized (r) {
                if (!seat.ready) { seat.ready = true; r.rev++; if (r.firstReadyMs == 0) r.firstReadyMs = clock.getAsLong(); }
                startIfReady(r, clock.getAsLong());
            }
            return DuoEngine.map("ok", true);
        }
        Map<String, Object> a = new LinkedHashMap<>(action);
        a.remove("room"); a.remove("token");
        a.put("role", seat.role);
        if (!"DUO_PLAN".equals(type)) return counted(seat, type, r.engine.dispatch(a));
        // A player's plan: first work out what the simple AI would plan for the same team now, to compare them
        synchronized (r.engine) {
            DuoPlanner.Projection ai = aiProjection(r.engine, a.get("missionId") instanceof String m ? m : null);
            Map<String, Object> out = counted(seat, type, r.engine.dispatch(a));
            if (ai != null && Boolean.TRUE.equals(out.get("ok")) && out.get("projection") instanceof DuoPlanner.Projection mine)
                comparePlans(r, (String) a.get("missionId"), mine, ai);
            return out;
        }
    }

    /** The chatting AI in the other seat, if that is who the player's partner is. */
    static DuoChat chatPartner(Room r, Seat seat) {
        Seat other = r.seats.get(DuoRules.STRATEGIC.equals(seat.role) ? DuoRules.TACTICAL : DuoRules.STRATEGIC);
        return other != null && other.agent instanceof DuoChat c ? c : null;
    }

    private static Map<String, Object> counted(Seat seat, String type, Map<String, Object> out) {
        if (GAME_ACTIONS.contains(type) && Boolean.TRUE.equals(out.get("ok"))) seat.actions++;
        return out;
    }

    private static DuoPlanner.Projection aiProjection(DuoEngine e, String missionId) {
        DuoModel.Mission m = null;
        for (DuoModel.Mission x : e.missions()) if (x.id.equals(missionId)) m = x;
        if (m == null || !"active".equals(m.status)) return null;
        List<DuoModel.Drone> team = DuoAI.Tactical.team(e, m);
        if (team.isEmpty()) return null;
        DuoAI.Tactical.Plan p = DuoAI.Tactical.plan(e, m, team, e.time());
        return DuoPlanner.project(m, e.drones(), p.chains, e.time(), e.rules);
    }

    private void comparePlans(Room r, String missionId, DuoPlanner.Projection mine, DuoPlanner.Projection ai) {
        r.planCompares++;
        if (mine.finish != null && ai.finish != null) { r.bothComplete++; r.finishDiffSum += mine.finish - ai.finish; }
        else if (mine.finish == null && ai.finish != null) r.humanOnlyIncomplete++;
        else if (mine.finish != null) r.aiOnlyIncomplete++;
        write(r, DuoEngine.map("seq", 0, "t", r.engine.time(), "type", "ai_plan_compare", "missionId", missionId,
                "playerFinish", mine.finish, "aiFinish", ai.finish, "playerProblems", mine.problems.size(), "aiProblems", ai.problems.size(),
                "playerWaiting", Math.round(mine.waiting * 10) / 10.0, "aiWaiting", Math.round(ai.waiting * 10) / 10.0));
    }

    /** Writes a finished game's result once (when the game ends, or earlier if a player answers first). */
    private void record(Room r) {
        synchronized (r) {
            if (r.recorded || r.tutorial) return;
            r.recorded = true;
        }
        Map<String, String> kinds = new LinkedHashMap<>();
        Map<String, Integer> actions = new LinkedHashMap<>();
        for (Seat s : r.seats.values()) {
            kinds.put(s.role, s.takenOver ? "ai" : s.kind);
            actions.put(s.role, s.actions);
        }
        Map<String, Object> cmp = DuoEngine.map("plans", r.planCompares, "bothComplete", r.bothComplete,
                "meanFinishVsAi", r.bothComplete == 0 ? null : Math.round(r.finishDiffSum / r.bothComplete * 10) / 10.0,
                "playerIncompleteAiComplete", r.humanOnlyIncomplete, "aiIncompletePlayerComplete", r.aiOnlyIncomplete);
        Map<String, Object> summary = r.engine.summary();
        boolean counted = results.recordGame(r.id, r.name, r.engine.seed, summary, kinds, actions, cmp);
        for (Seat s : r.seats.values())
            if (s.agent instanceof DuoChat c) results.recordChat(r.id, s.role, c.modelName(), c.transcript());
        write(r, DuoEngine.map("seq", 0, "t", r.engine.time(), "type", "result", "name", r.name, "counted", counted,
                "summary", summary, "planCompare", cmp));
    }

    /** DUO_ANSWERS {trust, understanding, demand} each 1 to 7 (plus chatHelp with the chatting partner), or {skip: true}; once per player, after the game. */
    private Map<String, Object> answers(Room r, Seat seat, Map<String, Object> action) {
        if (!"ended".equals(r.engine.phase())) return DuoEngine.map("ok", false, "error", "The game has not ended");
        record(r);
        if (!seat.answered && !Boolean.TRUE.equals(action.get("skip"))) {
            Map<String, Integer> a = new LinkedHashMap<>();
            for (String k : new String[]{"trust", "understanding", "demand"}) {
                if (!(action.get(k) instanceof Number n) || n.doubleValue() != Math.rint(n.doubleValue()) || n.intValue() < 1 || n.intValue() > 7)
                    return DuoEngine.map("ok", false, "error", "Each answer must be a whole number from 1 to 7");
                a.put(k, n.intValue());
            }
            // With the chatting partner, a fourth (optional) question: how much the chat helped
            if (chatPartner(r, seat) != null && action.get("chatHelp") instanceof Number n
                    && n.doubleValue() == Math.rint(n.doubleValue()) && n.intValue() >= 1 && n.intValue() <= 7)
                a.put("chatHelp", n.intValue());
            Seat partner = r.seats.get(DuoRules.STRATEGIC.equals(seat.role) ? DuoRules.TACTICAL : DuoRules.STRATEGIC);
            results.recordAnswers(r.id, seat.role, partner.takenOver ? "ai" : partner.kind, a);
        }
        seat.answered = true;
        return DuoEngine.map("ok", true, "compare", compare(r));
    }

    private Map<String, Object> compare(Room r) {
        Map<String, Object> c = results.compare(r.id, ((Number) r.engine.summary().get("score")).longValue());
        c.put("name", r.name);
        return c;
    }

    /** The room's state for one player (their role is added as "you"). */
    public String stateJson(String roomId, String token) {
        Room r = room(roomId);
        if (r == null) return null;
        Seat seat = r.seatForToken(token);
        if (seat != null && seat.agent == null) seen(r, seat);
        String state = r.engine.snapshotJson();
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("room", r.id);
        extra.put("you", seat == null ? null : seat.role);
        extra.put("seats", seatSummary(r));
        extra.put("team", r.name);
        extra.put("rev", r.rev);
        if (r.tutorial) { extra.put("tutorial", true); extra.put("held", r.held); }
        if ("setup".equals(r.engine.phase())) extra.put("waitLeft", waitLeft(r, clock.getAsLong()));
        if (seat != null && "playing".equals(r.engine.phase())) {
            Seat other = r.seats.get(DuoRules.STRATEGIC.equals(seat.role) ? DuoRules.TACTICAL : DuoRules.STRATEGIC);
            if (other != null && other.agent != null) {
                Map<String, Object> act;
                synchronized (r.engine) { act = other.agent.activity(r.engine); }
                if (act != null) extra.put("partnerScreen", act);
            }
        }
        DuoChat chat = seat == null ? null : chatPartner(r, seat);
        if (chat != null) extra.put("chat", chat.stateJson());
        if (seat != null && "ended".equals(r.engine.phase())) {
            extra.put("answered", seat.answered);
            if (seat.answered) extra.put("compare", compare(r));
        }
        String head = GSON.toJson(extra);
        // Merge: {"room":...,"you":...,"seats":..., <engine state>}
        return head.substring(0, head.length() - 1) + "," + state.substring(1);
    }

    public Map<String, Object> seatSummary(Room r) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Seat s : r.seats.values())
            out.put(s.role, DuoEngine.map("kind", s.kind, "takenOver", s.takenOver, "reason", s.handoverReason, "joined", s.joined, "ready", s.ready));
        return out;
    }

    /** Puts an agent in a seat (a fallback partner, or taking over from a player who left). */
    public void handOver(Room r, String role, Agent agent, String reason) {
        Seat s = r.seats.get(role);
        s.agent = agent;
        s.kind = agent.kind();
        // The token is kept, so a player who comes back is told the AI has their seat
        s.takenOver = true;
        s.handoverReason = reason;
        s.ready = s.joined = true;
        s.matchable = false;
        r.rev++;
        write(r, DuoEngine.map("seq", 0, "t", r.engine.time(), "type", "seat_handover", "role", role, "to", agent.kind(), "reason", reason));
    }

    private void seen(Room r, Seat seat) {
        seat.lastSeenMs = clock.getAsLong();
        if (!seat.joined) { seat.joined = true; r.rev++; }
    }

    private Agent aiFor(Room r, String role) {
        return DuoRules.STRATEGIC.equals(role) ? new DuoAI.Strategic(r.engine.seed) : new DuoAI.Tactical(r.engine.seed);
    }

    /**
     * Fills seats nobody is in and replaces players who went quiet, then starts the game once every seat is ready.
     * Before the game: a seat nobody took (by matchmaking or an invitation link) gets the AI after
     * {@link #partnerWaitMs}; a player whose page stopped asking for the game gets it after {@link #silenceMs}; once
     * one player pressed Start the game starts after {@link #startWaitMs} anyway. During the game: a player silent for
     * {@link #silenceMs} is replaced by the AI, and the partner sees that.
     */
    void supervise(Room r, long now) {
        String phase = r.engine.phase();
        if (!"setup".equals(phase) && !"playing".equals(phase)) return;
        synchronized (r) {
            for (Seat s : r.seats.values()) {
                if (s.agent != null || r.tutorial) continue;   // practice rounds have no partner to keep waiting
                boolean empty = "open".equals(s.kind) || !s.joined;
                if (empty && "setup".equals(phase) && now - r.createdMs >= partnerWaitMs) handOver(r, s.role, aiFor(r, s.role), "no_partner");
                else if (!empty && now - s.lastSeenMs >= silenceMs) handOver(r, s.role, aiFor(r, s.role), "left");
                else if (empty && "playing".equals(phase)) handOver(r, s.role, aiFor(r, s.role), "no_partner");
            }
            if ("setup".equals(phase)) startIfReady(r, now);
        }
    }

    private void startIfReady(Room r, long now) {
        if (!"setup".equals(r.engine.phase())) return;
        boolean humanLeft = false, allReady = true;
        for (Seat s : r.seats.values()) { if (s.agent == null) humanLeft = true; if (!s.ready) allReady = false; }
        if (!humanLeft) return;   // nobody is left to play: let the room expire
        if (allReady || (r.firstReadyMs > 0 && now - r.firstReadyMs >= startWaitMs)) {
            r.engine.start();
            write(r, DuoEngine.map("seq", 0, "t", 0.0, "type", "game_started", "seats", seatSummary(r)));
        }
    }

    /** Seconds until the next automatic step before the game: the AI filling an empty seat, or a forced start. */
    private Double waitLeft(Room r, long now) {
        long due = Long.MAX_VALUE;
        for (Seat s : r.seats.values())
            if (s.agent == null && ("open".equals(s.kind) || !s.joined)) due = Math.min(due, r.createdMs + partnerWaitMs);
        if (r.firstReadyMs > 0) due = Math.min(due, r.firstReadyMs + startWaitMs);
        return due == Long.MAX_VALUE ? null : Math.max(0, (due - now) / 1000.0);
    }

    /**
     * Matchmaking: puts a player in a waiting game whose open seat is the role they want ("strategic", "tactical" or
     * "either"), or opens a new game with their seat taken and the other open for the next player. Answers the same
     * shape as {@link #create}, with only the caller's token.
     */
    public synchronized Map<String, Object> match(String want) {
        long now = clock.getAsLong();
        List<Room> waiting = new ArrayList<>(rooms.values());
        waiting.sort(java.util.Comparator.comparingLong(r -> r.order));   // whoever has waited longest goes first
        for (Room r : waiting) {
            if (!"setup".equals(r.engine.phase()) || now - r.createdMs >= partnerWaitMs - 5_000) continue;
            for (Seat s : r.seats.values()) {
                if (!s.matchable || !(s.role.equals(want) || "either".equals(want))) continue;
                synchronized (r) {
                    s.matchable = false;
                    s.kind = "human";
                    s.token = randomId(24);
                    s.lastSeenMs = now;
                    r.rev++;
                }
                write(r, DuoEngine.map("seq", 0, "t", 0.0, "type", "seat_matched", "role", s.role));
                return DuoEngine.map("ok", true, "roomId", r.id, "seed", r.engine.seed, "tokens", Map.of(s.role, s.token), "matched", true);
            }
        }
        String mine = DuoRules.TACTICAL.equals(want) ? DuoRules.TACTICAL : DuoRules.STRATEGIC;
        String theirs = DuoRules.STRATEGIC.equals(mine) ? DuoRules.TACTICAL : DuoRules.STRATEGIC;
        Map<String, Object> out = create(Map.of(mine, "human", theirs, "open"), null, null);
        room((String) out.get("roomId")).seats.get(theirs).matchable = true;
        out.put("matched", false);
        return out;
    }

    public synchronized void cleanup() {
        long now = clock.getAsLong();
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

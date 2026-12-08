package server.strattac.duo;

import server.strattac.duo.DuoModel.Drone;
import server.strattac.duo.DuoModel.Mission;
import server.strattac.duo.DuoModel.Request;
import server.strattac.duo.DuoModel.Task;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * The chatting AI partner: the simple AI makes every move, exactly as without chat, and a language model talks.
 * Keeping the moves identical means a difference in trust or understanding comes from the conversation, not from a
 * better partner.
 *
 * Each move the AI makes is explained in a short line written from its own rules (no model call, so it is free and
 * always true). When the player writes, the model answers from a summary of the live game, and can carry out a plain
 * request ("send me a Medic for M3") with the same few actions the AI may take. Limits per game and per day keep the
 * cost bounded; when the model is slow, down or out of budget, the partner keeps playing and says so once.
 */
public final class DuoChat implements DuoRooms.Agent {

    /** Something that answers a player's message, calling the game's tools when it wants to. */
    public interface Model {
        /** @return the reply text (may be empty) */
        String answer(String system, String prompt, List<ToolSpec> tools, Function<ToolCall, String> run) throws Exception;

        /** A short name for the logs, such as the model id. */
        String name();
    }

    public record ToolSpec(String name, String description, Map<String, Object> properties, List<String> required) {}

    public record ToolCall(String name, Map<String, Object> input) {}

    public record Line(double t, String who, String text) {}

    /** Settings from the environment: HARIS_LLM_GAME_LIMIT, HARIS_LLM_DAILY_LIMIT, HARIS_LLM_MAX_CHARS. */
    public static int gameLimit = intEnv("HARIS_LLM_GAME_LIMIT", 20);
    public static int dailyLimit = intEnv("HARIS_LLM_DAILY_LIMIT", 400);
    public static int maxChars = intEnv("HARIS_LLM_MAX_CHARS", 300);

    private static final ExecutorService POOL = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "duo-chat");
        t.setDaemon(true);
        return t;
    });
    private static LocalDate day = null;
    private static int usedToday = 0;

    private final DuoAI.Base inner;
    private final Model model;
    private final String role;
    private final List<Line> lines = new ArrayList<>();
    private final java.util.Set<String> planned = new java.util.HashSet<>();
    private int used = 0;
    private boolean busy = false;
    private boolean failedOnce = false;
    /** Runs a model call; tests replace it with a direct call. */
    Consumer<Runnable> runner = POOL::execute;
    /** Told about each line, for the room log. */
    Consumer<Line> onLine = l -> {};

    public DuoChat(String role, long seed, Model model) {
        this.role = role;
        this.model = model;
        this.inner = DuoRules.STRATEGIC.equals(role) ? new DuoAI.Strategic(seed) : new DuoAI.Tactical(seed);
        this.inner.observer = this::explain;
    }

    @Override public String kind() { return "chat"; }

    /** The moves are the simple AI's, unchanged. */
    @Override public void act(DuoEngine e, String role) {
        this.engine = e;
        inner.act(e, role);
    }

    private DuoEngine engine;

    @Override public Map<String, Object> activity(DuoEngine e) { return inner.activity(e); }

    public String modelName() { return model.name(); }

    // ---- What the player sees -------------------------------------------------------------------------------

    public synchronized Map<String, Object> stateJson() {
        int from = Math.max(0, lines.size() - 40);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Line l : lines.subList(from, lines.size())) if (!"error".equals(l.who)) out.add(DuoEngine.map("t", l.t, "who", l.who, "text", l.text));
        return DuoEngine.map("lines", out, "left", Math.max(0, gameLimit - used), "thinking", busy, "maxChars", maxChars);
    }

    public synchronized List<Line> transcript() { return new ArrayList<>(lines); }

    private synchronized void add(double t, String who, String text) {
        Line l = new Line(Math.round(t * 10) / 10.0, who, text);
        lines.add(l);
        onLine.accept(l);
    }

    // ---- The player writes ----------------------------------------------------------------------------------

    /** A player's message. Returns at once; the reply arrives in the chat lines a few seconds later. */
    public Map<String, Object> say(DuoEngine e, String text) {
        this.engine = e;
        String msg = text == null ? "" : text.replaceAll("\\s+", " ").trim();
        if (msg.isEmpty()) return DuoEngine.map("ok", false, "error", "Type a message first");
        if (msg.length() > maxChars) msg = msg.substring(0, maxChars);
        if (!"playing".equals(e.phase())) return DuoEngine.map("ok", false, "error", "The chat is open during the game");
        final double now = e.time();   // read before taking this object's lock: the engine's lock always comes first
        synchronized (this) {
            if (busy) return DuoEngine.map("ok", false, "error", "Your partner is still answering");
            if (used >= gameLimit) return DuoEngine.map("ok", false, "error", "That's all the messages for this game");
            used++;
            add(now, "you", msg);
            if (!takeDailyBudget()) {
                add(now, "partner", "I can't chat any more today (the demo's daily limit), but I'll keep playing.");
                return DuoEngine.map("ok", true);
            }
            busy = true;
        }
        final String message = msg;
        final String system, prompt;
        synchronized (e) {
            system = systemPrompt(role);
            prompt = prompt(e, message);
        }
        runner.accept(() -> {
            String reply;
            String error = null;
            try {
                reply = model.answer(system, prompt, tools(role), call -> runTool(e, call));
                if (reply == null || reply.isBlank()) reply = "Done.";
            } catch (Exception ex) {
                reply = failedOnce ? null : "Sorry, I can't chat right now, but I'm still playing.";
                failedOnce = true;
                error = ex.getClass().getSimpleName() + ": " + ex.getMessage();
            }
            double at = e.time();
            synchronized (DuoChat.this) {
                busy = false;
                if (error != null) add(at, "error", error.length() > 200 ? error.substring(0, 200) : error);
                if (reply != null) add(at, "partner", reply.trim());
            }
        });
        return DuoEngine.map("ok", true);
    }

    private static synchronized boolean takeDailyBudget() {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        if (!today.equals(day)) { day = today; usedToday = 0; }
        if (usedToday >= dailyLimit) return false;
        usedToday++;
        return true;
    }

    /** For tests. */
    static synchronized void resetDailyBudget() { day = null; usedToday = 0; }

    // ---- The moves, explained from the rules ----------------------------------------------------------------

    private void explain(Map<String, Object> a, Map<String, Object> out) {
        if (!Boolean.TRUE.equals(out.get("ok")) || engine == null) return;
        String type = String.valueOf(a.get("type"));
        double t = engine.time();
        String text = switch (type) {
            case "DUO_DISPATCH" -> {
                Mission m = mission(engine, (String) a.get("missionId"));
                String sent = countTypes(engine, out.get("droneIds"));
                if (a.get("requestId") != null) yield "Sent " + sent + " to " + m.id + " for your request: the nearest I had.";
                String spare = spare(m, a.get("counts"));
                yield "Sent " + sent + " to " + m.id + ": enough of each type for its biggest task"
                        + (spare == null ? "." : ", plus a spare " + spare + " since the hub has plenty.");
            }
            case "DUO_PLAN" -> planned.add((String) a.get("missionId"))
                    ? "Planned " + a.get("missionId") + ": each drone does its tasks in the order that finishes soonest."
                    : null;   // re-plans happen often; only the first is worth a line
            case "DUO_REQUEST" -> "Asked for " + a.get("count") + " " + a.get("droneType") + " for " + a.get("missionId")
                    + ": a task there needs a type its team doesn't have.";
            case "DUO_RELEASE" -> "Released " + countTypes(engine, a.get("droneIds")) + " that my plan doesn't need. They're yours again.";
            case "DUO_PING" -> null;   // already shown as a ping
            default -> null;
        };
        if (text != null) add(t, "note", text);
    }

    private static String spare(Mission m, Object counts) {
        if (m == null || !(counts instanceof Map<?, ?> c)) return null;
        Map<String, Integer> want = DuoRules.zero();
        for (Task task : m.tasks) for (Map.Entry<String, Integer> n : task.need.entrySet()) want.merge(n.getKey(), n.getValue(), Math::max);
        for (String type : DuoRules.TYPES)
            if (c.get(type) instanceof Number n && n.intValue() > want.get(type)) return type;
        return null;
    }

    private static String countTypes(DuoEngine e, Object ids) {
        Map<String, Integer> n = new LinkedHashMap<>();
        if (ids instanceof List<?> l) for (Object o : l) {
            Drone d = e.drones().get(String.valueOf(o));
            if (d != null) n.merge(d.type, 1, Integer::sum);
        }
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, Integer> x : n.entrySet()) parts.add(x.getValue() + " " + x.getKey());
        return parts.isEmpty() ? "drones" : String.join(", ", parts);
    }

    private static Mission mission(DuoEngine e, String id) {
        for (Mission m : e.missions()) if (m.id.equals(id)) return m;
        return null;
    }

    // ---- The model's tools: the same few actions the AI may take --------------------------------------------

    static List<ToolSpec> tools(String role) {
        Map<String, Object> mission = DuoEngine.map("type", "string", "description", "Mission id, such as M3");
        Map<String, Object> type = DuoEngine.map("type", "string", "enum", List.of(DuoRules.TYPES), "description", "Drone type");
        Map<String, Object> count = DuoEngine.map("type", "integer", "minimum", 1, "maximum", 4, "description", "How many");
        if (DuoRules.STRATEGIC.equals(role))
            return List.of(new ToolSpec("send_drones",
                    "Send drones of one type from the hub (or flying home) to a mission. Use only when the player asks for drones.",
                    DuoEngine.map("missionId", mission, "droneType", type, "count", count), List.of("missionId", "droneType", "count")));
        return List.of(
                new ToolSpec("request_drones", "Ask the strategic player (the person you are talking to) for drones of a type for a mission.",
                        DuoEngine.map("missionId", mission, "droneType", type, "count", count), List.of("missionId", "droneType", "count")),
                new ToolSpec("release_drones", "Give drones of one type at a mission back to the strategic player, if the plan can spare them.",
                        DuoEngine.map("missionId", mission, "droneType", type, "count", count), List.of("missionId", "droneType", "count")));
    }

    /** Carries out a tool call as the AI's seat, under the engine's lock. Returns what happened, for the model. */
    String runTool(DuoEngine e, ToolCall call) {
        Map<String, Object> in = call.input() == null ? Map.of() : call.input();
        String missionId = String.valueOf(in.get("missionId"));
        String type = String.valueOf(in.get("droneType"));
        int count = in.get("count") instanceof Number n ? Math.max(1, Math.min(4, n.intValue())) : 1;
        Map<String, Object> out;
        synchronized (e) {
            Mission m = mission(e, missionId);
            if (m == null) return "No mission " + missionId + ".";
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("role", role);
            switch (call.name()) {
                case "send_drones" -> {
                    if (!DuoRules.STRATEGIC.equals(role)) return "Not your role.";
                    List<String> ids = DuoAI.Strategic.nearest(e, type, m.center, count);
                    if (ids.isEmpty()) return "No " + type + " drones are free.";
                    a.put("type", "DUO_DISPATCH"); a.put("missionId", missionId); a.put("droneIds", ids);
                    for (Request r : e.requests())
                        if (r.missionId.equals(missionId) && r.type.equals(type) && "open".equals(r.status)) { a.put("requestId", r.id); break; }
                }
                case "request_drones" -> {
                    if (!DuoRules.TACTICAL.equals(role)) return "Not your role.";
                    a.put("type", "DUO_REQUEST"); a.put("missionId", missionId); a.put("droneType", type); a.put("count", count);
                }
                case "release_drones" -> {
                    if (!DuoRules.TACTICAL.equals(role)) return "Not your role.";
                    List<String> ids = new ArrayList<>();
                    for (Drone d : DuoAI.Tactical.team(e, m))
                        if (d.type.equals(type) && d.chain.isEmpty() && !"working".equals(d.state) && ids.size() < count) ids.add(d.id);
                    if (ids.isEmpty()) return "No idle " + type + " at " + missionId + " to release: they all have tasks in the plan.";
                    a.put("type", "DUO_RELEASE"); a.put("droneIds", ids);
                }
                default -> { return "Unknown tool."; }
            }
            out = e.dispatch(a);
            if (Boolean.TRUE.equals(out.get("ok"))) explain(a, out);
        }
        return Boolean.TRUE.equals(out.get("ok")) ? "Done." : "Refused: " + out.get("error");
    }

    // ---- Prompts ----------------------------------------------------------------------------------------------

    static String systemPrompt(String role) {
        boolean strat = DuoRules.STRATEGIC.equals(role);
        return "You are the " + (strat ? "strategic" : "tactical") + " player's partner in Relay Rescue, a two-player drone "
                + "search-and-rescue game in the HARIS simulator. You are an AI (Claude), and the player knows this.\n\n"
                + "The game: missions appear around a hub. The strategic player sends a team of drones from the hub to each "
                + "mission; the tactical player orders each drone's tasks there. Four drone types: Fast, Camera, Lifter, Medic. "
                + "Every mission needs three of them; a finished task can uncover a new, urgent task that often needs the "
                + "fourth, and then the tactical player asks for it. A task starts when all its drones have arrived. The team "
                + "shares one score: points for tasks, minus time waiting.\n\n"
                + "You play the " + (strat ? "STRATEGIC role (sending teams and answering requests); the person plays tactical."
                : "TACTICAL role (planning drones at missions, requesting and releasing drones); the person plays strategic.")
                + " Your moves come from fixed simple rules, which keep playing whatever you say; you cannot change the rules, "
                + "only do the actions in your tools when the player asks.\n\n"
                + "How to answer: one or two short sentences, under 40 words, plain words, no lists or markdown. Answer from the "
                + "game state you are given and never invent missions, drones or numbers. Only say you did something if a tool "
                + "said Done. If asked about something unrelated to the game, say briefly that you can only talk about the game. "
                + "Never ask for or repeat personal details.";
    }

    /** The game as the AI sees it, and the chat so far. */
    String prompt(DuoEngine e, String message) {
        StringBuilder sb = new StringBuilder();
        sb.append("Game state at ").append(clock(e.time())).append(" of ").append(clock(e.rules.duration)).append(".\n");
        Map<String, Integer> hub = DuoAI.Strategic.hub(e);
        sb.append("At the hub: ").append(counts(hub)).append(".\n");
        for (Mission m : e.missions()) {
            if (!"waiting".equals(m.status) && !"active".equals(m.status)) continue;
            sb.append(m.id).append(" (").append(m.status).append(", size ").append(m.size).append(", uses ")
                    .append(String.join("/", m.types)).append(")");
            Map<String, Integer> team = DuoRules.zero();
            for (Drone d : e.drones().values()) if (m.id.equals(d.missionId) && DuoRules.TACTICAL.equals(d.owner)) team.merge(d.type, 1, Integer::sum);
            if ("active".equals(m.status)) sb.append(" team: ").append(counts(team));
            sb.append("; tasks:");
            for (Task t : m.tasks) {
                if ("completed".equals(t.status)) continue;
                sb.append(' ').append(t.name).append(t.discovered ? " (discovered, urgent)" : "").append(" needs ")
                        .append(counts(t.need)).append(" [").append(t.status).append("];");
            }
            sb.append('\n');
        }
        for (Request r : e.requests())
            if ("open".equals(r.status))
                sb.append("Open request: ").append(r.count - r.sent).append(' ').append(r.type).append(" for ").append(r.missionId).append('\n');
        sb.append("Team score: ").append(e.summary().get("score")).append(".\n\nChat so far:\n");
        List<Line> recent;
        synchronized (this) { recent = new ArrayList<>(lines.subList(Math.max(0, lines.size() - 13), Math.max(0, lines.size() - 1))); }
        if (recent.isEmpty()) sb.append("(none)\n");
        for (Line l : recent)
            if (!"error".equals(l.who))
                sb.append("you".equals(l.who) ? "Player: " : "note".equals(l.who) ? "Your move: " : "You: ").append(l.text).append('\n');
        sb.append("\nThe player just wrote: \"").append(message.replace("\"", "'")).append('"');
        return sb.toString();
    }

    private static String counts(Map<String, Integer> m) {
        List<String> parts = new ArrayList<>();
        for (String type : DuoRules.TYPES) if (m.getOrDefault(type, 0) > 0) parts.add(m.get(type) + " " + type);
        return parts.isEmpty() ? "none" : String.join(", ", parts);
    }

    private static String clock(double s) {
        int x = (int) Math.round(s);
        return String.format(Locale.ROOT, "%d:%02d", x / 60, x % 60);
    }

    private static int intEnv(String name, int def) {
        try {
            String v = System.getenv(name);
            return v == null || v.isBlank() ? def : Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }
}

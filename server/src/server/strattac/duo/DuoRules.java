package server.strattac.duo;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Rules of the duo game (Relay Rescue): the StratTac study's game split between a strategic and a tactical player.
 * Four drone types; every mission needs exactly three of them; finished tasks can uncover a new task that usually
 * needs the missing type. Every number here is a default that a scenario's {@code strattac.duo} block can override,
 * so the game can be tuned without code changes.
 */
public final class DuoRules {

    public static final String[] TYPES = {"Fast", "Camera", "Lifter", "Medic"};
    public static final String[] SIZES = {"A", "B", "C", "D", "E"};
    public static final String STRATEGIC = "strategic", TACTICAL = "tactical";

    /** One task type: the drones it needs, how long the work takes, its value, and whether finishing it can uncover a task. */
    public static final class TaskType {
        public final int id;
        public final String name;
        public final Map<String, Integer> need;
        public final double workTime;
        public final int points;
        public final boolean uncovers;

        TaskType(int id, String name, Map<String, Integer> need, double workTime, int points, boolean uncovers) {
            this.id = id; this.name = name; this.need = need; this.workTime = workTime; this.points = points; this.uncovers = uncovers;
        }

        public boolean needs(String type) { return need.getOrDefault(type, 0) > 0; }

        /** True if every drone type this task needs is in {@code present}. */
        public boolean fitsWithin(List<String> present) {
            for (Map.Entry<String, Integer> e : need.entrySet()) if (e.getValue() > 0 && !present.contains(e.getKey())) return false;
            return true;
        }
    }

    public static final TaskType[] TASKS = {
            new TaskType(1, "Recce", need(1, 0, 0, 0), 10, 20, true),
            new TaskType(2, "Thermal search", need(1, 1, 0, 0), 20, 40, true),
            new TaskType(3, "Area survey", need(1, 2, 0, 0), 35, 70, true),
            new TaskType(4, "Supply drop", need(0, 0, 2, 0), 25, 50, false),
            new TaskType(5, "Casualty care", need(0, 1, 0, 1), 30, 60, false),
            new TaskType(6, "Evacuate", need(0, 0, 1, 1), 40, 80, false),
    };

    public static TaskType task(int id) { return TASKS[id - 1]; }

    // ---- Tunable values (defaults tuned with DuoBalance (8 Dec, bigger missions): AI pair finishes ~69% of tasks, ~56% of missions get a discovery) ------------------------------------------------------------------------------------------

    public double duration = 360;            // seconds of play
    public double arrivalsStopAt = 295;      // no new missions after this
    public double meanGap = 50;              // mean seconds between missions at intensity 1
    public double phaseLength = 60;          // the forecast's phases
    public double forecastWindow = 120;      // how far ahead the forecast looks
    public Map<String, Integer> fleet = counts(6, 6, 6, 6);
    public Map<String, Double> speed = new LinkedHashMap<>();
    public double zoneRadius = 95;
    public double pDiscoverUncover = 0.33;   // chance a finished Recce/search/survey uncovers a task
    public double pDiscoverOther = 0.17;     // chance any other finished task does
    public double pDiscoverOneMore = 0.4;    // a discovery brings one more task of the team's own types...
    public double pDiscoverTwoMore = 0.2;    // ...or two more
    public double pNeedsMissingType = 0.75;  // share of discovered tasks that need the mission's missing type
    public double penaltyScale = 0.015;       // waiting penalty per second = size rate x task points x this
    public double discoveredPenaltyFactor = 2;
    public double discoveredBonusWindow = 75;
    public int discoveredBonus = 25;
    public Map<String, Double> sizeRate = new LinkedHashMap<>();
    public Map<String, int[]> sizeTasks = new LinkedHashMap<>();   // min and max task count per size
    /** World corner {x, y} from which missions keep clear down to the bottom right: the strategic screen shows the
     *  partner's screen over that corner of its map. */
    public double[] keepClear = {860, 440};

    public DuoRules() {
        speed.put("Fast", 12.0); speed.put("Camera", 10.0); speed.put("Lifter", 10.0); speed.put("Medic", 8.0);
        sizeRate.put("A", 0.05); sizeRate.put("B", 0.10); sizeRate.put("C", 0.15); sizeRate.put("D", 0.25); sizeRate.put("E", 0.40);
        // Bigger missions than the study's, so the tactical player has a real plan to make (Will, 8 Dec: 3-5 drones, 5+ tasks)
        sizeTasks.put("A", new int[]{4, 4}); sizeTasks.put("B", new int[]{5, 5}); sizeTasks.put("C", new int[]{5, 6});
        sizeTasks.put("D", new int[]{6, 7}); sizeTasks.put("E", new int[]{7, 8});
    }

    /** Defaults overridden by a scenario's {@code strattac.duo} block (numbers, and maps keyed by type or size). */
    @SuppressWarnings("unchecked")
    public static DuoRules from(Map<String, Object> o) {
        DuoRules r = new DuoRules();
        if (o == null) return r;
        r.duration = num(o, "duration", r.duration);
        r.arrivalsStopAt = num(o, "arrivalsStopAt", Math.min(r.arrivalsStopAt, r.duration - 65));
        r.meanGap = num(o, "meanGap", r.meanGap);
        r.phaseLength = num(o, "phaseLength", r.phaseLength);
        r.forecastWindow = num(o, "forecastWindow", r.forecastWindow);
        r.zoneRadius = num(o, "zoneRadius", r.zoneRadius);
        if (o.get("keepClear") instanceof List<?> k && k.size() == 2 && k.get(0) instanceof Number x && k.get(1) instanceof Number y)
            r.keepClear = new double[]{x.doubleValue(), y.doubleValue()};
        r.pDiscoverUncover = num(o, "pDiscoverUncover", r.pDiscoverUncover);
        r.pDiscoverOther = num(o, "pDiscoverOther", r.pDiscoverOther);
        r.pNeedsMissingType = num(o, "pNeedsMissingType", r.pNeedsMissingType);
        r.pDiscoverOneMore = num(o, "pDiscoverOneMore", r.pDiscoverOneMore);
        r.pDiscoverTwoMore = num(o, "pDiscoverTwoMore", r.pDiscoverTwoMore);
        r.penaltyScale = num(o, "penaltyScale", r.penaltyScale);
        r.discoveredPenaltyFactor = num(o, "discoveredPenaltyFactor", r.discoveredPenaltyFactor);
        r.discoveredBonusWindow = num(o, "discoveredBonusWindow", r.discoveredBonusWindow);
        r.discoveredBonus = (int) num(o, "discoveredBonus", r.discoveredBonus);
        if (o.get("fleet") instanceof Map<?, ?> m)
            for (String t : TYPES) if (m.get(t) instanceof Number n) r.fleet.put(t, n.intValue());
        if (o.get("speed") instanceof Map<?, ?> m)
            for (String t : TYPES) if (m.get(t) instanceof Number n) r.speed.put(t, n.doubleValue());
        if (o.get("sizeRate") instanceof Map<?, ?> m)
            for (String s : SIZES) if (m.get(s) instanceof Number n) r.sizeRate.put(s, n.doubleValue());
        return r;
    }

    /** The rules as the browser needs them for display, so views never repeat the numbers. */
    public Map<String, Object> toJson() {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> tasks = new ArrayList<>();
        for (TaskType t : TASKS) {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("id", t.id); d.put("name", t.name); d.put("need", t.need); d.put("workTime", t.workTime);
            d.put("points", t.points); d.put("uncovers", t.uncovers);
            tasks.add(d);
        }
        out.put("types", TYPES);
        out.put("tasks", tasks);
        out.put("duration", duration);
        out.put("keepClear", keepClear);
        out.put("fleet", fleet);
        out.put("speed", speed);
        out.put("sizeRate", sizeRate);
        out.put("zoneRadius", zoneRadius);
        out.put("discoveredPenaltyFactor", discoveredPenaltyFactor);
        out.put("discoveredBonusWindow", discoveredBonusWindow);
        out.put("discoveredBonus", discoveredBonus);
        out.put("forecastWindow", forecastWindow);
        return out;
    }

    static Map<String, Integer> need(int fast, int camera, int lifter, int medic) { return counts(fast, camera, lifter, medic); }

    public static Map<String, Integer> counts(int fast, int camera, int lifter, int medic) {
        Map<String, Integer> m = new LinkedHashMap<>();
        m.put("Fast", fast); m.put("Camera", camera); m.put("Lifter", lifter); m.put("Medic", medic);
        return m;
    }

    public static Map<String, Integer> zero() { return counts(0, 0, 0, 0); }

    public static String prefix(String type) {
        return switch (type) { case "Fast" -> "F"; case "Camera" -> "C"; case "Lifter" -> "L"; default -> "Md"; };
    }

    private static double num(Map<String, Object> o, String k, double def) {
        return o.get(k) instanceof Number n ? n.doubleValue() : def;
    }
}

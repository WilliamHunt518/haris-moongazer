package server.strattac.duo;

import server.strattac.JsMath;
import server.strattac.Model.Pt;
import server.strattac.Params;
import server.strattac.Rng;
import server.strattac.duo.DuoModel.Phase;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Seeded generation of a duo game: the forecast phases and the missions that arrive. The same seed gives the same
 * game, whoever plays it. Missions arrive in waves: each phase has an intensity and favours some mission sizes and
 * missing types, and the strategic player's forecast shows those phase settings, not the missions themselves.
 */
public final class DuoGen {
    private DuoGen() {}

    public static final class Blueprint {
        public String id;
        public double arrivalTime;
        public String size;
        public String missingType;
        public Pt center;
        public List<Integer> taskTypes = new ArrayList<>();
        public List<Pt> waypoints = new ArrayList<>();
    }

    public static final class Plan {
        public final List<Phase> phases = new ArrayList<>();
        public final List<Blueprint> missions = new ArrayList<>();
    }

    private static final double[] INTENSITIES = {0.6, 1.0, 1.0, 1.6};
    private static final double[][] SIZE_PRESETS = {
            {40, 35, 18, 6, 1},   // mostly small
            {20, 28, 28, 17, 7},  // mixed
            {5, 12, 25, 33, 25},  // big missions likely
    };

    public static Plan generate(long seed, DuoRules rules) {
        Rng rng = new Rng(seed);
        Plan plan = new Plan();
        for (double s = 0; s < rules.duration; s += rules.phaseLength) {
            Phase p = new Phase();
            p.start = s;
            p.end = Math.min(rules.duration, s + rules.phaseLength);
            p.intensity = s == 0 ? 1.0 : INTENSITIES[rng.randInt(0, INTENSITIES.length)];
            double[] sw = SIZE_PRESETS[s == 0 ? 0 : rng.randInt(0, SIZE_PRESETS.length)];
            for (int i = 0; i < DuoRules.SIZES.length; i++) p.sizeWeights.put(DuoRules.SIZES[i], sw[i] / 100.0);
            double total = 0;
            double[] mw = new double[DuoRules.TYPES.length];
            for (int i = 0; i < mw.length; i++) { mw[i] = 0.5 + rng.next(); total += mw[i]; }
            for (int i = 0; i < mw.length; i++) p.missingWeights.put(DuoRules.TYPES[i], mw[i] / total);
            plan.phases.add(p);
        }

        // Arrivals: a Poisson stream thinned by each phase's intensity (the first mission comes at 5 s)
        double maxIntensity = 0;
        for (Phase p : plan.phases) maxIntensity = Math.max(maxIntensity, p.intensity);
        List<Pt> recent = new ArrayList<>();
        double t = 5;
        int n = 0;
        boolean first = true;
        while (t <= rules.arrivalsStopAt) {
            Phase p = phaseAt(plan.phases, t);
            if (first || rng.next() < p.intensity / maxIntensity) {
                first = false;
                plan.missions.add(blueprint(rng, rules, p, t, "M" + (++n), recent));
            }
            t += rng.exponential(rules.meanGap / maxIntensity);
        }
        return plan;
    }

    /**
     * The practice round: one small mission near the hub (Recce, then Casualty care: Fast, Camera and Medic, no
     * Lifter) and nothing else, so a new player can learn each step without time pressure. Its Recce always uncovers
     * an Evacuate, which needs the Lifter the team lacks (see DuoEngine.maybeDiscover).
     */
    public static Plan tutorialPlan(DuoRules rules) {
        Plan plan = generate(1, rules);
        plan.missions.clear();
        Blueprint b = new Blueprint();
        b.id = "M1";
        b.arrivalTime = 3;
        b.size = "B";
        b.missingType = "Lifter";
        b.center = new Pt(Params.HUB.x + 170, Params.HUB.y - 80);
        b.taskTypes = new ArrayList<>(List.of(1, 5));
        b.waypoints = new ArrayList<>(List.of(new Pt(b.center.x - 45, b.center.y - 20), new Pt(b.center.x + 40, b.center.y + 30)));
        plan.missions.add(b);
        return plan;
    }

    public static Phase phaseAt(List<Phase> phases, double t) {
        for (Phase p : phases) if (t >= p.start && t < p.end) return p;
        return phases.get(phases.size() - 1);
    }

    private static Blueprint blueprint(Rng rng, DuoRules rules, Phase phase, double t, String id, List<Pt> recent) {
        Blueprint b = new Blueprint();
        b.id = id;
        b.arrivalTime = Math.round(t * 10) / 10.0;
        b.size = rng.weightedChoice(DuoRules.SIZES, weights(phase.sizeWeights, DuoRules.SIZES));
        b.missingType = rng.weightedChoice(DuoRules.TYPES, weights(phase.missingWeights, DuoRules.TYPES));
        List<String> present = presentTypes(b.missingType);
        int[] range = rules.sizeTasks.get(b.size);
        int count = rng.randInt(range[0], range[1] + 1);
        b.taskTypes = drawTasks(rng, present, count);
        b.center = placeZone(rng, rules, recent);
        recent.add(b.center);
        if (recent.size() > 4) recent.remove(0);
        for (int i = 0; i < b.taskTypes.size(); i++) b.waypoints.add(placeWaypoint(rng, b.center, rules.zoneRadius, b.waypoints));
        return b;
    }

    public static List<String> presentTypes(String missing) {
        List<String> out = new ArrayList<>();
        for (String type : DuoRules.TYPES) if (!type.equals(missing)) out.add(type);
        return out;
    }

    /** Task types that fit within the three present types and, together, use all three. */
    static List<Integer> drawTasks(Rng rng, List<String> present, int count) {
        List<Integer> allowed = new ArrayList<>();
        for (DuoRules.TaskType tt : DuoRules.TASKS) if (tt.fitsWithin(present)) allowed.add(tt.id);
        List<Integer> best = null;
        for (int attempt = 0; attempt < 50; attempt++) {
            List<Integer> tasks = new ArrayList<>();
            for (int i = 0; i < count; i++) tasks.add(allowed.get(rng.randInt(0, allowed.size())));
            if (coversAll(tasks, present)) return tasks;
            if (best == null) best = tasks;
        }
        // Rare: force coverage by swapping in a task that adds the missing types
        for (String type : present) {
            if (coversAll(best, List.of(type))) continue;
            for (int id : allowed) if (DuoRules.task(id).needs(type)) { best.set(best.size() - 1, id); break; }
        }
        return best;
    }

    static boolean coversAll(List<Integer> tasks, List<String> types) {
        for (String type : types) {
            boolean used = false;
            for (int id : tasks) if (DuoRules.task(id).needs(type)) { used = true; break; }
            if (!used) return false;
        }
        return true;
    }

    private static Pt placeZone(Rng rng, DuoRules rules, List<Pt> recent) {
        double margin = rules.zoneRadius + 60;
        Pt best = null;
        double bestScore = -1;
        for (int attempt = 0; attempt < 60; attempt++) {
            Pt p = new Pt(Math.round(rng.randFloat(margin, Params.MAP_W - margin)), Math.round(rng.randFloat(margin, Params.MAP_H - margin)));
            double hub = JsMath.dist(p, Params.HUB);
            if (hub < 150) continue;
            if (p.x + rules.zoneRadius + 20 > rules.keepClear[0] && p.y + rules.zoneRadius + 20 > rules.keepClear[1]) continue;
            double clear = Double.POSITIVE_INFINITY;
            for (Pt r : recent) clear = Math.min(clear, JsMath.dist(p, r));
            if (clear >= rules.zoneRadius * 2.5) return p;
            if (clear > bestScore) { bestScore = clear; best = p; }
        }
        return best != null ? best : new Pt(Params.HUB.x + 300, Params.HUB.y);
    }

    static Pt placeWaypoint(Rng rng, Pt c, double radius, List<Pt> existing) {
        double r = radius * 0.8;
        Pt best = null;
        double bestClear = -1;
        for (int attempt = 0; attempt < 40; attempt++) {
            double a = rng.next() * Math.PI * 2, d = Math.sqrt(rng.next()) * r;
            Pt p = new Pt(Math.round(c.x + Math.cos(a) * d), Math.round(c.y + Math.sin(a) * d));
            double clear = Double.POSITIVE_INFINITY;
            for (Pt e : existing) clear = Math.min(clear, JsMath.dist(p, e));
            if (clear >= 30) return p;
            if (clear > bestClear) { bestClear = clear; best = p; }
        }
        return best;
    }

    /** What the strategic player sees: expected missions in the window ahead, by size and by missing type. */
    public static Map<String, Object> forecast(List<Phase> phases, double now, DuoRules rules) {
        double end = Math.min(rules.arrivalsStopAt, now + rules.forecastWindow);
        double expected = 0;
        Map<String, Double> size = new LinkedHashMap<>(), missing = new LinkedHashMap<>();
        for (String s : DuoRules.SIZES) size.put(s, 0.0);
        for (String m : DuoRules.TYPES) missing.put(m, 0.0);
        double bigSoon = 0;
        for (Phase p : phases) {
            double overlap = Math.max(0, Math.min(p.end, end) - Math.max(p.start, now));
            if (overlap <= 0) continue;
            double e = overlap * p.intensity / rules.meanGap;
            expected += e;
            for (String s : DuoRules.SIZES) size.merge(s, e * p.sizeWeights.get(s), Double::sum);
            for (String m : DuoRules.TYPES) missing.merge(m, e * p.missingWeights.get(m), Double::sum);
            double soon = Math.max(0, Math.min(p.end, Math.min(end, now + 60)) - Math.max(p.start, now));
            bigSoon += soon * p.intensity / rules.meanGap * (p.sizeWeights.get("D") + p.sizeWeights.get("E"));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("window", end - now);
        out.put("expectedMissions", round2(expected));
        if (expected > 0) {
            for (String s : DuoRules.SIZES) size.put(s, round2(size.get(s) / expected));
            for (String m : DuoRules.TYPES) missing.put(m, round2(missing.get(m) / expected));
        }
        out.put("size", size);
        out.put("missing", missing);
        // Chance of at least one D or E mission in the next minute
        double pBig = 1 - Math.exp(-bigSoon);
        out.put("bigMissionNextMinute", round2(pBig));
        out.put("bigMissionLikely", pBig >= 0.5);
        return out;
    }

    private static double[] weights(Map<String, Double> m, String[] keys) {
        double[] w = new double[keys.length];
        for (int i = 0; i < keys.length; i++) w[i] = m.get(keys[i]);
        return w;
    }

    static double round2(double v) { return Math.round(v * 100) / 100.0; }
}

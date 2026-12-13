package server.strattac.duo;

import server.strattac.JsMath;
import server.strattac.Model.Pt;
import server.strattac.Rng;
import server.strattac.duo.DuoModel.Drone;
import server.strattac.duo.DuoModel.Mission;
import server.strattac.duo.DuoModel.Request;
import server.strattac.duo.DuoModel.Task;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The simple AI partners: short, readable rules that act at a human pace through the same actions a player sends.
 * Their delays are drawn from a generator seeded by the game, so an AI-with-AI game replays exactly.
 */
public final class DuoAI {
    /** Play-style settings (defaults = the standard partner). Used by feasibility sweeps and style fitting. */
    public static final class Style {
        public boolean parallel = false;      // strategic: send enough of each type for every task at once
        public int extraSpares = 0;           // strategic: extra spares on top of the standard rule
        public boolean spareOnSmall = false;  // strategic: also send a spare on A-C missions
        public int keepSpares = 1;            // tactical: idle drones of an unneeded type kept per type
        public boolean honourAsks = true;     // tactical: give all spares back when strategic asks
        @Override public String toString() { return "parallel=" + parallel + " extra=" + extraSpares + " smallSpare=" + spareOnSmall + " keep=" + keepSpares + " honour=" + honourAsks; }
    }

    private DuoAI() {}

    /** Shared timing: every decision waits a human-like delay before it is carried out. */
    abstract static class Base implements DuoRooms.Agent {
        protected final Rng rng;
        /** Scales every delay; 1 is the data-collection setting. */
        protected final double pace;
        private final Map<String, Double> due = new HashMap<>();
        /** When each delay started, so the partner's screen can show the decision being made over that time. */
        private final Map<String, Double> began = new HashMap<>();
        /** The last action taken and when, for the partner's screen ("Sent ...", "Deployed ..."). */
        protected Map<String, Object> lastAction;
        protected double lastActionAt = -1;
        /** Told about each action this AI takes and the engine's answer (the chatting partner explains them). */
        java.util.function.BiConsumer<Map<String, Object>, Map<String, Object>> observer;

        Base(long seed, double pace) { this.rng = new Rng(seed); this.pace = pace; }

        @Override public String kind() { return "ai"; }

        /** True once {@code key} has waited its delay (drawn the first time it is asked about). */
        protected boolean ready(String key, double now, double min, double max) {
            Double at = due.get(key);
            if (at == null) { due.put(key, now + pace * rng.randFloat(min, max)); began.put(key, now); return false; }
            return now >= at - 1e-9;
        }

        protected void forget(String key) { due.remove(key); began.remove(key); }

        /** How far through its delay a decision is (0 to 1), or -1 if it is not pending. Reads only: draws no numbers. */
        protected double progress(String key, double now) {
            Double at = due.get(key), from = began.get(key);
            if (at == null || from == null || now >= at - 1e-9) return -1;
            return at - from <= 0 ? 1 : Math.max(0, Math.min(1, (now - from) / (at - from)));
        }

        protected Double dueAt(String key) { return due.get(key); }

        /**
         * What this AI is doing now, for the player's view of its screen: the decision it is working on and how far
         * it has got, or the last thing it did. Reads the game only; it does not change what the AI does.
         */
        public abstract Map<String, Object> activity(DuoEngine e);

        protected Map<String, Object> recent(DuoEngine e, Map<String, Object> out) {
            if (lastAction != null && e.time() - lastActionAt < 3) {
                out.put("status", "done");
                out.put("did", lastAction);
            } else out.put("status", "idle");
            return out;
        }

        protected Map<String, Object> send(DuoEngine e, String role, Object... kv) {
            Map<String, Object> a = DuoEngine.map(kv);
            a.put("role", role);
            Map<String, Object> out = e.dispatch(a);
            if (Boolean.TRUE.equals(out.get("ok")) && !"DUO_PING".equals(a.get("type"))) {
                Map<String, Object> did = new LinkedHashMap<>(a);
                did.remove("role");
                if (out.get("droneIds") != null) did.put("droneIds", out.get("droneIds"));
                lastAction = did;
                lastActionAt = e.time();
            }
            if (observer != null) observer.accept(a, out);
            return out;
        }
    }

    /** Sends each mission the smallest team that can chain through all its tasks, and answers requests with the nearest drone. */
    public static class Strategic extends Base {
        private final Set<String> cantSparePinged = new HashSet<>();

        /** Delays are this many times the data-collection values (Will, 8 Dec: a little slower, so players can follow). */
        public static final double PACE = 1.3;
        private double askedHomeAt = -1e9;
        public Style style = new Style();

        public Strategic(long seed) { this(seed, PACE); }
        public Strategic(long seed, double pace) { super(seed ^ 0x57a7, pace); }

        @Override
        public void act(DuoEngine e, String role) {
            double now = e.time();
            for (Mission m : e.missions()) {
                if (!"waiting".equals(m.status) || !ready("send:" + m.id, now, 3, 6)) continue;
                Map<String, Integer> team = team(e, m);
                if (team != null) send(e, role, "type", "DUO_DISPATCH", "missionId", m.id, "counts", team);
                else if (now - askedHomeAt > 30) {
                    // The hub is short of a type this mission needs: ask the tactical player for spare drones back
                    askedHomeAt = now;
                    send(e, role, "type", "DUO_PING", "text", DuoEngine.PING_SEND_HOME);
                }
            }
            for (Request r : e.requests()) {
                if (!"open".equals(r.status) || !ready("req:" + r.id + ":" + r.sent, now, 2, 5)) continue;
                Mission m = mission(e, r.missionId);
                List<String> picked = nearest(e, r.type, m.center, r.count - r.sent);
                if (picked.isEmpty()) {
                    if (cantSparePinged.add(r.id)) send(e, role, "type", "DUO_PING", "text", "Can't spare one");
                    continue;   // ask again next tick: a drone may have come home
                }
                send(e, role, "type", "DUO_DISPATCH", "missionId", r.missionId, "droneIds", picked, "requestId", r.id);
            }
        }

        @Override
        public Map<String, Object> activity(DuoEngine e) {
            double now = e.time();
            Map<String, Object> out = new LinkedHashMap<>();
            // The decision due soonest is the one "on screen"; the rest wait in line
            String bestKey = null;
            double bestDue = Double.MAX_VALUE;
            List<String> queue = new ArrayList<>();
            for (Request r : e.requests()) {
                String k = "req:" + r.id + ":" + r.sent;
                Double d = dueAt(k);
                if ("open".equals(r.status) && d != null && progress(k, now) >= 0) { queue.add(r.missionId); if (d < bestDue) { bestDue = d; bestKey = k; } }
            }
            for (Mission m : e.missions()) {
                String k = "send:" + m.id;
                Double d = dueAt(k);
                if (!"waiting".equals(m.status) || d == null) continue;
                if (progress(k, now) < 0) {   // its time has come, but a type it uses is not at the hub
                    if (bestKey == null) { out.put("status", "waitingForDrones"); out.put("missionId", m.id); }
                    continue;
                }
                queue.add(m.id);
                if (d < bestDue) { bestDue = d; bestKey = k; }
            }
            if (bestKey == null) return out.isEmpty() ? recent(e, out) : out;
            double p = progress(bestKey, now);
            out.put("progress", Math.round(p * 100) / 100.0);
            if (bestKey.startsWith("send:")) {
                Mission m = mission(e, bestKey.substring(5));
                out.put("missionId", m.id);
                Map<String, Integer> team = team(e, m);
                if (p < 0.3 || team == null) out.put("status", "looking");
                else {
                    // The team fills in one drone at a time over the rest of the delay
                    int total = 0;
                    for (int n : team.values()) total += n;
                    int shown = (int) Math.ceil((p - 0.3) / 0.7 * total);
                    Map<String, Integer> draft = DuoRules.zero();
                    for (String type : DuoRules.TYPES) {
                        int n = Math.min(team.get(type), shown);
                        draft.put(type, n);
                        shown -= n;
                    }
                    out.put("status", "choosing");
                    out.put("counts", draft);
                }
            } else {
                String[] parts = bestKey.split(":");
                Request r = null;
                for (Request x : e.requests()) if (x.id.equals(parts[1])) r = x;
                out.put("missionId", r.missionId);
                out.put("requestId", r.id);
                out.put("droneType", r.type);
                out.put("count", r.count - r.sent);
                if (p < 0.4) out.put("status", "reading");
                else {
                    out.put("status", "answering");
                    out.put("droneIds", nearest(e, r.type, mission(e, r.missionId).center, r.count - r.sent));
                }
            }
            queue.remove(out.get("missionId"));
            out.put("queue", queue);
            return out;
        }

        /** Per type, the most any single task needs (chaining covers the rest), plus one spare of the type the hub can best afford. */
        Map<String, Integer> team(DuoEngine e, Mission m) {
            Map<String, Integer> want = DuoRules.zero();
            for (Task t : m.tasks) for (Map.Entry<String, Integer> n : t.need.entrySet())
                if (style.parallel) want.merge(n.getKey(), n.getValue(), Integer::sum); else want.merge(n.getKey(), n.getValue(), Math::max);
            Map<String, Integer> hub = hub(e);
            for (String type : m.types) if (hub.get(type) < 1) return null;   // wait until every type it uses is home
            Map<String, Integer> team = DuoRules.zero();
            for (String type : DuoRules.TYPES) team.put(type, Math.min(want.get(type), hub.get(type)));
            // The spare: a type this mission uses, with the most drones left over at the hub after this team
            String spare = null;
            int best = 1;
            for (String type : m.types) {
                int left = hub.get(type) - team.get(type);
                if (left > best) { best = left; spare = type; }
            }
            if (spare != null && ("ABC".indexOf(m.size) < 0 || style.spareOnSmall)) team.merge(spare, 1, Integer::sum);
            for (int i = 0; i < style.extraSpares; i++) {
                String t2 = null; int b2 = 0;
                for (String type : m.types) { int left = hub.get(type) - team.get(type); if (left > b2) { b2 = left; t2 = type; } }
                if (t2 != null) team.merge(t2, 1, Integer::sum);
            }
            return team;
        }

        static Map<String, Integer> hub(DuoEngine e) {
            Map<String, Integer> hub = DuoRules.zero();
            for (Drone d : e.drones().values()) if ("hub".equals(d.state)) hub.merge(d.type, 1, Integer::sum);
            return hub;
        }

        static List<String> nearest(DuoEngine e, String type, Pt to, int n) {
            List<Drone> mine = new ArrayList<>();
            for (Drone d : e.drones().values())
                if (d.type.equals(type) && DuoRules.STRATEGIC.equals(d.owner)) mine.add(d);
            double now = e.time();
            mine.sort(Comparator.comparingDouble((Drone d) -> JsMath.dist(DuoPlanner.currentPos(d, now), to)).thenComparing(d -> d.id));
            List<String> out = new ArrayList<>();
            for (int i = 0; i < Math.min(n, mine.size()); i++) out.add(mine.get(i).id);
            return out;
        }
    }

    /** Chains each mission's drones greedily, re-plans when something changes, asks for missing types, releases spare drones. */
    public static class Tactical extends Base {
        private final Map<String, String> planned = new HashMap<>();
        public Style style = new Style();

        public static final double PACE = 1.7;

        public Tactical(long seed) { this(seed, PACE); }
        public Tactical(long seed, double pace) { super(seed ^ 0x7ac7, pace); }

        @Override
        public void act(DuoEngine e, String role) {
            double now = e.time();
            for (Mission m : e.missions()) {
                if (!"active".equals(m.status)) continue;
                List<Drone> team = team(e, m);
                if (team.isEmpty()) continue;
                String sig = signature(m, team) + "|home" + homeAsks(e);
                if (sig.equals(planned.get(m.id))) continue;
                // About a second per drone to work out a plan, at most five
                if (!ready("plan:" + m.id + ":" + sig, now, Math.min(5, 0.6 * team.size()), Math.min(6, 1.2 * team.size()))) continue;
                Plan p = plan(e, m, team, now, style.honourAsks && askedHome(e, now), style.keepSpares);
                send(e, role, "type", "DUO_PLAN", "missionId", m.id, "chains", p.chains);
                planned.put(m.id, sig);
                for (Map.Entry<String, Integer> s : p.shortfall.entrySet()) {
                    int open = 0;
                    for (Request r : e.requests())
                        if (r.missionId.equals(m.id) && r.type.equals(s.getKey()) && "open".equals(r.status)) open += r.count - r.sent;
                    int need = s.getValue() - open;
                    if (need > 0) send(e, role, "type", "DUO_REQUEST", "missionId", m.id, "droneType", s.getKey(), "count", need);
                }
                if (!p.spare.isEmpty()) {
                    send(e, role, "type", "DUO_RELEASE", "droneIds", p.spare);
                    if (askedHome(e, now)) send(e, role, "type", "DUO_PING", "text", DuoEngine.PING_SENDING_HOME);
                }
            }
        }

        /** How many times the strategic player has asked for drones home (a new ask is a reason to look again). */
        private static int homeAsks(DuoEngine e) {
            int n = 0;
            for (DuoModel.Ping p : e.pings()) if (DuoRules.STRATEGIC.equals(p.role) && DuoEngine.PING_SEND_HOME.equals(p.text)) n++;
            return n;
        }

        /** The strategic player asked for drones home in the last 40 s. */
        static boolean askedHome(DuoEngine e, double now) {
            for (DuoModel.Ping p : e.pings())
                if (DuoRules.STRATEGIC.equals(p.role) && DuoEngine.PING_SEND_HOME.equals(p.text) && now - p.t <= 40) return true;
            return false;
        }

        @Override
        public Map<String, Object> activity(DuoEngine e) {
            double now = e.time();
            Map<String, Object> out = new LinkedHashMap<>();
            Mission best = null;
            String bestKey = null;
            double bestDue = Double.MAX_VALUE;
            List<String> queue = new ArrayList<>();
            for (Mission m : e.missions()) {
                if (!"active".equals(m.status)) continue;
                List<Drone> team = team(e, m);
                if (team.isEmpty()) continue;
                String sig = signature(m, team) + "|home" + homeAsks(e);
                if (sig.equals(planned.get(m.id))) continue;
                String k = "plan:" + m.id + ":" + sig;
                Double d = dueAt(k);
                if (d == null || progress(k, now) < 0) continue;
                queue.add(m.id);
                if (d < bestDue) { bestDue = d; bestKey = k; best = m; }
            }
            if (best == null) return recent(e, out);
            double p = progress(bestKey, now);
            out.put("missionId", best.id);
            out.put("progress", Math.round(p * 100) / 100.0);
            List<Drone> team = team(e, best);
            out.put("team", team.stream().map(d -> d.id).toList());
            if (p < 0.25) out.put("status", "looking");
            else {
                // The plan builds up one assignment at a time, in the order the planner made them
                Plan plan = plan(e, best, team, now, askedHome(e, now));
                List<String[]> steps = new ArrayList<>();
                int longest = 0;
                for (List<String> c : plan.chains.values()) longest = Math.max(longest, c.size());
                for (int i = 0; i < longest; i++)
                    for (Map.Entry<String, List<String>> c : plan.chains.entrySet())
                        if (i < c.getValue().size()) steps.add(new String[]{c.getKey(), c.getValue().get(i)});
                int shown = (int) Math.ceil((p - 0.25) / 0.75 * steps.size());
                Map<String, List<String>> draft = new LinkedHashMap<>();
                for (Drone d : team) draft.put(d.id, new ArrayList<>());
                String[] latest = null;
                for (int i = 0; i < Math.min(shown, steps.size()); i++) { draft.get(steps.get(i)[0]).add(steps.get(i)[1]); latest = steps.get(i); }
                out.put("status", "planning");
                out.put("chains", draft);
                if (latest != null) { out.put("droneId", latest[0]); out.put("taskId", latest[1]); }
                if (!plan.shortfall.isEmpty()) out.put("short", plan.shortfall);
            }
            queue.remove(best.id);
            out.put("queue", queue);
            return out;
        }

        static List<Drone> team(DuoEngine e, Mission m) {
            List<Drone> team = new ArrayList<>();
            for (Drone d : e.drones().values()) if (m.id.equals(d.missionId) && DuoRules.TACTICAL.equals(d.owner)) team.add(d);
            return team;
        }

        private static String signature(Mission m, List<Drone> team) {
            StringBuilder sb = new StringBuilder();
            for (Drone d : team) sb.append(d.id).append(',');
            sb.append('|');
            for (Task t : m.tasks) if ("pending".equals(t.status)) sb.append(t.id).append(',');
            return sb.toString();
        }

        public static final class Plan {
            public final Map<String, List<String>> chains = new LinkedHashMap<>();
            public final Map<String, Integer> shortfall = new LinkedHashMap<>();
            public final List<String> spare = new ArrayList<>();
        }

        /**
         * Greedy chaining: tasks in priority order (discovered first, then the most points per second of work); for
         * each, the drones of each needed type that could get there soonest given what they already have to do.
         */
        public static Plan plan(DuoEngine e, Mission m, List<Drone> team, double now) { return plan(e, m, team, now, false); }

        /** As above; {@code giveBack}: the strategic player asked for drones home, so no spare is kept. */
        public static Plan plan(DuoEngine e, Mission m, List<Drone> team, double now, boolean giveBack) { return plan(e, m, team, now, giveBack, 1); }

        public static Plan plan(DuoEngine e, Mission m, List<Drone> team, double now, boolean giveBack, int keepSpares) {
            DuoRules rules = e.rules;
            Plan p = new Plan();
            Map<String, Double> ready = new HashMap<>();
            Map<String, Pt> pos = new HashMap<>();
            for (Drone d : team) {
                p.chains.put(d.id, new ArrayList<>());
                Pt at = DuoPlanner.currentPos(d, now);
                double r = now;
                if ("working".equals(d.state) && d.taskId != null) {
                    Task cur = m.task(d.taskId);
                    p.chains.get(d.id).add(cur.id);
                    r = cur.startTime + cur.workTime;
                    at = cur.waypoint;
                }
                ready.put(d.id, r);
                pos.put(d.id, at);
            }
            List<Task> pending = new ArrayList<>();
            for (Task t : m.tasks) if ("pending".equals(t.status)) pending.add(t);
            pending.sort(Comparator.comparing((Task t) -> !t.discovered).thenComparingDouble(t -> -t.points / t.workTime).thenComparing(t -> t.id));
            Set<String> used = new HashSet<>();
            for (Task t : pending) {
                List<String> pick = new ArrayList<>();
                boolean ok = true;
                for (Map.Entry<String, Integer> n : t.need.entrySet()) {
                    if (n.getValue() == 0) continue;
                    List<Drone> of = new ArrayList<>();
                    for (Drone d : team) if (d.type.equals(n.getKey())) of.add(d);
                    if (of.size() < n.getValue()) {
                        ok = false;
                        p.shortfall.merge(n.getKey(), n.getValue() - of.size(), Math::max);
                        continue;
                    }
                    of.sort(Comparator.comparingDouble((Drone d) -> ready.get(d.id) + JsMath.dist(pos.get(d.id), t.waypoint) / rules.speed.get(d.type))
                            .thenComparing(d -> d.id));
                    for (int i = 0; i < n.getValue(); i++) pick.add(of.get(i).id);
                }
                if (!ok) continue;
                double start = now;
                for (String id : pick) {
                    Drone d = e.drones().get(id);
                    start = Math.max(start, ready.get(id) + JsMath.dist(pos.get(id), t.waypoint) / rules.speed.get(d.type));
                }
                for (String id : pick) {
                    p.chains.get(id).add(t.id);
                    ready.put(id, start + t.workTime);
                    pos.put(id, t.waypoint);
                    used.add(id);
                }
            }
            // Drones with nothing to do, whose type no unfinished task here uses, go back to the strategic player.
            // One of each such type stays as a spare in case a new task turns up, unless the strategic player asked
            // for drones home or another drone of that type is still busy here.
            Map<String, List<Drone>> idleOf = new LinkedHashMap<>();
            for (Drone d : team) {
                if (used.contains(d.id) || "working".equals(d.state)) continue;
                boolean wanted = false;
                for (Task t : pending) if (t.need.getOrDefault(d.type, 0) > 0) wanted = true;
                if (!wanted) idleOf.computeIfAbsent(d.type, k -> new ArrayList<>()).add(d);
            }
            for (Map.Entry<String, List<Drone>> en : idleOf.entrySet()) {
                List<Drone> idle = en.getValue();
                idle.sort(Comparator.comparing(d -> d.id));
                boolean busyOfType = false;
                for (Drone d : team) if (d.type.equals(en.getKey()) && !idle.contains(d)) busyOfType = true;
                int keep = giveBack || busyOfType ? 0 : keepSpares;
                for (int i = keep; i < idle.size(); i++) { p.spare.add(idle.get(i).id); p.chains.remove(idle.get(i).id); }
            }
            return p;
        }
    }

    private static Mission mission(DuoEngine e, String id) {
        for (Mission m : e.missions()) if (m.id.equals(id)) return m;
        return null;
    }
}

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
    private DuoAI() {}

    /** Shared timing: every decision waits a human-like delay before it is carried out. */
    abstract static class Base implements DuoRooms.Agent {
        protected final Rng rng;
        /** Scales every delay; 1 is the data-collection setting. */
        protected final double pace;
        private final Map<String, Double> due = new HashMap<>();
        /** Told about each action this AI takes and the engine's answer (the chatting partner explains them). */
        java.util.function.BiConsumer<Map<String, Object>, Map<String, Object>> observer;

        Base(long seed, double pace) { this.rng = new Rng(seed); this.pace = pace; }

        @Override public String kind() { return "ai"; }

        /** True once {@code key} has waited its delay (drawn the first time it is asked about). */
        protected boolean ready(String key, double now, double min, double max) {
            Double at = due.get(key);
            if (at == null) { due.put(key, now + pace * rng.randFloat(min, max)); return false; }
            return now >= at - 1e-9;
        }

        protected void forget(String key) { due.remove(key); }

        protected Map<String, Object> send(DuoEngine e, String role, Object... kv) {
            Map<String, Object> a = DuoEngine.map(kv);
            a.put("role", role);
            Map<String, Object> out = e.dispatch(a);
            if (observer != null) observer.accept(a, out);
            return out;
        }
    }

    /** Sends each mission the smallest team that can chain through all its tasks, and answers requests with the nearest drone. */
    public static class Strategic extends Base {
        private final Set<String> cantSparePinged = new HashSet<>();

        public Strategic(long seed) { this(seed, 1); }
        public Strategic(long seed, double pace) { super(seed ^ 0x57a7, pace); }

        @Override
        public void act(DuoEngine e, String role) {
            double now = e.time();
            for (Mission m : e.missions()) {
                if (!"waiting".equals(m.status) || !ready("send:" + m.id, now, 3, 6)) continue;
                Map<String, Integer> team = team(e, m);
                if (team != null) send(e, role, "type", "DUO_DISPATCH", "missionId", m.id, "counts", team);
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

        /** Per type, the most any single task needs (chaining covers the rest), plus one spare of the type the hub can best afford. */
        Map<String, Integer> team(DuoEngine e, Mission m) {
            Map<String, Integer> want = DuoRules.zero();
            for (Task t : m.tasks) for (Map.Entry<String, Integer> n : t.need.entrySet()) want.merge(n.getKey(), n.getValue(), Math::max);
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
            if (spare != null && "ABC".indexOf(m.size) < 0) team.merge(spare, 1, Integer::sum);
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

        public Tactical(long seed) { this(seed, 1); }
        public Tactical(long seed, double pace) { super(seed ^ 0x7ac7, pace); }

        @Override
        public void act(DuoEngine e, String role) {
            double now = e.time();
            for (Mission m : e.missions()) {
                if (!"active".equals(m.status)) continue;
                List<Drone> team = team(e, m);
                if (team.isEmpty()) continue;
                String sig = signature(m, team);
                if (sig.equals(planned.get(m.id))) continue;
                // About a second per drone to work out a plan, at most five
                if (!ready("plan:" + m.id + ":" + sig, now, Math.min(5, 0.6 * team.size()), Math.min(6, 1.2 * team.size()))) continue;
                Plan p = plan(e, m, team, now);
                send(e, role, "type", "DUO_PLAN", "missionId", m.id, "chains", p.chains);
                planned.put(m.id, sig);
                for (Map.Entry<String, Integer> s : p.shortfall.entrySet()) {
                    int open = 0;
                    for (Request r : e.requests())
                        if (r.missionId.equals(m.id) && r.type.equals(s.getKey()) && "open".equals(r.status)) open += r.count - r.sent;
                    int need = s.getValue() - open;
                    if (need > 0) send(e, role, "type", "DUO_REQUEST", "missionId", m.id, "droneType", s.getKey(), "count", need);
                }
                if (!p.spare.isEmpty()) send(e, role, "type", "DUO_RELEASE", "droneIds", p.spare);
            }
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
        public static Plan plan(DuoEngine e, Mission m, List<Drone> team, double now) {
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
            // Drones with nothing to do, whose type no unfinished task here uses, go back to the strategic player
            for (Drone d : team) {
                if (used.contains(d.id) || "working".equals(d.state)) continue;
                boolean wanted = false;
                for (Task t : pending) if (t.need.getOrDefault(d.type, 0) > 0) wanted = true;
                if (!wanted) { p.spare.add(d.id); p.chains.remove(d.id); }
            }
            return p;
        }
    }

    private static Mission mission(DuoEngine e, String id) {
        for (Mission m : e.missions()) if (m.id.equals(id)) return m;
        return null;
    }
}

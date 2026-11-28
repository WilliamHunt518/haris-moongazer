package server.strattac.duo;

import server.strattac.JsMath;
import server.strattac.Model.Pt;
import server.strattac.duo.DuoModel.Drone;
import server.strattac.duo.DuoModel.Mission;
import server.strattac.duo.DuoModel.Task;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Projects a tactical plan forward: when each drone reaches each task, when each task starts and ends, and when the
 * mission would finish. A task starts once every drone chained to it has arrived, so the order of each drone's
 * chain decides how long drones wait for each other. Used for the planner's live timeline, the mission's projected
 * finish, the AI partner, and the results page's plan-quality measure.
 */
public final class DuoPlanner {
    private DuoPlanner() {}

    public static final class Slot {
        public String taskId;
        public double arrive, start, end;
    }

    public static final class Projection {
        /** When the last task would finish, or null if some task can never start under this plan. */
        public Double finish;
        public Map<String, double[]> tasks = new LinkedHashMap<>();       // taskId -> {start, end}
        public Map<String, List<Slot>> drones = new LinkedHashMap<>();
        public List<String> problems = new ArrayList<>();
        /** Drone-seconds spent at a task waiting for the rest of its team. */
        public double waiting;
    }

    /**
     * @param chains for each drone in the plan, its remaining tasks in order (a working drone's current task first)
     */
    public static Projection project(Mission m, Map<String, Drone> drones, Map<String, List<String>> chains, double now, DuoRules rules) {
        Projection pr = new Projection();
        Map<String, Integer> ptr = new LinkedHashMap<>();
        Map<String, Double> ready = new LinkedHashMap<>();
        Map<String, Pt> pos = new LinkedHashMap<>();
        Map<String, Boolean> blocked = new LinkedHashMap<>();

        for (Task t : m.tasks) {
            if ("working".equals(t.status) && t.startTime != null) pr.tasks.put(t.id, new double[]{t.startTime, t.startTime + t.workTime});
            else if ("completed".equals(t.status) && t.startTime != null && t.completionTime != null)
                pr.tasks.put(t.id, new double[]{t.startTime, t.completionTime});
        }
        for (Map.Entry<String, List<String>> e : chains.entrySet()) {
            Drone d = drones.get(e.getKey());
            if (d == null) continue;
            pr.drones.put(d.id, new ArrayList<>());
            int p = 0;
            double r = now;
            Pt at = currentPos(d, now);
            List<String> chain = e.getValue();
            if ("working".equals(d.state) && d.taskId != null && !chain.isEmpty() && chain.get(0).equals(d.taskId)) {
                Task cur = m.task(d.taskId);
                if (cur != null && cur.startTime != null) {
                    Slot s = new Slot();
                    s.taskId = cur.id; s.arrive = cur.startTime; s.start = cur.startTime; s.end = cur.startTime + cur.workTime;
                    pr.drones.get(d.id).add(s);
                    r = s.end;
                    at = cur.waypoint;
                }
                p = 1;
            }
            // Skip tasks that are already finished
            while (p < chain.size()) {
                Task t = m.task(chain.get(p));
                if (t == null || "completed".equals(t.status)) p++;
                else break;
            }
            ptr.put(d.id, p);
            ready.put(d.id, r);
            pos.put(d.id, at);
            blocked.put(d.id, false);
        }

        boolean progress = true;
        while (progress) {
            progress = false;
            for (Task t : m.tasks) {
                if (pr.tasks.containsKey(t.id)) continue;
                List<String> team = new ArrayList<>();
                boolean allAtHead = true;
                for (Map.Entry<String, List<String>> e : chains.entrySet()) {
                    String id = e.getKey();
                    if (!ptr.containsKey(id)) continue;
                    List<String> chain = e.getValue();
                    int p = ptr.get(id);
                    int idx = chain.subList(Math.min(p, chain.size()), chain.size()).indexOf(t.id);
                    if (idx < 0) continue;
                    team.add(id);
                    if (idx != 0 || blocked.get(id)) allAtHead = false;
                }
                if (team.isEmpty() || !allAtHead) continue;
                if (!covers(team, drones, t.need)) {
                    // Understaffed: the task cannot start, and its drones stop here
                    for (String id : team) blocked.put(id, true);
                    continue;
                }
                double start = now;
                List<Double> arrivals = new ArrayList<>();
                for (String id : team) {
                    Drone d = drones.get(id);
                    double arrive = ready.get(id) + JsMath.dist(pos.get(id), t.waypoint) / rules.speed.get(d.type);
                    arrivals.add(arrive);
                    start = Math.max(start, arrive);
                }
                double end = start + t.workTime;
                pr.tasks.put(t.id, new double[]{start, end});
                for (int i = 0; i < team.size(); i++) {
                    String id = team.get(i);
                    Slot s = new Slot();
                    s.taskId = t.id; s.arrive = arrivals.get(i); s.start = start; s.end = end;
                    pr.drones.get(id).add(s);
                    pr.waiting += start - arrivals.get(i);
                    ready.put(id, end);
                    pos.put(id, t.waypoint);
                    ptr.put(id, ptr.get(id) + 1);
                }
                progress = true;
            }
        }

        double finish = now;
        boolean complete = true;
        for (Task t : m.tasks) {
            if ("completed".equals(t.status)) { if (t.completionTime != null) finish = Math.max(finish, t.completionTime); continue; }
            double[] se = pr.tasks.get(t.id);
            if (se != null) { finish = Math.max(finish, se[1]); continue; }
            complete = false;
            List<String> team = new ArrayList<>();
            for (Map.Entry<String, List<String>> e : chains.entrySet())
                if (ptr.containsKey(e.getKey()) && e.getValue().contains(t.id)) team.add(e.getKey());
            if (team.isEmpty()) pr.problems.add("unassigned:" + t.id);
            else if (!covers(team, drones, t.need)) pr.problems.add("understaffed:" + t.id);
            else pr.problems.add("blocked:" + t.id);
        }
        pr.finish = complete ? round1(finish) : null;
        return pr;
    }

    /** The plan currently deployed on a mission's drones. */
    public static Map<String, List<String>> liveChains(Mission m, Map<String, Drone> drones) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (Drone d : drones.values())
            if (m.id.equals(d.missionId) && DuoRules.TACTICAL.equals(d.owner)) out.put(d.id, new ArrayList<>(d.chain));
        return out;
    }

    static boolean covers(List<String> team, Map<String, Drone> drones, Map<String, Integer> need) {
        Map<String, Integer> have = DuoRules.zero();
        for (String id : team) have.merge(drones.get(id).type, 1, Integer::sum);
        for (Map.Entry<String, Integer> e : need.entrySet()) if (have.get(e.getKey()) < e.getValue()) return false;
        return true;
    }

    public static Pt currentPos(Drone d, double now) {
        if (!"flying".equals(d.state) || d.from == null || d.to == null) return d.pos;
        double span = d.legEnd - d.legStart;
        double f = span <= 0 ? 1 : Math.min(1, Math.max(0, (now - d.legStart) / span));
        return new Pt(d.from.x + (d.to.x - d.from.x) * f, d.from.y + (d.to.y - d.from.y) * f);
    }

    static double round1(double v) { return Math.round(v * 10) / 10.0; }
}

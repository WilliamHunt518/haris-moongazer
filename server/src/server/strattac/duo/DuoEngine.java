package server.strattac.duo;

import server.strattac.JsMath;
import server.strattac.Model.Pt;
import server.strattac.Params;
import server.strattac.Rng;
import server.strattac.duo.DuoModel.Drone;
import server.strattac.duo.DuoModel.Mission;
import server.strattac.duo.DuoModel.Ping;
import server.strattac.duo.DuoModel.Request;
import server.strattac.duo.DuoModel.Score;
import server.strattac.duo.DuoModel.Task;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * One duo game (Relay Rescue), the StratTac engine's two-role mode. The strategic player sends teams from the hub
 * and answers requests; the tactical player chains each mission's drones through its tasks, handles discovered
 * tasks, and asks for drone types it lacks. The clock runs in fixed 0.1 s ticks, so a seed and the same actions at
 * the same ticks always give the same game.
 */
public class DuoEngine {

    public static final double TICK = 0.1;
    public static final String PING_SEND_HOME = "Send drones home when free", PING_SENDING_HOME = "Sending drones home";
    public static final String[] PINGS = {"On it", "Can't spare one", "Hurry please", "Thanks", PING_SEND_HOME, PING_SENDING_HOME};
    private static final long DISCOVERY_SALT = 0xd15c;

    public final DuoRules rules;
    public final long seed;
    private final DuoGen.Plan plan;
    private final Rng discoveryRng;
    private final Consumer<Map<String, Object>> sink;

    private String phase = "setup";   // setup, playing, ended
    private double t = 0, carry = 0;
    private int nextBlueprint = 0, requestSeq = 0, taskSeq = 0, eventSeq = 0;
    private final List<Mission> missions = new ArrayList<>();
    private final Map<String, Drone> drones = new LinkedHashMap<>();
    private final List<Request> requests = new ArrayList<>();
    private final List<Ping> pings = new ArrayList<>();
    private final List<Map<String, Object>> events = new ArrayList<>();
    private final Score score = new Score();
    private double lastProjection = -1;

    /** The practice round: one scripted mission whose first finished task always uncovers a task needing its missing type. */
    public final boolean tutorial;

    public DuoEngine(DuoRules rules, long seed, Consumer<Map<String, Object>> sink) {
        this(rules, seed, sink, false);
    }

    public DuoEngine(DuoRules rules, long seed, Consumer<Map<String, Object>> sink, boolean tutorial) {
        this.rules = rules;
        this.seed = seed;
        this.sink = sink;
        this.tutorial = tutorial;
        this.plan = tutorial ? DuoGen.tutorialPlan(rules) : DuoGen.generate(seed, rules);
        this.discoveryRng = new Rng(seed ^ DISCOVERY_SALT);
        for (String type : DuoRules.TYPES) {
            for (int i = 1; i <= rules.fleet.get(type); i++) {
                Drone d = new Drone();
                d.id = DuoRules.prefix(type) + i;
                d.type = type;
                d.pos = Params.HUB.copy();
                drones.put(d.id, d);
            }
        }
    }

    // ---- Clock -----------------------------------------------------------------------------------------------

    public synchronized void start() {
        if (!"setup".equals(phase)) return;
        phase = "playing";
        log("game_start", null, "seed", seed, "duration", rules.duration, "fleet", rules.fleet);
    }

    /** Advances the game by {@code dt} seconds of wall time, in whole ticks. */
    public synchronized void step(double dt) {
        if (!"playing".equals(phase)) return;
        carry += dt;
        while (carry >= TICK - 1e-9 && "playing".equals(phase)) {
            carry -= TICK;
            tick();
        }
    }

    private void tick() {
        t = Math.round((t + TICK) * 10) / 10.0;
        // 1. Arrivals
        while (nextBlueprint < plan.missions.size() && plan.missions.get(nextBlueprint).arrivalTime <= t + 1e-9)
            spawn(plan.missions.get(nextBlueprint++));
        // 2. Movement
        for (Drone d : drones.values()) if ("flying".equals(d.state)) move(d);
        // 3. Idle tactical drones with a plan head off to their next task
        for (Drone d : drones.values()) if ("idle".equals(d.state) && !d.chain.isEmpty()) retarget(d);
        // 4. Tasks whose team has assembled start; 5. working tasks finish
        for (Mission m : new ArrayList<>(missions)) {
            if (!"active".equals(m.status)) continue;
            for (Task task : new ArrayList<>(m.tasks)) {
                if ("pending".equals(task.status)) tryStart(m, task);
                else if ("working".equals(task.status) && t >= task.startTime + task.workTime - 1e-9) finish(m, task);
            }
        }
        // 6. Waiting penalties
        for (Mission m : missions) {
            if ("completed".equals(m.status)) continue;
            for (Task task : m.tasks) {
                if ("completed".equals(task.status)) continue;
                double rate = rules.sizeRate.get(m.size) * task.points * rules.penaltyScale
                        * (task.discovered ? rules.discoveredPenaltyFactor : 1);
                task.penalty += rate * TICK;
                m.penalty += rate * TICK;
                score.penalty += rate * TICK;
            }
        }
        // 7. Plan projections, once a second
        if (t - lastProjection >= 1 - 1e-9) { lastProjection = t; refreshProjections(); }
        if (t >= rules.duration - 1e-9) end();
    }

    private void spawn(DuoGen.Blueprint b) {
        Mission m = new Mission();
        m.id = b.id;
        m.size = b.size;
        m.missingType = b.missingType;
        m.types = DuoGen.presentTypes(b.missingType);
        m.center = b.center.copy();
        m.radius = rules.zoneRadius;
        m.arrivalTime = t;
        for (int i = 0; i < b.taskTypes.size(); i++) m.tasks.add(newTask(m, b.taskTypes.get(i), b.waypoints.get(i), false));
        missions.add(m);
        List<Map<String, Object>> ts = new ArrayList<>();
        for (Task task : m.tasks) ts.add(map("id", task.id, "taskType", task.type, "need", task.need));
        log("mission_arrived", null, "missionId", m.id, "size", m.size, "missingType", m.missingType, "tasks", ts,
                "center", m.center);
    }

    private Task newTask(Mission m, int type, Pt wp, boolean discovered) {
        DuoRules.TaskType tt = DuoRules.task(type);
        Task task = new Task();
        task.id = m.id + "-T" + (++taskSeq);
        task.missionId = m.id;
        task.type = type;
        task.name = tt.name;
        task.need = new LinkedHashMap<>(tt.need);
        task.workTime = tt.workTime;
        task.points = tt.points;
        task.waypoint = wp;
        task.discovered = discovered;
        if (discovered) task.discoveredAt = t;
        return task;
    }

    private void move(Drone d) {
        if (t < d.legEnd - 1e-9) { d.pos = DuoPlanner.currentPos(d, t); return; }
        d.pos = d.to.copy();
        String purpose = d.purpose;
        d.purpose = null; d.from = null; d.to = null;
        switch (purpose == null ? "" : purpose) {
            case "to_hub" -> {
                d.state = "hub"; d.owner = DuoRules.STRATEGIC; d.missionId = null; d.taskId = null; d.chain.clear();
                log("drone_home", null, "droneId", d.id);
            }
            case "to_task" -> d.state = "waiting";
            default -> { d.state = "idle"; d.taskId = null; }
        }
    }

    private void fly(Drone d, Pt target, String purpose) {
        Pt from = DuoPlanner.currentPos(d, t);
        d.state = "flying";
        d.purpose = purpose;
        d.from = from.copy();
        d.to = target.copy();
        d.legStart = t;
        d.legEnd = t + JsMath.dist(from, target) / rules.speed.get(d.type);
        d.pos = from.copy();
    }

    /** Points a tactical drone at the first unfinished task of its chain (or leaves it hovering if there is none). */
    private void retarget(Drone d) {
        if ("working".equals(d.state) || !DuoRules.TACTICAL.equals(d.owner)) return;
        Mission m = mission(d.missionId);
        while (!d.chain.isEmpty()) {
            Task head = m == null ? null : m.task(d.chain.get(0));
            if (head == null || "completed".equals(head.status)) d.chain.remove(0);
            else break;
        }
        if (d.chain.isEmpty()) {
            if ("flying".equals(d.state) && "to_task".equals(d.purpose)) { d.pos = DuoPlanner.currentPos(d, t); d.state = "idle"; d.purpose = null; d.from = d.to = null; }
            else if ("waiting".equals(d.state)) d.state = "idle";
            d.taskId = null;
            return;
        }
        Task head = m.task(d.chain.get(0));
        if (head.id.equals(d.taskId) && ("waiting".equals(d.state) || ("flying".equals(d.state) && "to_task".equals(d.purpose)))) return;
        d.taskId = head.id;
        Pt at = DuoPlanner.currentPos(d, t);
        if (JsMath.dist(at, head.waypoint) < 0.5) { d.pos = head.waypoint.copy(); d.state = "waiting"; d.purpose = null; d.from = d.to = null; }
        else fly(d, head.waypoint, "to_task");
    }

    private void tryStart(Mission m, Task task) {
        List<String> team = new ArrayList<>();
        for (Drone d : drones.values())
            if ("waiting".equals(d.state) && task.id.equals(d.taskId) && m.id.equals(d.missionId)) team.add(d.id);
        if (team.isEmpty() || !DuoPlanner.covers(team, drones, task.need)) return;
        task.status = "working";
        task.startTime = t;
        task.droneIds = team;
        for (String id : team) drones.get(id).state = "working";
        log("task_started", null, "missionId", m.id, "taskId", task.id, "droneIds", team);
    }

    private void finish(Mission m, Task task) {
        task.status = "completed";
        task.completionTime = t;
        m.points += task.points;
        score.points += task.points;
        score.tasksCompleted++;
        boolean onTime = false;
        if (task.discovered && t - task.discoveredAt <= rules.discoveredBonusWindow + 1e-9) {
            onTime = true;
            score.bonus += rules.discoveredBonus;
            score.discoveredOnTime++;
        }
        log("task_completed", null, "missionId", m.id, "taskId", task.id, "points", task.points,
                "discovered", task.discovered, "onTime", onTime, "penalty", round1(task.penalty));
        for (String id : task.droneIds) {
            Drone d = drones.get(id);
            d.state = "idle";
            if (!d.chain.isEmpty() && d.chain.get(0).equals(task.id)) d.chain.remove(0);
            d.taskId = null;
        }
        maybeDiscover(m, task);
        if (m.allDone()) completeMission(m);
    }

    private void maybeDiscover(Mission m, Task done) {
        if (m.discoveryRolled) return;
        if (tutorial) {
            if (!DuoRules.task(done.type).uncovers) return;
            m.discoveryRolled = true;
            Pt wp = new Pt(done.waypoint.x + 30, done.waypoint.y + 45);
            Task task = newTask(m, 6, wp, true);   // Evacuate: Lifter + Medic
            m.tasks.add(task);
            score.discovered++;
            log("task_discovered", null, "missionId", m.id, "taskId", task.id, "taskType", 6, "need", task.need,
                    "needsMissingType", true, "fromTaskId", done.id);
            return;
        }
        double p = DuoRules.task(done.type).uncovers ? rules.pDiscoverUncover : rules.pDiscoverOther;
        double roll = discoveryRng.next();
        // Every finished task rolls until the mission has had its one discovery
        if (roll >= p) return;
        m.discoveryRolled = true;
        boolean needsMissing = discoveryRng.next() < rules.pNeedsMissingType;
        List<Integer> options = new ArrayList<>();
        for (DuoRules.TaskType tt : DuoRules.TASKS) {
            boolean usesMissing = tt.needs(m.missingType);
            if (needsMissing ? usesMissing : tt.fitsWithin(m.types)) options.add(tt.id);
        }
        int type = options.get(discoveryRng.randInt(0, options.size()));
        List<Pt> existing = new ArrayList<>();
        for (Task x : m.tasks) existing.add(x.waypoint);
        Pt wp = DuoGen.placeWaypoint(discoveryRng, done.waypoint, rules.zoneRadius * 0.6, existing);
        double dx = wp.x - m.center.x, dy = wp.y - m.center.y, r = Math.hypot(dx, dy), max = m.radius * 0.9;
        if (r > max) wp = new Pt(Math.round(m.center.x + dx / r * max), Math.round(m.center.y + dy / r * max));
        Task task = newTask(m, type, wp, true);
        m.tasks.add(task);
        score.discovered++;
        log("task_discovered", null, "missionId", m.id, "taskId", task.id, "taskType", type, "need", task.need,
                "needsMissingType", task.need.getOrDefault(m.missingType, 0) > 0, "fromTaskId", done.id);
        // Often more turns up with it: one or two tasks of the types the team already has, so drones sent home early
        // can be missed (Will, 8 Dec)
        double extraRoll = discoveryRng.next();
        int extra = extraRoll < rules.pDiscoverTwoMore ? 2 : extraRoll < rules.pDiscoverTwoMore + rules.pDiscoverOneMore ? 1 : 0;
        List<Integer> own = new ArrayList<>();
        for (DuoRules.TaskType tt : DuoRules.TASKS) if (tt.fitsWithin(m.types)) own.add(tt.id);
        for (int i = 0; i < extra; i++) {
            int et = own.get(discoveryRng.randInt(0, own.size()));
            existing.add(task.waypoint);
            Pt ewp = DuoGen.placeWaypoint(discoveryRng, done.waypoint, rules.zoneRadius * 0.7, existing);
            double ex = ewp.x - m.center.x, ey = ewp.y - m.center.y, er = Math.hypot(ex, ey);
            if (er > max) ewp = new Pt(Math.round(m.center.x + ex / er * max), Math.round(m.center.y + ey / er * max));
            task = newTask(m, et, ewp, true);
            m.tasks.add(task);
            score.discovered++;
            log("task_discovered", null, "missionId", m.id, "taskId", task.id, "taskType", et, "need", task.need,
                    "needsMissingType", false, "fromTaskId", done.id, "extra", true);
        }
    }

    private void completeMission(Mission m) {
        m.status = "completed";
        m.completionTime = t;
        m.projectedFinish = null;
        m.planProblems.clear();
        score.missionsCompleted++;
        for (Request r : requests)
            if (r.missionId.equals(m.id) && "open".equals(r.status)) { r.status = "cancelled"; log("request_closed", null, "requestId", r.id, "reason", "mission_completed"); }
        for (Drone d : drones.values()) {
            if (!m.id.equals(d.missionId)) continue;
            d.chain.clear();
            d.taskId = null;
            d.owner = DuoRules.STRATEGIC;
            d.missionId = null;
            fly(d, Params.HUB, "to_hub");
        }
        log("mission_completed", null, "missionId", m.id, "points", m.points, "penalty", round1(m.penalty),
                "duration", round1(t - m.arrivalTime));
    }

    private void end() {
        phase = "ended";
        for (Mission m : missions) {
            if ("completed".equals(m.status)) continue;
            m.status = "failed";
            for (Task task : m.tasks) if (!"completed".equals(task.status)) { task.status = "failed"; score.tasksFailed++; }
        }
        log("game_end", null, "score", score.total(), "summary", summary());
    }

    private void refreshProjections() {
        for (Mission m : missions) {
            if (!"active".equals(m.status)) continue;
            DuoPlanner.Projection pr = DuoPlanner.project(m, drones, DuoPlanner.liveChains(m, drones), t, rules);
            m.projectedFinish = pr.finish;
            m.planProblems = pr.problems;
            for (Task task : m.tasks) if ("pending".equals(task.status)) {
                List<String> ids = new ArrayList<>();
                for (Drone d : drones.values()) if (m.id.equals(d.missionId) && d.chain.contains(task.id)) ids.add(d.id);
                task.droneIds = ids;
            }
        }
    }

    // ---- Actions ---------------------------------------------------------------------------------------------

    /** Applies one player action. Returns {"ok": true, ...} or {"ok": false, "error": ...}; a refused action changes nothing. */
    public synchronized Map<String, Object> dispatch(Map<String, Object> a) {
        String type = str(a, "type");
        String role = str(a, "role");
        try {
            if (!"playing".equals(phase) && !"DUO_PREVIEW".equals(type)) throw new Refused("The game is not running");
            return switch (type == null ? "" : type) {
                case "DUO_DISPATCH" -> { need(role, DuoRules.STRATEGIC); yield dispatchDrones(a, role); }
                case "DUO_PLAN" -> { need(role, DuoRules.TACTICAL); yield applyPlan(a, role); }
                case "DUO_PREVIEW" -> { need(role, DuoRules.TACTICAL); yield preview(a); }
                case "DUO_RELEASE" -> { need(role, DuoRules.TACTICAL); yield release(a, role); }
                case "DUO_REQUEST" -> { need(role, DuoRules.TACTICAL); yield request(a, role); }
                case "DUO_CANCEL_REQUEST" -> { need(role, DuoRules.TACTICAL); yield cancelRequest(a, role); }
                case "DUO_PING" -> ping(a, role);
                case "DUO_VIEW" -> { log("view", role, "what", a.get("what"), "missionId", a.get("missionId")); yield ok(); }
                default -> throw new Refused("Unknown action " + type);
            };
        } catch (Refused e) {
            return map("ok", false, "error", e.getMessage());
        }
    }

    private Map<String, Object> dispatchDrones(Map<String, Object> a, String role) {
        Mission m = activeOrWaiting(str(a, "missionId"));
        List<Drone> picked = new ArrayList<>();
        if (a.get("droneIds") instanceof List<?> ids) {
            Set<String> seen = new HashSet<>();
            for (Object o : ids) {
                Drone d = drones.get(String.valueOf(o));
                if (d == null || !seen.add(d.id)) throw new Refused("Unknown or repeated drone " + o);
                if (!DuoRules.STRATEGIC.equals(d.owner)) throw new Refused(d.id + " is not yours to send");
                picked.add(d);
            }
        } else if (a.get("counts") instanceof Map<?, ?> counts) {
            for (String type : DuoRules.TYPES) {
                int n = counts.get(type) instanceof Number x ? x.intValue() : 0;
                List<Drone> atHub = new ArrayList<>();
                for (Drone d : drones.values()) if (type.equals(d.type) && "hub".equals(d.state)) atHub.add(d);
                if (n > atHub.size()) throw new Refused("Only " + atHub.size() + " " + type + " at the hub");
                picked.addAll(atHub.subList(0, n));
            }
        }
        if (picked.isEmpty()) throw new Refused("No drones chosen");
        if ("waiting".equals(m.status)) { m.status = "active"; m.dispatchTime = t; }
        List<String> ids = new ArrayList<>();
        int i = 0;
        for (Drone d : picked) {
            d.owner = DuoRules.TACTICAL;
            d.missionId = m.id;
            d.chain.clear();
            d.taskId = null;
            fly(d, loiterSlot(m, d, i++), "to_mission");
            ids.add(d.id);
        }
        // Credit open requests for this mission, the named one first
        String requestId = str(a, "requestId");
        List<String> answered = new ArrayList<>();
        Map<String, Integer> sentByType = DuoRules.zero();
        for (Drone d : picked) sentByType.merge(d.type, 1, Integer::sum);
        List<Request> open = new ArrayList<>();
        for (Request r : requests) if (r.missionId.equals(m.id) && "open".equals(r.status)) {
            if (r.id.equals(requestId)) open.add(0, r); else open.add(r);
        }
        for (Request r : open) {
            int give = Math.min(sentByType.get(r.type), r.count - r.sent);
            if (give <= 0) continue;
            sentByType.merge(r.type, -give, Integer::sum);
            r.sent += give;
            for (Drone d : picked) if (d.type.equals(r.type) && r.droneIds.size() < r.sent && !r.droneIds.contains(d.id)) r.droneIds.add(d.id);
            if (r.sent >= r.count) { r.status = "answered"; r.answeredAt = t; answered.add(r.id); }
        }
        log("drones_dispatched", role, "missionId", m.id, "droneIds", ids, "requestsAnswered", answered);
        return map("ok", true, "droneIds", ids, "requestsAnswered", answered);
    }

    private Map<String, Object> applyPlan(Map<String, Object> a, String role) {
        Mission m = activeOrWaiting(str(a, "missionId"));
        Map<String, List<String>> chains = parseChains(m, a.get("chains"));
        // Drones working on a task keep it at the head of their chain
        for (Drone d : drones.values()) {
            if (!m.id.equals(d.missionId) || !"working".equals(d.state)) continue;
            List<String> c = chains.computeIfAbsent(d.id, k -> new ArrayList<>());
            c.remove(d.taskId);
            c.add(0, d.taskId);
        }
        // No task may have more drones of a type than it needs
        for (Task task : m.tasks) {
            if ("completed".equals(task.status)) continue;
            Map<String, Integer> have = DuoRules.zero();
            for (Map.Entry<String, List<String>> e : chains.entrySet())
                if (e.getValue().contains(task.id)) have.merge(drones.get(e.getKey()).type, 1, Integer::sum);
            for (String type : DuoRules.TYPES)
                if (have.get(type) > task.need.getOrDefault(type, 0))
                    throw new Refused(task.name + " needs only " + task.need.getOrDefault(type, 0) + " " + type);
        }
        for (Drone d : drones.values()) {
            if (!m.id.equals(d.missionId) || !DuoRules.TACTICAL.equals(d.owner)) continue;
            d.chain = new ArrayList<>(chains.getOrDefault(d.id, List.of()));
            retarget(d);
        }
        DuoPlanner.Projection pr = DuoPlanner.project(m, drones, DuoPlanner.liveChains(m, drones), t, rules);
        m.projectedFinish = pr.finish;
        m.planProblems = pr.problems;
        log("plan_deployed", role, "missionId", m.id, "chains", chains, "projectedFinish", pr.finish,
                "waiting", round1(pr.waiting), "problems", pr.problems);
        return map("ok", true, "projection", pr);
    }

    private Map<String, Object> preview(Map<String, Object> a) {
        Mission m = mission(str(a, "missionId"));
        if (m == null) throw new Refused("No such mission");
        Map<String, List<String>> chains = parseChains(m, a.get("chains"));
        for (Drone d : drones.values()) {
            if (!m.id.equals(d.missionId) || !"working".equals(d.state)) continue;
            List<String> c = chains.computeIfAbsent(d.id, k -> new ArrayList<>());
            c.remove(d.taskId);
            c.add(0, d.taskId);
        }
        return map("ok", true, "projection", DuoPlanner.project(m, drones, chains, t, rules));
    }

    private Map<String, List<String>> parseChains(Mission m, Object raw) {
        Map<String, List<String>> chains = new LinkedHashMap<>();
        if (raw == null) return chains;
        if (!(raw instanceof Map<?, ?> cm)) throw new Refused("chains must map drone ids to task lists");
        for (Map.Entry<?, ?> e : cm.entrySet()) {
            Drone d = drones.get(String.valueOf(e.getKey()));
            if (d == null || !m.id.equals(d.missionId) || !DuoRules.TACTICAL.equals(d.owner))
                throw new Refused(e.getKey() + " is not on this mission");
            List<String> list = new ArrayList<>();
            if (e.getValue() instanceof List<?> l) for (Object o : l) {
                Task task = m.task(String.valueOf(o));
                if (task == null) throw new Refused("Unknown task " + o);
                if ("completed".equals(task.status)) continue;
                if (list.contains(task.id)) throw new Refused(d.id + " has " + task.id + " twice");
                if (!task.need.containsKey(d.type) || task.need.get(d.type) == 0)
                    throw new Refused(task.name + " does not use " + d.type + " drones");
                list.add(task.id);
            }
            chains.put(d.id, list);
        }
        return chains;
    }

    private Map<String, Object> release(Map<String, Object> a, String role) {
        if (!(a.get("droneIds") instanceof List<?> ids) || ids.isEmpty()) throw new Refused("No drones chosen");
        List<Drone> picked = new ArrayList<>();
        for (Object o : ids) {
            Drone d = drones.get(String.valueOf(o));
            if (d == null || !DuoRules.TACTICAL.equals(d.owner)) throw new Refused(o + " is not yours to release");
            if ("working".equals(d.state)) throw new Refused(d.id + " is busy on a task");
            picked.add(d);
        }
        List<String> out = new ArrayList<>();
        for (Drone d : picked) {
            String from = d.missionId;
            d.chain.clear();
            d.taskId = null;
            d.owner = DuoRules.STRATEGIC;
            d.missionId = null;
            fly(d, Params.HUB, "to_hub");
            out.add(d.id + "@" + from);
        }
        log("drones_released", role, "droneIds", out);
        return map("ok", true);
    }

    private Map<String, Object> request(Map<String, Object> a, String role) {
        Mission m = activeOrWaiting(str(a, "missionId"));
        String type = str(a, "droneType");
        if (type == null || !List.of(DuoRules.TYPES).contains(type)) throw new Refused("Unknown drone type " + type);
        int count = a.get("count") instanceof Number n ? n.intValue() : 1;
        if (count < 1 || count > 6) throw new Refused("Ask for 1 to 6 drones");
        Request r = new Request();
        r.id = "R" + (++requestSeq);
        r.missionId = m.id;
        r.taskId = str(a, "taskId");
        r.type = type;
        r.count = count;
        r.createdAt = t;
        requests.add(r);
        log("request_sent", role, "requestId", r.id, "missionId", m.id, "taskId", r.taskId, "droneType", type, "count", count);
        return map("ok", true, "requestId", r.id);
    }

    private Map<String, Object> cancelRequest(Map<String, Object> a, String role) {
        String id = str(a, "requestId");
        for (Request r : requests) if (r.id.equals(id) && "open".equals(r.status)) {
            r.status = "cancelled";
            log("request_closed", role, "requestId", r.id, "reason", "cancelled");
            return ok();
        }
        throw new Refused("No open request " + id);
    }

    private Map<String, Object> ping(Map<String, Object> a, String role) {
        if (!DuoRules.STRATEGIC.equals(role) && !DuoRules.TACTICAL.equals(role)) throw new Refused("Unknown role");
        String text = str(a, "text");
        if (!List.of(PINGS).contains(text)) throw new Refused("Unknown ping");
        Ping p = new Ping();
        p.t = t; p.role = role; p.text = text;
        pings.add(p);
        log("ping", role, "text", text);
        return ok();
    }

    // ---- State for the browser and the logs -----------------------------------------------------------------

    public synchronized Map<String, Object> snapshot() {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("mode", "duo");
        // Changes whenever the clock or anything an action touches changes, so pollers can skip unchanged states
        s.put("version", Math.round(t * 10) * 1_000_000L + eventSeq);
        s.put("phase", phase);
        s.put("t", t);
        s.put("duration", rules.duration);
        s.put("seed", seed);
        s.put("missions", missions);
        s.put("drones", drones.values());
        s.put("requests", requests);
        s.put("pings", pings.size() > 20 ? pings.subList(pings.size() - 20, pings.size()) : pings);
        Map<String, Object> sc = new LinkedHashMap<>();
        sc.put("total", score.total());
        sc.put("points", score.points);
        sc.put("bonus", score.bonus);
        sc.put("penalty", round1(score.penalty));
        sc.put("tasksCompleted", score.tasksCompleted);
        sc.put("tasksFailed", score.tasksFailed);
        sc.put("discovered", score.discovered);
        sc.put("missionsCompleted", score.missionsCompleted);
        s.put("score", sc);
        s.put("reserve", reserve());
        s.put("forecast", DuoGen.forecast(plan.phases, t, rules));
        s.put("feed", feed(30));
        if ("ended".equals(phase)) s.put("summary", summary());
        return s;
    }

    /** Drones at the hub, and drones flying home that the strategic player can redirect, per type. */
    public Map<String, Object> reserve() {
        Map<String, Integer> hub = DuoRules.zero(), returning = DuoRules.zero(), out = DuoRules.zero();
        for (Drone d : drones.values()) {
            if ("hub".equals(d.state)) hub.merge(d.type, 1, Integer::sum);
            else if ("to_hub".equals(d.purpose)) returning.merge(d.type, 1, Integer::sum);
            else out.merge(d.type, 1, Integer::sum);
        }
        return map("hub", hub, "returning", returning, "out", out);
    }

    /** The end-of-game measures for the results page: team score and one or two measures per role. */
    public synchronized Map<String, Object> summary() {
        double reqSum = 0; int reqN = 0;
        for (Request r : requests) if (r.answeredAt != null) { reqSum += r.answeredAt - r.createdAt; reqN++; }
        double dispSum = 0; int dispN = 0;
        for (Mission m : missions) if (m.dispatchTime != null) { dispSum += m.dispatchTime - m.arrivalTime; dispN++; }
        double waitSum = 0; int waitN = 0;
        for (Map<String, Object> e : events) if ("plan_deployed".equals(e.get("type")) && e.get("waiting") instanceof Double w) { waitSum += w; waitN++; }
        int requested = requests.size();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("score", score.total());
        out.put("tasksCompleted", score.tasksCompleted);
        out.put("tasksFailed", score.tasksFailed);
        out.put("discovered", score.discovered);
        out.put("discoveredOnTime", score.discoveredOnTime);
        out.put("missions", missions.size());
        out.put("missionsCompleted", score.missionsCompleted);
        out.put("strategic", map("meanDispatchDelay", dispN == 0 ? null : round1(dispSum / dispN),
                "meanRequestResponse", reqN == 0 ? null : round1(reqSum / reqN), "requestsAnswered", reqN));
        out.put("tactical", map("requests", requested, "meanPlanWaiting", waitN == 0 ? null : round1(waitSum / waitN),
                "plansDeployed", waitN));
        return out;
    }

    private List<Map<String, Object>> feed(int n) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = events.size() - 1; i >= 0 && out.size() < n; i--) {
            Map<String, Object> e = events.get(i);
            if (e.get("role") != null || "task_discovered".equals(e.get("type")) || "mission_arrived".equals(e.get("type"))) out.add(e);
        }
        return out;
    }

    private static final com.google.gson.Gson GSON = new com.google.gson.GsonBuilder().serializeNulls().create();

    /** The snapshot as JSON, serialised under the engine's lock so the browser never sees a half-made tick. */
    public synchronized String snapshotJson() { return GSON.toJson(snapshot()); }

    public synchronized String phase() { return phase; }
    public synchronized double time() { return t; }
    public synchronized List<Map<String, Object>> events() { return new ArrayList<>(events); }
    public DuoGen.Plan plan() { return plan; }
    /** Live objects, for the AI partners and tests running in the same thread as the engine. */
    public List<Mission> missions() { return missions; }
    public Map<String, Drone> drones() { return drones; }
    public List<Request> requests() { return requests; }
    public List<DuoModel.Ping> pings() { return pings; }

    // ---- Helpers ---------------------------------------------------------------------------------------------

    private Pt loiterSlot(Mission m, Drone d, int i) {
        double a = (Rng.hashId(d.id) % 360) * Math.PI / 180;
        double r = m.radius * 0.35;
        return new Pt(Math.round(m.center.x + Math.cos(a) * r), Math.round(m.center.y + Math.sin(a) * r));
    }

    private Mission mission(String id) {
        if (id == null) return null;
        for (Mission m : missions) if (m.id.equals(id)) return m;
        return null;
    }

    private Mission activeOrWaiting(String id) {
        Mission m = mission(id);
        if (m == null) throw new Refused("No such mission " + id);
        if (!"waiting".equals(m.status) && !"active".equals(m.status)) throw new Refused("Mission " + id + " is " + m.status);
        return m;
    }

    private static void need(String role, String wanted) {
        if (!wanted.equals(role)) throw new Refused("Only the " + wanted + " player can do that");
    }

    private void log(String type, String role, Object... kv) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("seq", ++eventSeq);
        e.put("t", t);
        e.put("type", type);
        if (role != null) e.put("role", role);
        for (int i = 0; i < kv.length; i += 2) e.put((String) kv[i], kv[i + 1]);
        events.add(e);
        if (sink != null) sink.accept(e);
    }

    static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    private static Map<String, Object> ok() { return map("ok", true); }

    private static String str(Map<String, Object> a, String k) {
        return a.get(k) instanceof String s ? s : null;
    }

    static double round1(double v) { return Math.round(v * 10) / 10.0; }

    static final class Refused extends RuntimeException {
        Refused(String msg) { super(msg); }
    }
}

package server.controller;

import server.Simulator;
import server.controller.CompanionController.Refused;
import server.model.Coordinate;
import server.model.State;
import server.model.agents.Agent;
import server.model.agents.AgentProgrammed;
import server.model.agents.AgentVirtual;
import server.model.agents.Hub;
import server.model.task.PatrolTask;
import server.model.terrain.Movement;
import server.model.terrain.TerrainMap;
import server.model.task.Task;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Flying one simulated drone of the swarm by hand: the operator takes it over, flies it, and hands it back, while HARIS
 * carries on with the others. Up to three more drones can fly along as wingmen, each holding its place beside or behind
 * the flown one. For scenarios with a "handFlight" block. See docs/hand-flight.md. (Real drones have their
 * own manual control, in the vehicle gateway.)
 */
public class HandFlightController extends AbstractController {

    /** A stick position lasts this long: a page that goes quiet leaves the drone hovering. */
    static final long STICK_MS = 1500;
    /** A gap between the page's messages that is worth a line in the log: they come every 140 ms or so. */
    static final long LATE_MS = 500;
    /** After this long without the page, the drone goes back to the swarm by itself. */
    static final long GONE_MS = 10000;
    private static final double MAX_CLIMB = 3, MAX_TURN = 60;     // m/s, deg/s
    private static final double ACCELERATION = 4;                 // m/s^2, so that the camera doesn't jerk
    private static final double LOW_BATTERY = 0.15;               // where HARIS sends a drone home to charge
    private static final double SWARM_LOG_S = 5, PATH_LOG_S = 1;  // simulated seconds

    private static final int MAX_WINGMEN = 3;
    /** Metres between places, and in height. */
    private static final double SPACING = 12, LAYER = 3;
    /** How high drones fly beside a boat or a ground vehicle that somebody drives, in metres. */
    private static final double ESCORT = 30;
    private static final double WING_TURN = 15;                   // deg/s at which the formation follows a turn
    /**
     * A jet, when the scenario has one: slowest and fastest in m/s, how it starts, m/s² on the throttle, the steepest bank
     * in degrees and how fast it rolls into it, climb in m/s, lowest and highest in metres, and what its wingmen keep
     * between them. A first, simple fixed wing: it always flies forwards and turns by banking. All of it is in jet()
     * and follow(), for a fuller model to replace.
     */
    private static final double JET_MIN = 45, JET_MAX = 160, JET_CRUISE = 90, JET_THROTTLE = 12, JET_BANK = 60, JET_ROLL = 90, JET_CLIMB = 30,
            JET_FLOOR = 40, JET_CEILING = 3000, JET_SPACING = 60, JET_LAYER = 15, JET_ACCELERATION = 20;
    private static final double CATCH_UP = 1.5;                   // wingmen may fly this much faster than the pilot

    /** A drone taken out of the swarm, and what it was doing before. */
    private static class Borrowed {
        AgentVirtual agent;
        String taskId;
        double altitudeBefore;
        double vn, ve, vu;                   // m/s
    }

    private static final class Wingman extends Borrowed {
        int place;                           // 0 is the nearest place on the right, then left, then right again
        double off;                          // metres from its place
    }

    private static final class Flight extends Borrowed {
        String token, shape = "v";
        List<Wingman> wing = new ArrayList<>();
        double wingHeading;                  // follows the drone's heading, not as fast
        double[] stick = new double[4];      // forward, right, climb (m/s), turn (deg/s)
        double[] held = new double[4];       // the same times how many ms each was held since the last tick
        long heldAt, tickAt;                 // ms: counted until, and the last tick
        long stickAt, startedMs;
        double startedAt, distance, nextSwarmLog, nextPathLog;
        boolean jet;
        double speed = JET_CRUISE, bank;     // a jet's speed through the air, and how far it leans into its turn, right wing down
        int completedBefore;
    }

    private Flight flight;
    private double maxSpeed, minHeight, maxHeight;
    private volatile Map<String, String> roles = Map.of();
    private volatile Map<String, Double> lean = Map.of();
    private boolean enabled;

    public HandFlightController(Simulator simulator) {
        super(simulator, HandFlightController.class.getName());
    }

    long now() {
        return System.currentTimeMillis();
    }

    /** @param block the scenario's "handFlight": true, or {maxSpeed, minHeight, maxHeight}; anything else is off */
    public synchronized void configure(Object block) {
        flight = null;
        // The predictive modelling missions run their drones through a step of their own
        enabled = (Boolean.TRUE.equals(block) || block instanceof Map) && !simulator.getState().isPfmMission();
        Map<?, ?> m = block instanceof Map<?, ?> b ? b : Map.of();
        maxSpeed = number(m.get("maxSpeed"), 10, 1, 25);
        roles = Map.of();
        minHeight = number(m.get("minHeight"), 5, 1, 120);
        maxHeight = Math.max(minHeight, number(m.get("maxHeight"), 120, 1, 120));
        Map<?, ?> link = m.get("cameraLink") instanceof Map<?, ?> l ? l : Map.of();
        simulator.getCompanionController().setLink(number(link.get("delay"), 0, 0, 3), number(link.get("rate"), 0, 0, 30), number(link.get("loss"), 0, 0, 0.9));
        simulator.getState().setHandFlight(enabled ? Map.of("maxSpeed", maxSpeed, "maxClimb", MAX_CLIMB, "maxTurn", MAX_TURN, "maxWingmen", MAX_WINGMEN) : null);
    }

    public synchronized boolean isFlying(Agent agent) {
        return flight != null && (flight.agent == agent || wingman(agent) != null);
    }

    public synchronized Map<String, Object> take(String id) throws Refused {
        State state = simulator.getState();
        if (!enabled) throw new Refused(409, "This scenario has no hand flight");
        if (!state.isInProgress()) throw new Refused(409, "The mission isn't running");
        if (flight != null) throw new Refused(409, flight.agent.getId() + " is already being flown");
        Agent a = state.getAgent(id);
        if (a == null) throw new Refused(404, "No such drone");
        String why = cannotTake(a);
        if (why != null) throw new Refused(409, why);

        Flight f = new Flight();
        borrow(f, (AgentVirtual) a);
        f.jet = "jet".equals(a.getCraft());
        f.token = UUID.randomUUID().toString();
        f.wingHeading = a.getHeading();
        f.stickAt = f.heldAt = f.tickAt = f.startedMs = now();
        f.startedAt = state.getTime();
        f.completedBefore = state.getCompletedTasks().size();
        f.nextSwarmLog = f.startedAt + SWARM_LOG_S;
        f.nextPathLog = f.startedAt;
        flight = f;
        LOGGER.info(String.format("%s; HFTAKE; Operator takes over a drone (id, task it leaves, lat, lng, height); %s; %s; %s; %s; %s;",
                state.getTime(), id, f.taskId, a.getCoordinate().getLatitude(), a.getCoordinate().getLongitude(), a.getAltitude()));
        logSwarm("take-over");
        return Map.of("token", f.token, "id", id, "limits", Map.of("maxSpeed", maxSpeed, "minHeight", minHeight, "maxHeight", maxHeight));
    }

    private static String cannotTake(Agent a) {
        if (!(a instanceof AgentVirtual av) || a instanceof AgentProgrammed || a instanceof Hub) return a.getId() + " can't be flown by hand";
        if (a.isTimedOut()) return "No contact with " + a.getId();
        return !av.isAlive() || av.getBattery() < LOW_BATTERY ? a.getId() + " is on its way to charge" : null;
    }

    /** Takes a drone out of the swarm. Its task is free for the others meanwhile. */
    private void borrow(Borrowed b, AgentVirtual a) {
        State state = simulator.getState();
        b.agent = a;
        b.taskId = a.getTask() == null ? null : a.getAllocatedTaskId();
        b.altitudeBefore = a.getAltitude();
        if (b.taskId != null) a.getTask().removeAgent(a.getId());
        state.getAllocation().remove(a.getId());
        simulator.getAllocator().removeFromTempAllocation(a.getId());
        a.setAllocatedTaskId(null);
        a.clearRoute();
        a.clearTempRoute();
        a.setWorking(false);
        a.stopGoingHome();
        a.setAltitude(CompanionController.height(a));
        a.setManuallyControlled(true);       // the allocator passes it over
    }

    /**
     * How many drones fly along, and in which shape: "v" behind the flown drone on both sides, "line" abreast
     * of it, or "ahead", where the pilot can see them.
     * Drones that are waiting for a task are asked first, then those nearest.
     */
    public synchronized Map<String, Object> wingmen(String token, int count, String shape) throws Refused {
        Flight f = mine(token);
        if (count < 0 || count > MAX_WINGMEN) throw new Refused(400, "Up to " + MAX_WINGMEN + " wingmen");
        f.shape = "line".equals(shape) || "ahead".equals(shape) ? shape : "v";
        while (f.wing.size() > count) release(f.wing.remove(f.wing.size() - 1), "HFWOFF", "operator");
        if (f.wing.size() < count) {
            List<AgentVirtual> free = new ArrayList<>();
            for (Agent a : simulator.getState().getAgents())
                if (!isFlying(a) && cannotTake(a) == null && a.getMovement() == Movement.AIR && (f.jet ? "jet-drone".equals(a.getCraft()) : a.getCraft() == null)) free.add((AgentVirtual) a);
            free.sort(Comparator.comparing((AgentVirtual a) -> a.getTask() != null)
                    .thenComparing(a -> a.getCoordinate().getDistance(f.agent.getCoordinate())));
            for (AgentVirtual a : free) {
                if (f.wing.size() == count) break;
                Wingman w = new Wingman();
                borrow(w, a);
                f.wing.add(w);
                LOGGER.info(String.format("%s; HFWON; Drone joins as wingman (id, task it leaves, metres away); %s; %s; %.0f;", simulator.getState().getTime(),
                        a.getId(), w.taskId, a.getCoordinate().getDistance(f.agent.getCoordinate())));
            }
        }
        for (int i = 0; i < f.wing.size(); i++) f.wing.get(i).place = i;
        LOGGER.info(String.format("%s; HFWING; Wingmen set by operator (asked for, flying, shape); %s; %s; %s;", simulator.getState().getTime(), count, f.wing.size(), f.shape));
        return Map.of("wingmen", f.wing.size(), "shape", f.shape);
    }

    private Wingman wingman(Agent a) {
        for (Wingman w : flight.wing) if (w.agent == a) return w;
        return null;
    }

    /** The page sends this several times a second for as long as it has the drone, also when no key is held. */
    public synchronized Map<String, Object> stick(String token, Map<?, ?> body) throws Refused {
        Flight f = mine(token);
        // For the log: how long the page left between two messages, when it is long enough to be felt, and what it held
        long gap = now() - f.stickAt;
        if (gap > LATE_MS && f.stickAt != f.startedMs)
            LOGGER.info(String.format("%s; HFLATE; The page's controls came late (id, ms since the last, sticks let go meanwhile); %s; %s; %s;",
                    simulator.getState().getTime(), f.agent.getId(), gap, gap > STICK_MS));
        hold(f);
        f.stickAt = now();
        f.stick[0] = number(body.get("forward"), 0, -1, 1) * maxSpeed;
        f.stick[1] = number(body.get("right"), 0, -1, 1) * maxSpeed;
        f.stick[2] = number(body.get("climb"), 0, -1, 1) * MAX_CLIMB;
        f.stick[3] = number(body.get("turn"), 0, -1, 1) * MAX_TURN;
        AgentVirtual a = f.agent;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("lat", a.getCoordinate().getLatitude());
        m.put("lng", a.getCoordinate().getLongitude());
        m.put("height", a.getAltitude());
        m.put("heading", (a.getHeading() % 360 + 360) % 360);
        m.put("north", f.vn);
        m.put("east", f.ve);
        m.put("speed", Math.hypot(f.vn, f.ve));
        m.put("battery", a.getBattery());
        m.put("aircraft", craft(a));
        if (f.jet) m.put("bank", f.bank);
        m.put("gap", gap);
        m.put("time", simulator.getState().getTime());
        m.put("wingmen", f.wing.stream().map(w -> Map.of("id", w.agent.getId(), "off", w.off)).toList());
        m.put("shape", f.shape);
        m.put("swarm", swarm(f));
        // A 3D companion, if there is one, is asked for this drone's view for as long as the page keeps flying it
        CompanionController.Look look = new CompanionController.Look(number(body.get("tilt"), 25, surface(f.agent) ? -50 : 0, 89), String.valueOf(body.get("mode")), String.valueOf(body.get("view")),
                false, Boolean.TRUE.equals(body.get("light"))).turned(number(body.get("pan"), 0, -180, 180), number(body.get("zoom"), 1, 1, 8));
        int frame = simulator.getCompanionController().watchAsPilot(a.getId(), look);
        if (frame > 0) m.put("camera", frame);
        // The same camera in a second style, small, beside the main picture
        Object second = body.get("second");
        if (second != null && CompanionController.MODES.contains(String.valueOf(second)) && !String.valueOf(second).equals(look.mode())) {
            String id = a.getId() + "~second";
            CompanionController.Look other = new CompanionController.Look(look.tilt(), String.valueOf(second), look.view(), true, look.light()).turned(look.pan(), look.zoom());
            if (simulator.getCompanionController().watch(id, a.getId(), other) > 0) m.put("secondCamera", id);
        }
        // And for small views from the wingmen, when the pilot wants them
        if (Boolean.TRUE.equals(body.get("wingViews"))) {
            List<String> views = new ArrayList<>();
            for (Wingman w : f.wing)
                // As the pilot's own camera: a page that only watches, such as the wall, shows this view and does not ask for another
                if (simulator.getCompanionController().watchAsPilot(w.agent.getId(), look.smaller()) > 0)
                    views.add(w.agent.getId());
            m.put("wingCameras", views);
        }
        return m;
    }

    private static boolean surface(Agent a) {
        return a.getMovement() != Movement.AIR;
    }

    /** What the pilot has: a "drone", or a "helicopter" when the scenario made the vehicle one, a "boat" on water, a "vehicle" on the ground. */
    private String craft(Agent a) {
        return a.getMovement() == Movement.WATER ? "boat" : a.getMovement() == Movement.GROUND ? "vehicle" : a.getCraft() != null ? a.getCraft() : "drone";
    }

    /**
     * A boat or a ground vehicle is driven, not flown: it goes the way it points, stays on the surface, is as fast as the
     * ground under it allows (a road, a track, open ground, water) and stops where it can't go. How a vehicle moves is all
     * here and in step and move, so a fuller model of it can take their place later.
     */
    private void drive(Flight f, AgentVirtual a, double[] s, double h, double dt) {
        TerrainMap terrain = simulator.getTerrain();
        Coordinate c = a.getCoordinate();
        double limit = terrain == null ? maxSpeed : Math.min(maxSpeed, terrain.travelSpeed(c, a.getMovement()));
        double along = Math.max(-limit / 2, Math.min(limit, s[0]));
        f.vn = towards(f.vn, along * Math.cos(h), dt);
        f.ve = towards(f.ve, along * Math.sin(h), dt);
        f.vu = 0;
        if (terrain == null) return;
        // Where its front is: a boat stops at the shore, a truck at the water's edge
        double front = a.getMovement() == Movement.WATER ? 4 : 3;
        double speed = Math.hypot(f.vn, f.ve);
        if (speed < 0.01) return;
        Coordinate ahead = new Coordinate(c.getLatitude() + f.vn / speed * front / 111320,
                c.getLongitude() + f.ve / speed * front / (111320 * Math.cos(Math.toRadians(c.getLatitude()))));
        if (terrain.speedAt(ahead, a.getMovement()) <= 0 && terrain.speedAt(c, a.getMovement()) > 0) f.vn = f.ve = 0;
    }

    public synchronized Map<String, Object> giveBack(String token) throws Refused {
        mine(token);
        return Map.of("task", String.valueOf(end("operator")));
    }

    /** Each tick, before the drones move. */
    public synchronized void tick() {
        try {
            step();
        } finally {
            Map<String, String> now = new LinkedHashMap<>();
            if (flight != null) {
                now.put(flight.agent.getId(), "pilot");
                if (flight.jet) lean = Map.of(flight.agent.getId(), flight.bank);
                flight.wing.forEach(w -> now.put(w.agent.getId(), "wingman"));
            }
            roles = now;
            if (flight == null || !flight.jet) lean = Map.of();
        }
    }

    /**
     * For the 3D companion, which draws them differently: read without waiting for a request that is being answered.
     *
     * @return "pilot" for the vehicle being flown, "wingman" for its wingmen, or null
     */
    public String role(String id) {
        return roles.get(id);
    }

    /** @return how far a vehicle leans into its turn, degrees with the right side down, or 0: a jet that somebody flies */
    public double roll(String id) {
        return lean.getOrDefault(id, 0.0);
    }

    private void step() {
        Flight f = flight;
        if (f == null) return;
        State state = simulator.getState();
        if (state.getAgent(f.agent.getId()) != f.agent) flight = null;      // it was removed from the mission
        else if (now() - f.stickAt > GONE_MS) end("page gone");
        else if (f.agent.isTimedOut()) end("contact lost");
        else if (f.agent.getBattery() < LOW_BATTERY) end("low battery");
        if (flight == null) return;
        for (Wingman w : new ArrayList<>(f.wing)) {
            String why = state.getAgent(w.agent.getId()) != w.agent ? "removed" : w.agent.isTimedOut() ? "contact lost" : w.agent.getBattery() < LOW_BATTERY ? "low battery" : null;
            if (why == null) continue;
            f.wing.remove(w);
            release(w, "HFWOFF", why);
        }
        if (state.getTime() >= f.nextPathLog) {
            f.nextPathLog = state.getTime() + PATH_LOG_S;
            LOGGER.info(String.format("%s; HFPATH; Flown by hand (id, lat, lng, height, heading, speed, how far each wingman is from its place); %s; %s; %s; %.1f; %.0f; %.1f; %s;", state.getTime(),
                    f.agent.getId(), f.agent.getCoordinate().getLatitude(), f.agent.getCoordinate().getLongitude(), f.agent.getAltitude(),
                    (f.agent.getHeading() + 360) % 360, Math.hypot(f.vn, f.ve),
                    f.wing.stream().map(w -> w.agent.getId() + "=" + Math.round(w.off)).collect(Collectors.joining(","))));
        }
        if (state.getTime() >= f.nextSwarmLog) {
            f.nextSwarmLog = state.getTime() + SWARM_LOG_S;
            logSwarm("flying");
        }
    }

    /** Counts how long the sticks have been held as they are, up to now. */
    private void hold(Flight f) {
        long now = now(), until = Math.min(now, f.stickAt + STICK_MS);
        for (int i = 0; i < 4; i++) f.held[i] += f.stick[i] * Math.max(0, until - f.heldAt);
        f.heldAt = now;
    }

    /**
     * The sticks on average since the last tick. A tick is long for a finger: with only what is held at its moment, a tap
     * would turn the drone by a whole tick's worth or not at all.
     */
    private double[] held(Flight f) {
        hold(f);
        long time = f.heldAt - f.tickAt;
        double[] s = new double[4];
        for (int i = 0; i < 4; i++) s[i] = time > 0 && time < LATE_MS ? f.held[i] / time : now() - f.stickAt > STICK_MS ? 0 : f.stick[i];
        f.held = new double[4];
        f.tickAt = f.heldAt;
        return s;
    }

    /** Moves the drone if it is the one being flown. */
    public synchronized boolean step(AgentVirtual a) {
        Flight f = flight;
        if (f == null) return false;
        double dt = 1 / simulator.getTickRate();
        if (f.agent != a) {
            Wingman w = wingman(a);
            if (w != null) follow(f, w, dt);
            return w != null;
        }
        double[] s = held(f);
        if (f.jet) return jet(f, a, s, dt);
        double heading = a.getHeading() + s[3] * dt, h = Math.toRadians(heading);
        double push = Math.min(1, maxSpeed / Math.max(maxSpeed, Math.hypot(s[0], s[1])));      // a diagonal is no faster
        f.vn = towards(f.vn, (s[0] * Math.cos(h) - s[1] * Math.sin(h)) * push, dt);
        f.ve = towards(f.ve, (s[0] * Math.sin(h) + s[1] * Math.cos(h)) * push, dt);
        f.vu = towards(f.vu, s[2], dt);
        if (surface(a)) drive(f, a, s, h, dt);
        a.setHeading(heading > 180 ? heading - 360 : heading < -180 ? heading + 360 : heading);
        move(f, dt);
        f.wingHeading = turnTowards(f.wingHeading, a.getHeading(), WING_TURN * dt);
        f.distance += Math.hypot(f.vn, f.ve) * dt;
        return true;
    }

    private void move(Borrowed b, double dt) {
        AgentVirtual a = b.agent;
        double before = a.getAltitude(), height = Math.max(Math.min(minHeight, before), Math.min(Math.max(maxHeight, before), before + b.vu * dt));
        if (height == before) b.vu = 0;
        a.setAltitude(height);
        Coordinate c = a.getCoordinate();
        a.setCoordinate(new Coordinate(c.getLatitude() + b.vn * dt / 111320,
                c.getLongitude() + b.ve * dt / (111320 * Math.cos(Math.toRadians(c.getLatitude())))));
    }

    /** A jet: the forward stick is the throttle, right and turn bank it, and it turns as fast as that bank turns it at its speed. */
    private boolean jet(Flight f, AgentVirtual a, double[] s, double dt) {
        f.speed = Math.max(JET_MIN, Math.min(JET_MAX, f.speed + s[0] / maxSpeed * JET_THROTTLE * dt));
        double lean = Math.max(-1, Math.min(1, s[1] / maxSpeed + s[3] / MAX_TURN)) * JET_BANK;
        f.bank += Math.max(-JET_ROLL * dt, Math.min(JET_ROLL * dt, lean - f.bank));
        double heading = a.getHeading() + Math.toDegrees(9.81 * Math.tan(Math.toRadians(f.bank)) / f.speed) * dt, h = Math.toRadians(heading);
        f.vn = f.speed * Math.cos(h);
        f.ve = f.speed * Math.sin(h);
        double climb = s[2] / MAX_CLIMB * JET_CLIMB;
        f.vu += Math.max(-JET_ACCELERATION * dt, Math.min(JET_ACCELERATION * dt, climb - f.vu));
        a.setHeading(heading > 180 ? heading - 360 : heading < -180 ? heading + 360 : heading);
        double height = Math.max(JET_FLOOR, Math.min(JET_CEILING, a.getAltitude() + f.vu * dt));
        if (height == JET_FLOOR || height == JET_CEILING) f.vu = 0;
        a.setAltitude(height);
        Coordinate c = a.getCoordinate();
        a.setCoordinate(new Coordinate(c.getLatitude() + f.vn * dt / 111320, c.getLongitude() + f.ve * dt / (111320 * Math.cos(Math.toRadians(c.getLatitude())))));
        f.wingHeading = a.getHeading();
        f.distance += f.speed * dt;
        return true;
    }

    /** A wingman flies as the flown drone does, plus what brings it to its place. */
    private void follow(Flight f, Wingman w, double dt) {
        int side = w.place % 2 == 0 ? 1 : -1, row = w.place / 2 + 1;
        double spacing = f.jet ? JET_SPACING : SPACING, top = f.jet ? JET_MAX * 1.15 : maxSpeed * CATCH_UP, quick = f.jet ? JET_ACCELERATION : ACCELERATION;
        double climb = f.jet ? JET_CLIMB : MAX_CLIMB, layer = f.jet ? JET_LAYER : LAYER;
        double right = side * row * spacing, back = "line".equals(f.shape) ? 0 : "ahead".equals(f.shape) ? -(row + 1) * spacing : row * spacing, h = Math.toRadians(f.wingHeading);
        Coordinate lead = f.agent.getCoordinate(), at = w.agent.getCoordinate();
        double cos = Math.cos(Math.toRadians(lead.getLatitude()));
        double n = (lead.getLatitude() - at.getLatitude()) * 111320 - back * Math.cos(h) - right * Math.sin(h);
        double e = (lead.getLongitude() - at.getLongitude()) * 111320 * cos - back * Math.sin(h) + right * Math.cos(h);
        w.off = Math.hypot(n, e);
        // Fast enough to close the gap, but no faster than it can still brake
        double closing = Math.min(top, Math.min(w.off, Math.sqrt(quick * w.off)));
        double vn = f.vn + (w.off > 0 ? n / w.off * closing : 0), ve = f.ve + (w.off > 0 ? e / w.off * closing : 0);
        double slow = Math.min(1, top / Math.max(0.1, Math.hypot(vn, ve)));
        w.vn += Math.max(-quick * dt, Math.min(quick * dt, vn * slow - w.vn));
        w.ve += Math.max(-quick * dt, Math.min(quick * dt, ve * slow - w.ve));
        // Each keeps a height of its own, so that they never meet on the way to their places. Ahead they fly lower than the
        // pilot's drone, where its camera looks
        boolean low = surface(f.agent);
        double height = (low ? ESCORT : f.agent.getAltitude()) + (w.place + 1) * ("ahead".equals(f.shape) && !low ? -layer : layer);
        w.vu += Math.max(-quick * dt, Math.min(quick * dt, Math.max(-climb, Math.min(climb, height - w.agent.getAltitude())) - w.vu));
        if (f.jet) {     // a jet's wingmen go as high as it does
            w.agent.setHeading(turnTowards(w.agent.getHeading(), Math.hypot(w.vn, w.ve) > 1 ? Math.toDegrees(Math.atan2(w.ve, w.vn)) : f.wingHeading, MAX_TURN * dt));
            w.agent.setAltitude(Math.max(JET_FLOOR, Math.min(JET_CEILING, w.agent.getAltitude() + w.vu * dt)));
            Coordinate c = w.agent.getCoordinate();
            w.agent.setCoordinate(new Coordinate(c.getLatitude() + w.vn * dt / 111320, c.getLongitude() + w.ve * dt / (111320 * cos)));
            return;
        }
        double wanted = w.off > spacing && Math.hypot(w.vn, w.ve) > 1 ? Math.toDegrees(Math.atan2(w.ve, w.vn)) : f.wingHeading;
        w.agent.setHeading(turnTowards(w.agent.getHeading(), wanted, MAX_TURN * dt));
        move(w, dt);
    }

    private static double turnTowards(double heading, double wanted, double most) {
        double turn = Math.floorMod(Math.round((wanted - heading) * 1000), 360000L) / 1000.0;
        if (turn > 180) turn -= 360;
        double h = heading + Math.max(-most, Math.min(most, turn));
        return h > 180 ? h - 360 : h < -180 ? h + 360 : h;
    }

    /** The flown drone and its wingmen go back to the swarm. */
    private String end(String reason) {
        Flight f = flight;
        State state = simulator.getState();
        logSwarm("hand-back");
        flight = null;
        for (Wingman w : f.wing) release(w, "HFWOFF", "flight over");
        AgentVirtual a = f.agent;
        double lat = a.getCoordinate().getLatitude(), lng = a.getCoordinate().getLongitude();
        String to = release(f, null, reason);
        LOGGER.info(String.format("%s; HFBACK; Drone handed back (id, reason, task it goes to, simulated seconds, real seconds, metres flown, lat, lng); %s; %s; %s; %.1f; %.1f; %.0f; %s; %s;",
                state.getTime(), a.getId(), reason, to, state.getTime() - f.startedAt, (now() - f.startedMs) / 1000.0, f.distance, lat, lng));
        return to;
    }

    /** A drone goes back to its own task if that is still waiting, otherwise it is free for the next one. */
    private String release(Borrowed b, String code, String reason) {
        State state = simulator.getState();
        AgentVirtual a = b.agent;
        a.setManuallyControlled(false);
        a.setAltitude(b.altitudeBefore);
        Task task = b.taskId == null || a.isTimedOut() || a.getBattery() < LOW_BATTERY ? null : state.getTask(b.taskId);
        if (task != null && !task.getAgents().isEmpty()) task = null;      // someone else is on it
        if (task != null) {
            a.setAllocatedTaskId(task.getId());
            task.addAgent(a);
            Coordinate to = task instanceof PatrolTask p ? p.getNearestPointAbsolute(a) : task.getCoordinate();
            if (task.getType() != Task.TASK_DEEP_SCAN) {      // a deep scan sets its own
                a.setRoute(Collections.singletonList(to));
                a.setTempRoute(Collections.singletonList(to));
            }
            state.getAllocation().put(a.getId(), task.getId());
            state.getTempAllocation().put(a.getId(), task.getId());
            a.resume();
        } else {
            a.stop();
        }
        String to = task == null ? null : task.getId();
        if (code != null) LOGGER.info(String.format("%s; %s; Wingman goes back to the swarm (id, reason, task it goes to); %s; %s; %s;", state.getTime(), code, a.getId(), reason, to));
        return to;
    }

    /** What the others are doing, for the pilot's page and the log. */
    private Map<String, Object> swarm(Flight f) {
        State state = simulator.getState();
        int busy = 0, idle = 0, unattended = 0;
        for (Agent a : state.getAgents()) {
            if (isFlying(a) || a instanceof Hub || a instanceof AgentProgrammed) continue;
            if (a.getTask() == null) idle++;
            else busy++;
        }
        Collection<Task> tasks = state.getTasks();
        synchronized (tasks) {
            for (Task t : tasks) if (t.getAgents().isEmpty()) unattended++;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("busy", busy);
        m.put("idle", idle);
        m.put("tasks", tasks.size());
        m.put("unattended", unattended);
        m.put("completed", state.getCompletedTasks().size() - f.completedBefore);
        m.put("scans", state.getStoredImages().size());
        return m;
    }

    private void logSwarm(String when) {
        Map<String, Object> s = swarm(flight);
        LOGGER.info(String.format("%s; HFSWRM; The other drones during hand flight (when, busy, idle, open tasks, tasks with no drone, completed since take-over, scans to review); %s; %s; %s; %s; %s; %s; %s;",
                simulator.getState().getTime(), when, s.get("busy"), s.get("idle"), s.get("tasks"), s.get("unattended"), s.get("completed"), s.get("scans")));
    }

    private Flight mine(String token) throws Refused {
        if (flight == null || !flight.token.equals(token)) throw new Refused(410, "The drone is back with the swarm");
        return flight;
    }

    private static double towards(double v, double wanted, double dt) {
        return v + Math.max(-ACCELERATION * dt, Math.min(ACCELERATION * dt, wanted - v));
    }

    private static double number(Object o, double otherwise, double min, double max) {
        return o instanceof Number n && !Double.isNaN(n.doubleValue()) ? Math.max(min, Math.min(max, n.doubleValue())) : otherwise;
    }
}

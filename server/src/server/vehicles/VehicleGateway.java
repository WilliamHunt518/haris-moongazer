package server.vehicles;

import server.Simulator;
import server.model.Coordinate;
import server.model.agents.Agent;
import server.model.agents.AgentReal;
import server.model.task.PathTask;

import java.io.File;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.FileHandler;
import java.util.logging.Logger;

/**
 * The vehicle gateway: how real drones (and external simulators) join a HARIS mission.
 *
 * <p>One small platform-neutral protocol over HTTP + JSON (docs/real-vehicles.md). An ADAPTER per platform translates
 * it into the vehicle's own API: the DJI Android app (controller-msdk5/), a MAVLink bridge, or the fake drone
 * (tools/vehicles/fake_drone.py). Each vehicle becomes an {@link AgentReal}, so allocation, tasks, scans, the map,
 * camera feeds and the logs treat it like a simulated drone.
 *
 * <pre>
 *   vehicle adapter                                   HARIS
 *   POST /vehicles            {platform, model, position, video}  ->  {id, token, limits}
 *   POST /vehicles/{id}/telemetry  {position, battery, control, flightState, command status}  (2-5 per second)
 *                                                                   <-  {command}   (the latest; run it if its id is new)
 *   DELETE /vehicles/{id}                                           (leaving)
 * </pre>
 *
 * <p>Safety is built in rather than added later: the scenario must opt in ("realVehicles"), every waypoint is checked
 * against its geofence and altitude limits, HARIS never sends take-off or landing, a vehicle whose pilot has taken
 * over ("control": "pilot") gets no commands, and a silent vehicle loses its task. The adapter holds or returns home
 * on its own if HARIS stops answering (limits.linkLossSeconds / linkLossAction).
 */
public class VehicleGateway {

    public static final int PROTOCOL = 1;
    /** Teleop velocity lasts this long after the operator's last update; the browser refreshes it ~5 times a second. */
    static final long TELEOP_HOLD_MS = 700;
    static final double TELEOP_MAX_CLIMB = 2.0;      // m/s
    static final double TELEOP_MAX_YAW_RATE = 45.0;  // deg/s
    static final double TELEOP_LOOKAHEAD_S = 2.0;    // stop before the fence/altitude limit this far ahead
    private static final int MAX_EVENTS = 40;
    private static final int MAX_TRACK = 300;
    private static final int MAX_WAYPOINTS = 99;
    private static final Logger LOGGER = Logger.getLogger(VehicleGateway.class.getName());

    private final Simulator simulator;
    private final Map<String, Link> links = new ConcurrentHashMap<>();
    private volatile SafetyPolicy policy;
    private GuidedFlight guided;                                  // the one being worked from the remote, or the last one
    java.util.function.LongSupplier now = System::currentTimeMillis;   // replaced in tests

    /** Server-side record of one vehicle's connection. */
    static final class Link {
        final String id;
        String token;                        // a new one each time the vehicle registers
        String board = "";                   // the flight controller's own id, when the adapter knows it
        // The vehicle came back (registered again, or its lost link returned) while saying HARIS has control. HARIS
        // only holds it until the pilot hands it over afresh: a link that returns must not restart a mission by itself.
        boolean needsHandover;
        double handoversSeen = -1;           // the adapter's count of hand-overs when that happened, if it sends one
        final String platform;
        final String name;
        final AgentReal agent;
        volatile long lastSeen = System.currentTimeMillis();
        long lastTelemetryLog = 0;
        Map<String, Object> command;         // the latest command; the vehicle runs it if its id is new to it
        String commandSignature = "";
        int commandSeq = 0;
        String override = null;              // operator: hold | rth, or null to follow the allocation
        String lastAck = "";
        String feedId;
        Map<String, Object> feed;
        // Teleop: the operator's requested velocity, until the browser stops refreshing it (dead-man)
        double[] teleop;                     // vn, ve, vu (m/s), yawRate (deg/s)
        long teleopUntil;
        String teleopNote = "";
        // For the drone screen
        final ArrayDeque<Map<String, Object>> events = new ArrayDeque<>();
        final ArrayDeque<double[]> track = new ArrayDeque<>();   // lat, lng, alt, epoch ms; one point a second
        double speed;                        // m/s, from consecutive positions
        double[] lastFix;                    // lat, lng, epoch ms
        // Battery: see battery(). The clock runs while the drone is in the air and is kept across flights on one pack.
        Coordinate home;                     // where it took off, or where it was first heard
        long flownMs;                        // time in the air on this pack
        long flownAt;                        // when flownMs was last brought up to date; 0 on the ground
        boolean chargeSeen;                  // the drone reports a charge
        double lastCharge = -1;
        final java.util.Set<String> knownTasks = new java.util.HashSet<>();    // tasks that were about while it was last in the air
        // After a hand-over, or after a task is given by name, the drone holds until a person says go ("Fly it", or
        // confirming an allocation): being given a task never makes a drone move by itself
        volatile boolean awaitGo;
        String awaitTask;                    // the task it had when it began to wait
        long clearedAt;                      // when a low battery was last cleared, or a fresh pack reported
        boolean lowReported;                 // its last report still said so
        boolean lowBattery;                  // it has started its own low-battery landing: HARIS leaves it alone
        String fitTask = "";                 // the task last checked against the pack and sent
        long failedCommand = -1;             // the command the drone refused or broke off, and why
        String failedWhy = "";
        String batteryNote = "";             // why a task was not sent
        // Repeating a flown path (FlownPath). While path is set, override is "path"
        FlownPath recording;                 // what the pilot is flying now, if it is being recorded
        long recordingSince;
        double recordingHighest;
        FlownPath path;                      // what HARIS is flying again
        double pathSpeed;
        int pathCommand = -1;                // the id of the command that carries it
        int pathReached;                     // waypoints reached so far, as the adapter counts them
        int offPath;                         // reports in a row that were too far from it
        boolean holdAfterPath;               // it has ended: hold until the pilot takes the drone back
        List<FlownPath.Point> approach = List.of();   // from where it was to the start of the path, the start itself left out
        // When it was armed for the flight it is on, 0 on the ground. Every arming sets a new height zero, and switching the
        // drone on gives it a new GPS fix, so a path is only where the drone really went as long as this stays the same
        long flight;
        String pathNote = "";                // how the last one ended, or why it didn't start
        String lastPath = "";                // the last one it flew, how far along it got, and whether that was all of it
        List<List<Double>> lastFlown = List.of();
        boolean lastFinished;
        long pathNoteAt;                     // when that was said, so that the page says each one once

        Link(String id, String token, String platform, String name, AgentReal agent) {
            this.id = id;
            this.token = token;
            this.platform = platform;
            this.name = name;
            this.agent = agent;
        }
    }

    /** Thrown for a request the gateway refuses; the handler turns it into an HTTP status and message. */
    public static class Refused extends Exception {
        public final int status;

        Refused(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    public VehicleGateway(Simulator simulator) {
        this.simulator = simulator;
    }

    public void resetLogger(FileHandler fileHandler) {
        LOGGER.addHandler(fileHandler);
    }

    /**
     * Height layers: each drone, real or simulated, keeps one flying height for as long as it is in the mission, so
     * that two drones whose paths cross are a few metres apart in height. The lowest free layer goes to the next drone.
     * A drone's height never changes while it flies: it only changes when the limits do, and those are locked in the air.
     * Getting to that height is the adapter's job: the MAVLink adapter goes straight up or down first, then across.
     */
    private final Map<String, Integer> layers = new LinkedHashMap<>();

    public double flyingHeight(String id) {
        SafetyPolicy p = policy;
        if (p == null) return Double.NaN;
        if (p.layerSpacing <= 0) return p.cruiseAltitude;
        synchronized (layers) {
            Integer layer = layers.get(id);
            if (layer == null) {
                // drones that have gone give their layer back
                java.util.Set<String> here = new java.util.HashSet<>();
                for (server.model.agents.Agent a : new ArrayList<>(simulator.getState().getAgents())) here.add(a.getId());
                layers.keySet().retainAll(here);
                layer = 0;
                while (layers.containsValue(layer)) layer++;
                layers.put(id, layer);
            }
            return p.heightFor(layer);
        }
    }

    private void clearLayers() {
        synchronized (layers) { layers.clear(); }
    }

    /** Called when a scenario loads: the old vehicles' agents are gone, so they have to register again. */
    public synchronized void configure(Object realVehiclesJson) {
        links.clear();
        guided = null;
        clearLayers();
        Coordinate centre = simulator.getState().getGameCentre();
        if (centre == null) centre = simulator.getState().getHubLocation();
        policy = SafetyPolicy.fromScenario(realVehiclesJson, centre);
        if (policy != null)
            LOGGER.info(String.format("%s; VCONF; Real vehicles allowed (limits); %s;", time(), tool.GsonUtils.toJson(policy.describe())));
    }

    /**
     * A mission built on the spot (server.vehicles.FieldMission): its fence and limits are set, or changed, while it
     * runs. Refused while a vehicle is in the air. The vehicles are dropped, so that each adapter registers again and
     * gets the new limits; an adapter keeps the limits it registered with.
     */
    public synchronized void configureLive(Map<?, ?> realVehiclesJson) throws Refused {
        String up = airborne();
        if (up != null)
            throw new Refused(409, up + " is in the air. The fence and limits can only change while every drone is on the ground.");
        SafetyPolicy p = realVehiclesJson == null ? null : SafetyPolicy.fromScenario(realVehiclesJson, null);
        if (p != null && !p.hasFence()) throw new Refused(400, "A fence is needed");
        for (Link link : new ArrayList<>(links.values())) {
            if (link.feedId != null) simulator.getFeedController().remove(link.feedId);
            simulator.getAgentController().deleteAgent(link.id, true);
        }
        links.clear();
        guided = null;
        clearLayers();
        policy = p;
        LOGGER.info(String.format("%s; VCONF; Real vehicles %s; %s;", time(), p == null ? "off" : "allowed (limits)",
                p == null ? "" : tool.GsonUtils.toJson(p.describe())));
    }

    /** The name of a vehicle that is flying, or null when all are on the ground (or silent for good). */
    public synchronized String airborne() {
        for (Link l : links.values()) {
            if ("lost".equals(l.agent.getLink())) continue;
            String fs = l.agent.getFlightState();
            if (l.agent.getAltitude() > 1.0 || "flying".equals(fs) || "rth".equals(fs) || "landing".equals(fs)) return l.name;
        }
        return null;
    }

    /** Why this straight leg can't be flown at this height under the current limits, or null. */
    public String refuseLeg(Coordinate from, Coordinate to, double altitude) {
        SafetyPolicy p = policy;
        return p == null ? null : p.checkLeg(from, to, altitude);
    }

    /** Why a task with these points can't be flown under the current limits, or null. */
    public String refuseRoute(List<Coordinate> points) {
        SafetyPolicy p = policy;
        if (p == null) return null;
        Coordinate before = null;
        for (Coordinate c : points) {
            String why = p.checkLeg(before, c, p.cruiseAltitude);
            if (why != null) return why;
            before = c;
        }
        return null;
    }

    public boolean hasVehicles() {
        return !links.isEmpty();
    }

    public boolean isEnabled() {
        return policy != null;
    }

    // ----- Requests -----

    public synchronized Map<String, Object> register(Map<?, ?> body) throws Refused {
        SafetyPolicy p = policy;
        if (p == null)
            throw new Refused(403, simulator.getFieldMission().isActive()
                    ? "The mission has no fence yet: set it on the mission page"
                    : "This mission does not allow real vehicles (scenario key \"realVehicles\")");
        if (!p.hasFence())
            throw new Refused(403, "The mission has no geofence: set realVehicles.geofence, gameCentre or hub");
        if (simulator.getState().isPfmMission())
            throw new Refused(403, "Real vehicles are not supported in PFM missions");
        String key = System.getenv("HARIS_VEHICLE_KEY");
        if (key != null && !key.isBlank() && !key.equals(body.get("key")))
            throw new Refused(403, "Wrong or missing registration key (HARIS_VEHICLE_KEY)");
        Coordinate pos = SafetyPolicy.coord(body.get("position"));
        if (pos == null)
            throw new Refused(400, "position {lat, lng} is required");
        String platform = clean(body.get("platform"), "unknown");
        String model = clean(body.get("model"), platform);
        String name = clean(body.get("name"), model);

        String board = clean(body.get("board"), "");
        Link link = returning(board, name, platform, p);
        boolean back = link != null;
        if (back) {
            // The same drone again (its adapter restarted, or its link dropped and it forgot us): it stays the vehicle it
            // was, with its flying height. A second vehicle for one drone would leave a ghost holding the tasks.
            link.token = UUID.randomUUID().toString();
            link.lastSeen = System.currentTimeMillis();
            link.command = null;
            link.commandSignature = "";
            link.lastAck = "";
            link.teleop = null;
            endPath(link, "the drone's link came back afresh");
            link.agent.setLink("ok");
            link.agent.setMarker("UAV");
            link.agent.setTimedOut(false);
        } else {
            AgentReal agent = simulator.getAgentController().addRealAgent(pos.getLatitude(), pos.getLongitude(),
                    platform, model, p.arrivalRadius, p.maxSpeed);
            link = new Link(agent.getId(), UUID.randomUUID().toString(), platform, name, agent);
            links.put(link.id, link);
            flyingHeight(link.id);   // takes its height layer now, in the order the drones join
        }
        if (!board.isEmpty()) link.board = board;
        if (link.home == null) link.home = pos;
        AgentReal agent = link.agent;
        if (!p.insideFence(pos))
            agent.setVehicleMessage("Started outside the geofence");
        applyTelemetry(link, body);
        if (back) requireHandover(link, body);

        // Real vehicles fly in real time, so the mission does too
        simulator.setTiming(1.0, null);

        if (body.get("video") instanceof Map<?, ?> v && v.get("src") != null) {
            Map<String, Object> feed = new LinkedHashMap<>();
            feed.put("id", "vehicle-" + link.id);
            feed.put("agent", link.id);
            feed.put("label", name + " camera");
            feed.put("kind", v.get("kind"));
            feed.put("src", v.get("src"));
            Map<String, Object> stored = simulator.getFeedController().put(feed);
            if (stored != null) {
                link.feedId = (String) feed.get("id");
                link.feed = stored;
            }
        }
        LOGGER.info(String.format("%s; %s; Vehicle registered%s (id, platform, model, name, lat, lng); %s; %s; %s; %s; %s; %s;",
                time(), back ? "VBACK" : "VREG", back ? " again" : "", link.id, platform, model, name, pos.getLatitude(), pos.getLongitude()));
        note(link, back ? "VBACK" : "VREG", (back ? "Registered again: " : "Registered: ") + model + " (" + platform + ")");

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("protocol", PROTOCOL);
        resp.put("id", link.id);
        resp.put("token", link.token);
        resp.put("telemetryHz", 4);
        resp.put("limits", p.describe());
        return resp;
    }

    /**
     * The vehicle this registration is coming back as, or null for a new one. A board id settles it. Without one, the
     * same name and platform count only when that vehicle has gone quiet, so two live drones of one name stay two.
     */
    private Link returning(String board, String name, String platform, SafetyPolicy p) {
        long now = System.currentTimeMillis();
        for (Link l : links.values()) {
            if (!board.isEmpty() && !l.board.isEmpty()) {
                if (board.equals(l.board)) return l;
            } else if (l.name.equals(name) && l.platform.equals(platform) && (now - l.lastSeen) / 1000.0 > p.staleSeconds) {
                return l;
            }
        }
        return null;
    }

    /** After coming back: if the vehicle says HARIS has control, hold it until the pilot hands it over again. */
    private void requireHandover(Link link, Map<?, ?> body) {
        if (!"haris".equals(link.agent.getControl())) return;
        link.needsHandover = true;
        link.handoversSeen = body.get("handovers") instanceof Number n ? n.doubleValue() : -1;
        link.agent.setManuallyControlled(true);      // the allocator leaves it alone meanwhile
        link.commandSignature = "";
        LOGGER.info(String.format("%s; VHOLD; Vehicle came back, held until handed over again (id); %s;", time(), link.id));
        note(link, "VHOLD", "Came back: holding until the pilot hands over again");
    }

    public synchronized Map<String, Object> telemetry(String id, String token, Map<?, ?> body) throws Refused {
        Link link = authorise(id, token);
        boolean wasLost = "lost".equals(link.agent.getLink());
        link.lastSeen = System.currentTimeMillis();
        if (!"ok".equals(link.agent.getLink())) {
            LOGGER.info(String.format("%s; VLINK; Vehicle link (id, state); %s; ok;", time(), id));
            note(link, "VLINK", "Link ok");
            link.agent.setLink("ok");
            link.agent.setMarker("UAV");
        }
        if (wasLost) link.agent.setTimedOut(false);
        applyTelemetry(link, body);
        if (wasLost) requireHandover(link, body);
        if (body.get("command") instanceof Map<?, ?> c && c.get("id") instanceof Number n && n.longValue() >= 0) {
            String status = clean(c.get("status"), "");
            String key = n.longValue() + "/" + status;
            if (!key.equals(link.lastAck)) {
                link.lastAck = key;
                LOGGER.info(String.format("%s; VACK; Vehicle command status (id, command, status, reason); %s; %s; %s; %s;",
                        time(), id, n.longValue(), status, clean(c.get("reason"), "")));
                boolean teleopAck = link.command != null && "velocity".equals(link.command.get("type"))
                        && link.command.get("id") instanceof Number cid && cid.longValue() == n.longValue();
                if (!teleopAck) note(link, "VACK", "Command " + n.longValue() + " " + status + (c.get("reason") != null && !String.valueOf(c.get("reason")).isBlank() ? ": " + clean(c.get("reason"), "") : ""));
                if (link.path != null && n.longValue() == link.pathCommand) {
                    if ("done".equals(status)) endPath(link, null);
                    else if ("rejected".equals(status) || "failed".equals(status)) endPath(link, clean(c.get("reason"), status));
                }
                link.failedCommand = "rejected".equals(status) || "failed".equals(status) ? n.longValue() : -1;
                link.failedWhy = clean(c.get("reason"), status);
                if ("rejected".equals(status) || "failed".equals(status))
                    link.agent.setVehicleMessage("Vehicle " + status + " command " + n.longValue() + ": " + clean(c.get("reason"), ""));
            }
        }
        if (link.path != null && body.get("command") instanceof Map<?, ?> c && SafetyPolicy.num(c, "id", -1) == link.pathCommand)
            link.pathReached = (int) SafetyPolicy.num(c, "reached", link.pathReached);
        boolean guiding = guided != null && guided.vehicle.equals(id);
        if (guiding) guided.report(link, body);
        updateCommand(link);
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("command", link.command);
        if (guiding && !guided.isOver()) resp.put("guide", guided.forAdapter());
        return resp;
    }

    /** Why the drone refused or broke off the command it has now, or null. */
    static String brokenOff(Link l) {
        return l.command != null && l.command.get("id") instanceof Number id && id.longValue() == l.failedCommand ? l.failedWhy : null;
    }

    /** Operator command for one vehicle: hold, rth (return home), or resume (follow the allocation again). */
    public synchronized void operatorCommand(String id, String type) throws Refused {
        Link link = links.get(id);
        if (link == null) throw new Refused(404, "No such vehicle");
        endPath(link, "stopped from HARIS");
        link.holdAfterPath = false;
        switch (type) {
            case "hold", "rth", "teleop" -> link.override = type;
            case "resume" -> {
                link.override = null;
                link.awaitGo = false;
            }
            default -> throw new Refused(400, "type must be hold, rth, teleop or resume");
        }
        link.teleop = null;
        link.teleopNote = "";
        LOGGER.info(String.format("%s; VOPCMD; Operator vehicle command (id, type); %s; %s;", time(), id, type));
        note(link, "VOPCMD", "Operator: " + switch (type) {
            case "rth" -> "return home";
            case "teleop" -> "teleop on";
            default -> type;
        });
        updateCommand(link);
    }

    /**
     * Operator teleop: fly at this velocity for the next {@link #TELEOP_HOLD_MS} ms. The browser repeats it while a key
     * or the stick is held, so letting go (or closing the page, or losing the network) stops the drone. Only in teleop
     * mode, only while HARIS has control, and clamped to the mission's limits.
     */
    public synchronized Map<String, Object> teleop(String id, Map<?, ?> body) throws Refused {
        Link link = links.get(id);
        if (link == null) throw new Refused(404, "No such vehicle");
        if (!"teleop".equals(link.override)) throw new Refused(409, "Switch the drone to teleop first");
        if ("pilot".equals(link.agent.getControl())) throw new Refused(409, "The pilot has control");
        if (!"ok".equals(link.agent.getLink())) throw new Refused(409, "The drone's link is " + link.agent.getLink());
        double vn = SafetyPolicy.num(body, "vn", 0), ve = SafetyPolicy.num(body, "ve", 0);
        double vu = SafetyPolicy.num(body, "vu", 0), yaw = SafetyPolicy.num(body, "yawRate", 0);
        if (!Double.isFinite(vn + ve + vu + yaw)) throw new Refused(400, "vn, ve, vu and yawRate must be numbers");
        link.teleop = new double[]{vn, ve, vu, yaw};
        link.teleopUntil = System.currentTimeMillis() + TELEOP_HOLD_MS;
        updateCommand(link);
        Map<String, Object> resp = new LinkedHashMap<>();
        double[] v = safeTeleop(link);
        resp.put("applied", Map.of("vn", v[0], "ve", v[1], "vu", v[2], "yawRate", v[3]));
        resp.put("note", link.teleopNote);
        return resp;
    }

    /** The operator's teleop request, limited to the mission's speed, kept inside the fence and altitude band. */
    private double[] safeTeleop(Link link) {
        SafetyPolicy p = policy;
        double[] t = link.teleop;
        if (p == null || t == null || System.currentTimeMillis() > link.teleopUntil) return new double[4];
        double vn = t[0], ve = t[1];
        double h = Math.hypot(vn, ve);
        if (h > p.maxSpeed) { vn *= p.maxSpeed / h; ve *= p.maxSpeed / h; }
        double vu = Math.max(-TELEOP_MAX_CLIMB, Math.min(TELEOP_MAX_CLIMB, t[2]));
        double yaw = Math.max(-TELEOP_MAX_YAW_RATE, Math.min(TELEOP_MAX_YAW_RATE, t[3]));
        String note = "";
        Coordinate pos = link.agent.getCoordinate();
        double lat = pos.getLatitude();
        Coordinate ahead = new Coordinate(lat + vn * TELEOP_LOOKAHEAD_S / 111320.0,
                pos.getLongitude() + ve * TELEOP_LOOKAHEAD_S / (111320.0 * Math.cos(Math.toRadians(lat))));
        if ((vn != 0 || ve != 0) && !p.insideFence(ahead)) { vn = 0; ve = 0; note = "Stopped at the geofence"; }
        double alt = link.agent.getAltitude() + vu * TELEOP_LOOKAHEAD_S;
        if (vu > 0 && alt > p.maxAltitude) { vu = 0; note = "At the altitude limit"; }
        if (vu < 0 && alt < p.minAltitude) { vu = 0; note = "At the minimum altitude"; }
        if (!note.equals(link.teleopNote)) {
            link.teleopNote = note;
            if (!note.isEmpty()) {
                LOGGER.info(String.format("%s; VSAFE; Teleop limited (id, reason); %s; %s;", time(), link.id, note));
                note(link, "VSAFE", "Teleop: " + note);
            }
        }
        return new double[]{step(vn, 0.1), step(ve, 0.1), step(vu, 0.1), step(yaw, 1)};
    }

    private static double step(double v, double q) {
        return Math.round(v / q) * q;
    }

    /** Everything the drone screen shows about one vehicle. */
    public synchronized Map<String, Object> detail(String id) throws Refused {
        Link l = links.get(id);
        if (l == null) throw new Refused(404, "No such vehicle");
        Map<String, Object> m = describe(l);
        Coordinate c = l.agent.getCoordinate();
        Map<String, Object> pos = new LinkedHashMap<>();
        pos.put("lat", c.getLatitude());
        pos.put("lng", c.getLongitude());
        pos.put("alt", l.agent.getAltitude());
        m.put("position", pos);
        m.put("heading", l.agent.getHeading());
        m.put("battery", l.agent.getBattery());
        m.put("speed", Math.round(l.speed * 10) / 10.0);
        m.put("taskId", l.agent.getTask() == null ? null : l.agent.getAllocatedTaskId());
        m.put("feed", l.feed);
        Map<String, Object> tele = new LinkedHashMap<>();
        tele.put("active", "teleop".equals(l.override));
        tele.put("flying", l.teleop != null && System.currentTimeMillis() <= l.teleopUntil);
        tele.put("note", l.teleopNote);
        tele.put("maxSpeed", policy == null ? 0 : policy.maxSpeed);
        tele.put("maxClimb", TELEOP_MAX_CLIMB);
        tele.put("maxYawRate", TELEOP_MAX_YAW_RATE);
        m.put("teleop", tele);
        List<double[]> tr = new ArrayList<>(l.track);
        List<List<Double>> track = new ArrayList<>();
        for (double[] t : tr) track.add(List.of(t[0], t[1], t[2]));
        m.put("track", track);
        m.put("events", new ArrayList<>(l.events));
        m.put("limits", limits());
        return m;
    }

    private void note(Link link, String code, String text) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("time", Math.round(time() * 10) / 10.0);
        e.put("at", System.currentTimeMillis());
        e.put("code", code);
        e.put("text", text);
        link.events.addLast(e);
        while (link.events.size() > MAX_EVENTS) link.events.removeFirst();
    }

    public synchronized void leave(String id, String token) throws Refused {
        Link link = authorise(id, token);
        links.remove(id);
        synchronized (layers) { layers.remove(id); }
        if (link.feedId != null) simulator.getFeedController().remove(link.feedId);
        simulator.getAgentController().deleteAgent(id, true);
        LOGGER.info(String.format("%s; VBYE; Vehicle left (id); %s;", time(), id));
    }

    /** Vehicles and their link state, without tokens. */
    public List<Map<String, Object>> list() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Link l : links.values()) out.add(describe(l));
        return out;
    }

    private Map<String, Object> describe(Link l) {
        {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", l.id);
            m.put("name", l.name);
            m.put("platform", l.platform);
            m.put("model", l.agent.getModel());
            m.put("link", l.agent.getLink());
            m.put("control", l.agent.getControl());
            m.put("needsHandover", l.needsHandover);
            m.put("awaitingGo", l.awaitGo && l.agent.getAllocatedTaskId() != null && !(l.agent.getTask() instanceof PathTask));
            SafetyPolicy p = policy;
            if (p != null) m.put("battery", battery(l, p));
            m.put("flyingHeight", policy == null ? null : flyingHeight(l.id));
            m.put("flightState", l.agent.getFlightState());
            m.put("secondsSinceTelemetry", (System.currentTimeMillis() - l.lastSeen) / 1000.0);
            m.put("override", l.override);
            m.put("path", describePath(l));
            m.put("command", l.command);
            m.put("message", l.agent.getVehicleMessage());
            return m;
        }
    }

    public Map<String, Object> limits() {
        SafetyPolicy p = policy;
        return p == null ? null : p.describe();
    }

    // ----- Repeating a flown path -----

    static final double START_WITHIN = 3;                              // metres across: the pilot brings it this close to the start
    static final double LEVEL = 0.7;                                   // metres: closer to the start's height than this counts as at it
    static final double ENDS_APART = 2;                                // metres: a path that ends this far from its start isn't a loop
    static final double STRAY = 4;                                     // metres off the path at which HARIS stops it
    static final double PATH_ARRIVAL = 1.0;                            // metres: tighter than for a task, to cut corners less
    static final double SLOWEST = 0.5;

    private Link linkOr404(String id) throws Refused {
        Link l = links.get(id);
        if (l == null) throw new Refused(404, "No such vehicle");
        return l;
    }

    /** Starts recording what the pilot flies. May be pressed on the ground: it begins once the drone is high enough. */
    synchronized void record(String id) throws Refused {
        Link l = linkOr404(id);
        if (l.recording != null) throw new Refused(409, "It is being recorded already");
        if (!"ok".equals(l.agent.getLink())) throw new Refused(409, "The drone's link is " + l.agent.getLink());
        if ("haris".equals(l.agent.getControl())) throw new Refused(409, "HARIS has control. A path is recorded while you fly");
        l.recording = new FlownPath();
        l.recording.drone = l.name;
        l.recordingSince = clock();
        l.recordingHighest = l.agent.getAltitude();
        l.pathNote = "";
        note(l, "VPATH", "Recording the path you fly");
    }

    /** Ends the recording and returns it, trimmed. */
    synchronized FlownPath stopRecording(String id) throws Refused {
        Link l = linkOr404(id);
        FlownPath f = l.recording;
        if (f == null) throw new Refused(409, "Nothing is being recorded");
        l.recording = null;
        f.finish();
        LOGGER.info(String.format("%s; VPATH; Path recorded (id, points, waypoints, metres); %s; %s; %s; %.0f;", time(), id, f.points.size(), f.waypoints().size(), f.length()));
        if (f.waypoints().size() < 2 || f.length() < FlownPath.SHORTEST) {
            // kept on the page until the next recording: the person is looking at the drone, not at the screen
            l.pathNote = l.recordingHighest < FlownPath.FLOOR
                    ? String.format("Nothing kept: it never read higher than %.1f m, and recording needs %.1f m", l.recordingHighest, FlownPath.FLOOR)
                    : String.format("Nothing kept: it moved less than %.0f m while it was above %.1f m", FlownPath.SHORTEST, FlownPath.FLOOR);
            l.pathNoteAt = System.currentTimeMillis();
            note(l, "VPATH", l.pathNote);
            throw new Refused(409, l.pathNote);
        }
        l.pathNote = String.format("Path kept, %.0f m%s", f.length(), f.open() > ENDS_APART
                ? String.format(". It ends %.0f m from where it starts", f.open()) : "");
        String problem = pathProblem(f);
        if (problem != null) l.pathNote += ". HARIS won't fly it: " + problem;
        l.pathNoteAt = System.currentTimeMillis();
        note(l, "VPATH", l.pathNote);
        return f;
    }

    /** Why HARIS may not fly where the drone is now, for a path being recorded; null if it may. */
    String outside(Link l) {
        SafetyPolicy p = policy;
        return p == null || l.agent.getAltitude() < FlownPath.FLOOR ? null : p.checkLeg(null, l.agent.getCoordinate(), Math.max(l.agent.getAltitude(), p.minAltitude));
    }

    String pathProblem(FlownPath f) {
        return f.problem(policy);
    }

    /** Whether the path is from before this drone's present flight, so that its heights and its place may be out. */
    boolean fromEarlierFlight(String id, FlownPath f) {
        Link l = links.get(id);
        return f.flight == 0 || l == null || f.flight != l.flight;
    }

    /** Why this drone can't start on this path now, or null. */
    /** Why this drone can't do the task it has at the moment, or null. The route itself is checked as it is sent. */
    synchronized String refuseTask(String id) {
        Link l = links.get(id);
        if (l == null || policy == null) return "the drone isn't in the mission";
        if (!"ok".equals(l.agent.getLink())) return "the drone's link is " + l.agent.getLink();
        return l.lowBattery ? "its battery is low" : null;
    }

    synchronized String refusePath(String id, FlownPath f, double speed) {
        Link l = links.get(id);
        SafetyPolicy p = policy;
        if (l == null || p == null) return "the drone isn't in the mission";
        String why = f.problem(p);
        if (why != null) return why;
        if (l.path != null) return "it is flying a path already";
        if (!"ok".equals(l.agent.getLink())) return "the drone's link is " + l.agent.getLink();
        if (l.lowBattery) return "its battery is low";
        FlownPath.Point start = f.waypoints().get(0);
        double away = l.agent.getCoordinate().getDistance(start.at());
        if (away > START_WITHIN)
            return String.format("fly it to the start of the path first: %.0f m to the %s", away, compass(l.agent.getCoordinate(), start.at()));
        FlownPath.Point before = here(l);
        for (FlownPath.Point x : approach(l, start)) {
            why = p.checkLeg(before.at(), x.at(), Math.max(x.alt(), p.minAltitude));
            if (why != null) return "the way to its start is " + why;
            before = x;
        }
        double[] pack = simulator.getFieldMission().pack(l.name);
        if (pack != null && battery(l, p).get("left") instanceof Double left) {
            double needs = pathSeconds(f, speed) + lengthOf(l, start) / speed * BATTERY_MARGIN;
            if (left < needs) return String.format("the path needs about %.0f s with the landing, and the pack has about %.0f s left", needs, left);
        }
        if (!"haris".equals(l.agent.getControl()) || l.needsHandover) return "hand it over to HARIS first";
        return null;
    }

    /** Seconds to fly the path and land where it ends, with a quarter added. */
    static double pathSeconds(FlownPath f, double speed) {
        List<FlownPath.Point> w = f.waypoints();
        return w.isEmpty() ? 0 : (f.length() / speed + w.get(w.size() - 1).alt() / DESCENT_MS) * BATTERY_MARGIN;
    }

    private static FlownPath.Point here(Link l) {
        Coordinate c = l.agent.getCoordinate();
        return new FlownPath.Point(0, c.getLatitude(), c.getLongitude(), l.agent.getAltitude());
    }

    /**
     * The points between the drone and the start of a path. The pilot brings it over the start and need not match the height:
     * it goes straight up first if the start is higher, or across at its own height and then down if the start is lower.
     */
    private static List<FlownPath.Point> approach(Link l, FlownPath.Point start) {
        FlownPath.Point at = here(l);
        double up = start.alt() - at.alt();
        if (Math.abs(up) <= LEVEL) return List.of();
        return List.of(up > 0 ? new FlownPath.Point(0, at.lat(), at.lng(), start.alt()) : new FlownPath.Point(0, start.lat(), start.lng(), at.alt()));
    }

    private static double lengthOf(Link l, FlownPath.Point start) {
        double m = 0;
        FlownPath.Point before = here(l);
        for (FlownPath.Point x : approach(l, start)) {
            m += FlownPath.metres(before, x);
            before = x;
        }
        return m + FlownPath.metres(before, start);
    }

    private static String compass(Coordinate from, Coordinate to) {
        double north = to.getLatitude() - from.getLatitude();
        double east = (to.getLongitude() - from.getLongitude()) * Math.cos(Math.toRadians(from.getLatitude()));
        String[] names = {"north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west"};
        return names[(int) Math.round((Math.toDegrees(Math.atan2(east, north)) + 360) % 360 / 45) % 8];
    }

    /** Flies a path once, from its start, and then holds. */
    synchronized void flyPath(String id, FlownPath f, double speed) throws Refused {
        Link l = linkOr404(id);
        if (policy == null || !(speed >= SLOWEST && speed <= policy.maxSpeed))
            throw new Refused(400, String.format("The speed must be from %.1f to %.1f m/s", SLOWEST, policy == null ? SLOWEST : policy.maxSpeed));
        String why = refusePath(id, f, speed);
        if (why != null) {
            // Kept, logged and spoken: the person is looking at the drone, not at the screen
            if (l.path == null && l.recording == null) {
                l.pathNote = "Not started: " + why;
                l.pathNoteAt = System.currentTimeMillis();
            }
            LOGGER.info(String.format("%s; VPATH; Path not started (id, path, why); %s; %s; %s;", time(), id, f.id, why));
            note(l, "VPATH", "Path not started: " + why);
            throw new Refused(409, "Not started: " + why);
        }
        l.approach = approach(l, f.waypoints().get(0));
        l.path = f;
        l.pathSpeed = speed;
        l.pathReached = l.offPath = 0;
        l.pathNote = "";
        l.pathCommand = -1;
        l.holdAfterPath = false;
        l.teleop = null;
        l.override = "path";
        LOGGER.info(String.format("%s; VPATH; Repeating a flown path (id, path, waypoints, metres, speed, from an earlier flight); %s; %s; %s; %.0f; %s; %s;",
                time(), id, f.id, f.waypoints().size(), f.length(), speed, fromEarlierFlight(id, f)));
        note(l, "VPATH", String.format("Repeating a flown path: %.0f m at %.1f m/s", f.length(), speed));
        updateCommand(l);
    }

    /** The path is over: flown (why is null) or cut short. It is never taken up again by itself; the drone holds. */
    private void endPath(Link l, String why) {
        if (l.path == null) return;
        List<FlownPath.Point> w = l.path.waypoints();
        l.lastPath = l.path.id;
        l.lastFinished = why == null;
        l.lastFlown = passed(l, l.lastFinished);
        l.path = null;
        l.approach = List.of();
        l.pathCommand = -1;
        boolean pilot = "pilot".equals(l.agent.getControl()) || l.lowBattery;
        // Where it ends is said, because a path that doesn't come back to its start looks as if it had been cut short
        double apart = FlownPath.metres(w.get(w.size() - 1), w.get(0));
        l.pathNote = why != null ? "Path stopped: " + why : "Path finished. It is holding where your path ended"
                + (apart > ENDS_APART ? String.format(", %.0f m from its start", apart) : "");
        l.pathNoteAt = System.currentTimeMillis();
        l.override = pilot ? null : "hold";
        l.holdAfterPath = !pilot;
        LOGGER.info(String.format("%s; VPATH; Path ended (id, why); %s; %s;", time(), l.id, why == null ? "flown" : why));
        note(l, "VPATH", l.pathNote);
    }

    /** The points of its path that the drone has passed, for the map. */
    private static List<List<Double>> passed(Link l, boolean all) {
        List<FlownPath.Point> w = l.path.waypoints();
        int n = all ? w.size() : Math.max(0, Math.min(w.size(), l.pathReached - l.approach.size()));
        return w.subList(0, n).stream().map(p -> List.of(p.lat(), p.lng())).toList();
    }

    private Map<String, Object> describePath(Link l) {
        Map<String, Object> m = new LinkedHashMap<>();
        FlownPath r = l.recording, f = l.path;
        if (r != null) {
            m.put("recording", true);
            m.put("recordedSeconds", r.points.isEmpty() ? 0 : Math.round(r.points.get(r.points.size() - 1).t() - r.points.get(0).t()));
            m.put("recordedMetres", r.points.isEmpty() ? 0 : Math.round(r.length()));
            m.put("gaps", Math.round(r.gaps()[0]));
            m.put("height", l.agent.getAltitude());
        }
        if (f != null) {
            m.put("flying", f.id);
            m.put("earlier", !FieldMission.PLOTTED.equals(f.source) && (f.flight == 0 || f.flight != l.flight));
            m.put("reached", Math.max(0, l.pathReached - l.approach.size()));
            m.put("flown", passed(l, false));
            Coordinate at = l.agent.getCoordinate();
            m.put("at", List.of(round(at.getLatitude()), round(at.getLongitude())));
            m.put("toStart", l.pathReached <= l.approach.size());
            m.put("of", f.waypoints().size());
        }
        m.put("note", l.pathNote.isEmpty() ? null : l.pathNote);
        m.put("noteAt", l.pathNoteAt);
        if (f == null && !l.lastPath.isEmpty()) {
            m.put("last", l.lastPath);
            m.put("flown", l.lastFlown);
            m.put("finished", l.lastFinished);
        }
        return m;
    }

    /** Each report: adds to a recording, and stops a repeat that has left its path. */
    private void followPath(Link l, Coordinate pos, Double alt, Map<?, ?> body) {
        if (alt == null) return;
        double old = Math.max(0, SafetyPolicy.num(body, "positionAge", 0));
        if (l.recording != null && "pilot".equals(l.agent.getControl())) {
            l.recordingHighest = Math.max(l.recordingHighest, alt);
            if (l.recording.points.isEmpty()) l.recording.flight = l.flight;     // kept from here: it may be stopped after the landing
            l.recording.add((clock() - l.recordingSince) / 1000.0 - old, pos.getLatitude(), pos.getLongitude(), alt);
        }
        if (l.path != null) {
            FlownPath.Point at = new FlownPath.Point(0, pos.getLatitude(), pos.getLongitude(), alt);
            double off = l.path.offPath(at);
            if (off > STRAY && !l.approach.isEmpty()) {
                List<FlownPath.Point> way = new ArrayList<>(l.approach);
                way.add(l.path.waypoints().get(0));
                off = Math.min(off, FlownPath.offLine(at, way));
            }
            l.offPath = off > STRAY ? l.offPath + 1 : 0;
            if (l.offPath >= 2) endPath(l, String.format("it was more than %.0f m from the path", STRAY));
        }
    }

    // ----- A flight worked from a switch on the remote (GuidedFlight) -----

    long clock() { return now.getAsLong(); }

    void guidedSaid(String id, String text) {
        Link l = links.get(id);
        LOGGER.info(String.format("%s; VGUIDE; Said to the pilot (id, words); %s; %s;", time(), id, text));
        if (l != null) note(l, "VGUIDE", "Said: " + text);
    }

    /**
     * Starts one: finding the switch (learn), recording a path (path is null; from is where, if that is known) and then
     * flying it, or flying a path there is. Whoever starts it is at the laptop; the rest is done from the remote.
     */
    synchronized void startGuided(String id, File switches, boolean learn, FlownPath path, GuidedFlight.Job job, Coordinate from, double speed,
                                  java.util.function.Consumer<FlownPath> kept, Runnable flown) throws Refused {
        Link l = linkOr404(id);
        if (policy == null) throw new Refused(409, "Set the fence first");
        if (guided != null && !guided.isOver()) throw new Refused(409, "One is going on already, with " + guided.name + ". Press Stop first");
        if (!"ok".equals(l.agent.getLink())) throw new Refused(409, "The drone's link is " + l.agent.getLink());
        if (!learn) {
            if (GuidedFlight.readSwitch(switches, l.name) == null) throw new Refused(409, "HARIS doesn't know the switch on this remote yet. Press Find the switch first");
            if (!(speed >= SLOWEST && speed <= policy.maxSpeed))
                throw new Refused(400, String.format("The speed must be from %.1f to %.1f m/s", SLOWEST, policy.maxSpeed));
            if ("haris".equals(l.agent.getControl())) throw new Refused(409, "HARIS has the drone. Take it back first");
            if (l.recording != null) throw new Refused(409, "It is being recorded already");
            String why = path == null ? null : path.problem(policy);
            if (why != null) throw new Refused(409, "Not started: " + why);
        }
        guided = new GuidedFlight(this, id, l.name, switches, learn, path, job, from, speed, kept, flown,
                guided == null ? 0 : guided.asked(), guided == null ? 0 : guided.lastLine());
        LOGGER.info(String.format("%s; VGUIDE; Guided flight started (id, what); %s; %s;", time(), id, learn ? "find the switch" : job != null && job.task() != null ? job.task().getId() : path == null ? "record" : path.id));
        note(l, "VGUIDE", "Guided flight started");
    }

    /** Stopped on the laptop. If HARIS is flying the path, the drone holds, and the switch or the mode switch takes it back. */
    /** The person's answer to one step of checking the switch (GuidedFlight.confirm). */
    synchronized void checkSwitch(String position, boolean right) throws Refused {
        if (guided == null) throw new Refused(409, "There is no switch to check at the moment");
        guided.confirm(position, right);
    }

    synchronized void stopGuided() throws Refused {
        if (guided == null || guided.isOver()) return;
        Link l = links.get(guided.vehicle);
        guided.end("Stopped on the laptop");
        if (l == null) return;
        if (l.path != null || guided.ordinary() && "haris".equals(l.agent.getControl())) operatorCommand(l.id, "hold");
        l.recording = null;
        LOGGER.info(String.format("%s; VGUIDE; Guided flight stopped on the laptop (id); %s;", time(), l.id));
    }

    synchronized Map<String, Object> describeGuided() {
        return guided == null || !links.containsKey(guided.vehicle) ? null : guided.describe();
    }

    /** The name a vehicle goes by, or null. */
    synchronized String nameOf(String id) {
        Link l = links.get(id);
        return l == null ? null : l.name;
    }

    // ----- Battery -----

    static final double CLIMB_MS = 1.5, DESCENT_MS = 1.0;   // assumed rates, on the slow side
    static final double BATTERY_MARGIN = 1.25;              // an estimate is only that: ask for a quarter more

    private static boolean inAir(String flightState) {
        return "flying".equals(flightState) || "returning".equals(flightState) || "rth".equals(flightState) || "landing".equals(flightState);
    }

    /**
     * How the drone's pack stands against what it has been asked to do.
     * <ul>
     *   <li>{@code left}: seconds of flying before it lands itself. The smaller of two guesses: the flight time the person
     *       gave for a full pack less the time flown on this one, and that flight time scaled by the charge the drone
     *       reports above its landing charge. Null when nobody has given a flight time.</li>
     *   <li>{@code needs}: seconds to fly the route it has now and get back to where it took off and down, at the
     *       mission's speed, with a quarter added. Null with no task.</li>
     *   <li>{@code fits}: left >= needs, when both are known.</li>
     * </ul>
     */
    private Map<String, Object> battery(Link l, SafetyPolicy p) {
        Map<String, Object> m = new LinkedHashMap<>();
        double[] pack = simulator.getFieldMission().pack(l.name);
        double charge = l.agent.getBattery();
        m.put("charge", l.chargeSeen ? Math.round(charge * 100) / 100.0 : null);
        m.put("flown", Math.round(l.flownMs / 1000.0));
        m.put("low", l.lowBattery);
        Double left = null;
        if (pack != null) {
            m.put("flightSeconds", pack[0]);
            m.put("landsAt", pack[1]);
            left = pack[0] - l.flownMs / 1000.0;
            if (l.chargeSeen) left = Math.min(left, pack[0] * (charge - pack[1]) / (1 - pack[1]));
            left = l.lowBattery ? 0 : (double) Math.round(Math.max(0, left));
        }
        m.put("left", left);
        // Before the drone's own landing: within ten points of the charge it lands at, or under 20 s by the clock
        double landsAt = pack != null ? pack[1] : FieldMission.DEFAULT_LANDS_AT;
        boolean soon = !l.lowBattery && inAir(l.agent.getFlightState())
                && ((l.chargeSeen && charge <= landsAt + LOW_SOON) || (left != null && left <= LOW_SOON_S));
        m.put("soon", soon);
        if (soon) m.put("soonAt", Math.round(landsAt * 100));
        Double needs = null;
        List<Coordinate> route;
        synchronized (l.agent.getRoute()) {
            route = new ArrayList<>(l.agent.getRoute());
        }
        if (l.agent.getTask() != null && !(l.agent.getTask() instanceof PathTask) && !route.isEmpty()) {
            double height = flyingHeight(l.id), metres = 0;
            Coordinate at = l.agent.getCoordinate();
            for (Coordinate c : route) {
                metres += at.getDistance(c);
                at = c;
            }
            metres += at.getDistance(l.home == null ? l.agent.getCoordinate() : l.home);
            needs = (double) Math.round((metres / p.maxSpeed + Math.abs(height - l.agent.getAltitude()) / CLIMB_MS + height / DESCENT_MS) * BATTERY_MARGIN);
        }
        m.put("needs", needs);
        m.put("task", needs == null ? null : l.agent.getAllocatedTaskId());
        m.put("fits", left == null || needs == null ? null : left >= needs);
        m.put("note", l.batteryNote.isEmpty() ? null : l.batteryNote);
        return m;
    }

    /**
     * Takes the vehicle's task away so that another drone can have it. The proposal on the operator's screen is cleared
     * of it too: when no drone is free the allocator leaves the old proposal standing, and confirming that would give
     * the task straight back.
     */
    private void release(Link link) {
        simulator.getAllocator().moveToDroppedAllocation(link.id);
        simulator.getState().getTempAllocation().remove(link.id);
        link.agent.setAllocatedTaskId(null);
    }

    /** The drone says it has started its own low-battery landing. HARIS shows it, frees its tasks and sends nothing more. */
    private void lowBattery(Link link) {
        link.lowBattery = true;
        endPath(link, "low battery");
        link.override = null;
        link.teleop = null;
        link.command = null;
        link.commandSignature = "low battery";
        release(link);
        link.agent.setManuallyControlled(true);      // the allocator passes it over
        link.agent.setTakesTasks(false);
        LOGGER.info(String.format("%s; VBATT; Low battery, vehicle is landing by itself (id); %s;", time(), link.id));
        note(link, "VBATT", "Low battery: landing by itself. HARIS has let go of it");
    }

    static final double LOW_SOON = 0.10, LOW_SOON_S = 20;

    /** After a pack change nothing from the flight before starts again unasked: its own task is freed, and old open tasks are set aside. */
    private void leaveOldTasks(Link link) {
        release(link);
        simulator.getFieldMission().setAside(link.knownTasks, link.name);
        link.knownTasks.clear();
    }

    private void backFromLow(Link link) {
        link.lowBattery = false;
        link.clearedAt = System.currentTimeMillis();
        leaveOldTasks(link);
        link.agent.setManuallyControlled("pilot".equals(link.agent.getControl()) || link.needsHandover);
        link.commandSignature = "";
        LOGGER.info(String.format("%s; VBATT; No longer reported low (id); %s;", time(), link.id));
        note(link, "VBATT", "The drone no longer reports a low battery");
    }

    private void freshPack(Link link) {
        link.flownMs = 0;
        link.fitTask = "";
        link.batteryNote = "";
        link.clearedAt = System.currentTimeMillis();
        leaveOldTasks(link);
        if (link.lowBattery) {
            link.lowBattery = false;
            link.agent.setManuallyControlled("pilot".equals(link.agent.getControl()) || link.needsHandover);
            link.commandSignature = "";
        }
        LOGGER.info(String.format("%s; VBATT; Fresh pack (id); %s;", time(), link.id));
        note(link, "VBATT", "Fresh pack");
    }

    /** The person says a fresh pack has been fitted to the drone of this name. Refused while it is in the air. */
    public synchronized void newPack(String name) throws Refused {
        for (Link l : links.values()) {
            if (!l.name.equals(name)) continue;
            if (inAir(l.agent.getFlightState())) throw new Refused(409, name + " is in the air");
            freshPack(l);
        }
    }

    // ----- An allocation that just missed a hand-over -----

    // The operator hands a drone over and allocates at once. HARIS hears of the hand-over with the drone's next report,
    // up to a second later, and until then the allocator passes the drone over as its pilot's. If the hand-over arrives
    // within this long of a confirmed allocation, and the drone has nothing to do while a task has nobody, the
    // allocation is run once more.
    static final long LATE_HANDOVER_MS = 5000;
    private volatile long allocationConfirmedAt;
    private volatile String lateHandover;            // the vehicle to allocate again for, on the next tick

    /** Called by the allocator when an allocation is confirmed. */
    public void allocationConfirmed() {
        allocationConfirmedAt = System.currentTimeMillis();
        // Confirm Allocation is the operator saying go, for the drones whose task it changed. One that waits with a task
        // given earlier goes on waiting: confirming something for another drone must not start it
        for (Link l : links.values())
            if (l.awaitGo && !java.util.Objects.equals(l.agent.getAllocatedTaskId(), l.awaitTask)) l.awaitGo = false;
    }

    /** The drone has a task that a person gave it by name: it holds until they say go. */
    public void holdUntilGo(String id) {
        Link l = links.get(id);
        if (l != null) {
            await(l);
            l.commandSignature = "";
        }
    }

    private void await(Link link) {
        link.awaitGo = true;
        link.awaitTask = link.agent.getAllocatedTaskId();
    }

    private void handedOver(Link link) {
        await(link);
        // not for an allocation from before a low-battery landing or a pack change: that would be a surprise
        if (System.currentTimeMillis() - allocationConfirmedAt <= LATE_HANDOVER_MS && allocationConfirmedAt >= link.clearedAt) lateHandover = link.id;
    }

    /**
     * Runs outside the gateway's lock, after tick(): allocating takes the allocator's and the state's locks, which the
     * request handlers take before the gateway's.
     */
    public void allocateForLateHandover() {
        String id = lateHandover;
        if (id == null) return;
        lateHandover = null;
        Link link = links.get(id);
        if (link == null || link.agent.getTask() != null || link.agent.isManuallyControlled()) return;
        boolean waiting = false;
        for (server.model.task.Task t : new ArrayList<>(simulator.getState().getTasks()))
            if (t.getAgents().isEmpty()) waiting = true;
        if (!waiting) return;
        LOGGER.info(String.format("%s; VLATE; Hand-over arrived just after an allocation: allocating again (id); %s;", time(), id));
        synchronized (this) { note(link, "VLATE", "Handed over just after an allocation: allocating again"); }
        simulator.getAllocator().runAutoAllocation();
        simulator.getAllocator().confirmAllocation(simulator.getState().getTempAllocation());
        await(link);                         // that confirm was from before the hand-over: the task is kept, and waits for go
    }

    // ----- Every sim tick -----

    /** Marks silent vehicles stale or lost, and keeps each vehicle's command in step with its allocation. */
    public synchronized void tick() {
        SafetyPolicy p = policy;
        if (p == null || links.isEmpty()) return;
        long now = System.currentTimeMillis();
        for (Link link : links.values()) {
            double silent = (now - link.lastSeen) / 1000.0;
            String state = silent > p.lostSeconds ? "lost" : silent > p.staleSeconds ? "stale" : "ok";
            if (!state.equals(link.agent.getLink())) {
                link.agent.setLink(state);
                link.agent.setMarker("lost".equals(state) ? "UAVTimedOut" : "UAV");
                LOGGER.info(String.format("%s; VLINK; Vehicle link (id, state); %s; %s;", time(), link.id, state));
                note(link, "VLINK", "Link " + state);
                if (!"ok".equals(state)) link.teleop = null;
                // A lost vehicle drops its task so the operator or allocator can give it to another drone
                if ("lost".equals(state)) {
                    endPath(link, "the link was lost");
                    link.agent.setTimedOut(true);
                    release(link);
                }
            }
            if ("ok".equals(state)) updateCommand(link);
        }
        if (guided != null && links.containsKey(guided.vehicle)) guided.listen();
    }

    // ----- Internals -----

    private Link authorise(String id, String token) throws Refused {
        Link link = id == null ? null : links.get(id);
        if (link == null) throw new Refused(404, "Unknown vehicle; register again");
        if (token == null || !link.token.equals(token)) throw new Refused(403, "Wrong token");
        return link;
    }

    private void applyTelemetry(Link link, Map<?, ?> body) {
        Coordinate pos = SafetyPolicy.coord(body.get("position"));
        if (pos == null) return;
        Double alt = body.get("position") instanceof Map<?, ?> m && m.get("alt") instanceof Number a ? a.doubleValue() : null;
        Double heading = body.get("heading") instanceof Number h ? h.doubleValue() : null;
        Double battery = body.get("battery") instanceof Number b ? b.doubleValue() : null;
        link.agent.applyTelemetry(pos.getLatitude(), pos.getLongitude(), alt, heading, battery);

        String control = "pilot".equals(body.get("control")) ? "pilot" : "haris";
        if (link.needsHandover && ("pilot".equals(control)
                || (link.handoversSeen >= 0 && body.get("handovers") instanceof Number n && n.doubleValue() > link.handoversSeen))) {
            // the pilot had it, or the adapter counted a fresh hand-over that fell between two reports
            link.needsHandover = false;
            link.agent.setManuallyControlled("pilot".equals(control));
            link.commandSignature = "";
            LOGGER.info(String.format("%s; VHOLD; Vehicle handed over again, or back with its pilot (id, control); %s; %s;", time(), link.id, control));
            if ("haris".equals(control)) handedOver(link);
        }
        if (!control.equals(link.agent.getControl())) {
            link.agent.setControl(control);
            link.agent.setManuallyControlled("pilot".equals(control));
            LOGGER.info(String.format("%s; VCTRL; Vehicle control (id, control); %s; %s;", time(), link.id, control));
            note(link, "VCTRL", "pilot".equals(control) ? "Pilot took control" : "HARIS has control");
            link.teleop = null;
            if ("pilot".equals(control)) {
                endPath(link, "you took over");
                if (link.holdAfterPath) link.override = null;      // the hold after a path ends with it
                link.holdAfterPath = false;
            }
            if ("haris".equals(control)) {
                link.commandSignature = "";   // send the current mission again from here
                if (!link.needsHandover) handedOver(link);
            }
        }
        if (battery != null) {
            // a much fuller pack on the ground is a fresh one
            if (link.chargeSeen && !inAir(link.agent.getFlightState()) && battery >= link.lastCharge + 0.3) freshPack(link);
            link.chargeSeen = true;
            link.lastCharge = battery;
        }
        String fs = clean(body.get("flightState"), link.agent.getFlightState());
        long clock = System.currentTimeMillis();
        if ("landed".equals(fs)) link.flight = 0;                // disarmed
        else if (link.flight == 0) link.flight = clock;
        followPath(link, pos, alt, body);
        if (inAir(fs)) {
            if (link.flownAt == 0 && !inAir(link.agent.getFlightState())) link.home = pos;   // it has just taken off from here
            if (link.flownAt != 0) link.flownMs += Math.min(clock - link.flownAt, 5000);     // a silent gap isn't counted twice over
            link.flownAt = clock;
        } else {
            link.flownAt = 0;
        }
        boolean saysLow = Boolean.TRUE.equals(body.get("lowBattery"));
        if (saysLow && !link.lowBattery) lowBattery(link);
        // The adapter drops its report once the drone has been switched off and on; a restarted adapter has none.
        // On the ground that ends HARIS's refusal too. The time flown on the pack is only reset by a jump in the
        // charge or by the Fresh pack button.
        else if (!saysLow && link.lowBattery && link.lowReported && !inAir(link.agent.getFlightState())) backFromLow(link);
        link.lowReported = saysLow;
        if (inAir(link.agent.getFlightState()))
            for (server.model.task.Task t : new ArrayList<>(simulator.getState().getTasks())) link.knownTasks.add(t.getId());
        // A task handed to a drone that is landing on low battery would sit there and be flown at the next hand-over
        String given = link.agent.getAllocatedTaskId();
        if (link.lowBattery && (given != null || simulator.getState().getTempAllocation().containsKey(link.id))) {
            if (given != null) {
                LOGGER.info(String.format("%s; VBATT; Task not kept, low battery (id, task); %s; %s;", time(), link.id, given));
                note(link, "VBATT", given + " was not kept: the drone is down on low battery");
            }
            release(link);
        }
        if (link.lowBattery) link.agent.setManuallyControlled(true);
        // its pilot has it, in the air or on the ground: it can be given a task, which waits for the hand-over and for go
        link.agent.setTakesTasks(link.agent.isManuallyControlled() && !link.lowBattery);
        if (!fs.equals(link.agent.getFlightState())) {
            link.agent.setFlightState(fs);
            LOGGER.info(String.format("%s; VFLT; Vehicle flight state (id, state); %s; %s;", time(), link.id, fs));
            note(link, "VFLT", "Flight: " + fs);
        }
        if (body.get("message") instanceof String msg && !msg.isBlank())
            link.agent.setVehicleMessage(clean(msg, ""));

        long now = System.currentTimeMillis();
        if (link.lastFix != null && now - (long) link.lastFix[2] >= 200) {
            double dt = (now - link.lastFix[2]) / 1000.0;
            double d = pos.getDistance(new Coordinate(link.lastFix[0], link.lastFix[1]));
            link.speed = dt > 3 ? 0 : 0.6 * link.speed + 0.4 * (d / dt);
            link.lastFix = new double[]{pos.getLatitude(), pos.getLongitude(), now};
        } else if (link.lastFix == null) {
            link.lastFix = new double[]{pos.getLatitude(), pos.getLongitude(), now};
        }
        if (now - link.lastTelemetryLog >= 1000) {
            link.lastTelemetryLog = now;
            link.track.addLast(new double[]{pos.getLatitude(), pos.getLongitude(), alt == null ? 0 : alt, now});
            while (link.track.size() > MAX_TRACK) link.track.removeFirst();
            LOGGER.info(String.format("%s; VTEL; Vehicle telemetry (id, lat, lng, alt, heading, battery, control, flightState); %s; %s; %s; %s; %s; %s; %s; %s;",
                    time(), link.id, pos.getLatitude(), pos.getLongitude(), alt, heading, battery, control, fs));
        }
    }

    /** Works out what the vehicle should be doing and, if that changed, issues it as a new command. */
    private void updateCommand(Link link) {
        SafetyPolicy p = policy;
        if (p == null || "pilot".equals(link.agent.getControl()) || link.lowBattery) return;

        Map<String, Object> cmd = new LinkedHashMap<>();
        String sig;
        if (link.needsHandover) {
            cmd.put("type", "hold");
            sig = "hold";
        } else if ("teleop".equals(link.override)) {
            double[] v = safeTeleop(link);
            if (v[0] == 0 && v[1] == 0 && v[2] == 0 && v[3] == 0) {
                cmd.put("type", "hold");
                sig = "hold";
            } else {
                cmd.put("type", "velocity");
                cmd.put("vn", v[0]);
                cmd.put("ve", v[1]);
                cmd.put("vu", v[2]);
                cmd.put("yawRate", v[3]);
                cmd.put("ttl", 1.0);
                sig = "vel:" + v[0] + ":" + v[1] + ":" + v[2] + ":" + v[3];
            }
        } else if (link.path != null) {
            List<Map<String, Object>> wps = new ArrayList<>();
            List<FlownPath.Point> all = new ArrayList<>(link.approach);
            all.addAll(link.path.waypoints());
            for (FlownPath.Point x : all) {
                Map<String, Object> w = new LinkedHashMap<>();
                w.put("lat", round(x.lat()));
                w.put("lng", round(x.lng()));
                w.put("alt", Math.round(x.alt() * 10) / 10.0);
                wps.add(w);
            }
            cmd.put("type", "mission");
            cmd.put("waypoints", wps);
            cmd.put("speed", link.pathSpeed);
            cmd.put("onComplete", "hold");
            cmd.put("asFlown", true);            // straight from point to point, heights included: that is where it flew
            cmd.put("arrivalRadius", PATH_ARRIVAL);
            sig = "path:" + link.path.id + ":" + System.identityHashCode(link.path);
        } else if (link.override != null) {
            cmd.put("type", link.override);
            sig = link.override;
        } else if (link.agent.getTask() instanceof PathTask) {
            cmd.put("type", "hold");             // a path is started by a person, never by being given to a drone
            sig = "hold";
        } else {
            List<Map<String, Object>> wps = new ArrayList<>();
            String reason = null;
            List<Coordinate> route;
            synchronized (link.agent.getRoute()) {
                route = new ArrayList<>(link.agent.getRoute());
            }
            double height = flyingHeight(link.id);
            String taskId = link.agent.getAllocatedTaskId();
            if (link.awaitGo) route = new ArrayList<>();         // it has a task, and holds until a person says go
            if (link.agent.getTask() != null && taskId != null && !taskId.equals(link.fitTask) && !route.isEmpty()) {
                // A new task: is there enough left in the pack to do it and come back?
                Map<String, Object> b = battery(link, p);
                if (Boolean.FALSE.equals(b.get("fits"))) {
                    link.batteryNote = String.format("%s was not sent: it needs about %.0f s there and back, and the pack has about %.0f s left",
                            taskId, (Double) b.get("needs"), (Double) b.get("left"));
                    LOGGER.info(String.format("%s; VBATT; Task refused, not enough battery (id, task, needs, left); %s; %s; %.0f; %.0f;",
                            time(), link.id, taskId, (Double) b.get("needs"), (Double) b.get("left")));
                    note(link, "VBATT", link.batteryNote);
                    release(link);                               // another drone can take it
                    route = new ArrayList<>();
                } else {
                    link.fitTask = taskId;
                    link.batteryNote = "";
                }
            }
            if (link.agent.getTask() != null && !link.agent.isTimedOut()) {
                Coordinate before = link.agent.getCoordinate();
                for (Coordinate c : route) {
                    if (wps.size() >= MAX_WAYPOINTS) break;
                    reason = p.checkLeg(before, c, height);
                    if (reason != null) break;   // stop the mission before the first unsafe point
                    before = c;
                    Map<String, Object> w = new LinkedHashMap<>();
                    w.put("lat", round(c.getLatitude()));
                    w.put("lng", round(c.getLongitude()));
                    w.put("alt", height);
                    wps.add(w);
                }
            }
            if (reason != null) {
                String msg = "Mission cut short: next waypoint is " + reason;
                if (!msg.equals(link.agent.getVehicleMessage())) {
                    link.agent.setVehicleMessage(msg);
                    LOGGER.info(String.format("%s; VSAFE; Waypoint refused (id, reason, waypointsKept); %s; %s; %s;", time(), link.id, reason, wps.size()));
                    note(link, "VSAFE", msg);
                }
            }
            if (wps.isEmpty()) {
                cmd.put("type", "hold");
                sig = "hold";
            } else {
                cmd.put("type", "mission");
                cmd.put("waypoints", wps);
                cmd.put("speed", p.maxSpeed);
                cmd.put("onComplete", "hold");
                cmd.put("taskId", link.agent.getAllocatedTaskId());
                sig = "mission:" + wps.get(wps.size() - 1) + ":" + wps.size() + ":" + link.agent.getAllocatedTaskId();
            }
        }
        if (sig.equals(link.commandSignature)) return;
        link.commandSignature = sig;
        cmd.put("id", ++link.commandSeq);
        if (link.path != null) link.pathCommand = link.commandSeq;
        Map<String, Object> ordered = new LinkedHashMap<>();
        ordered.put("id", cmd.remove("id"));
        ordered.putAll(cmd);
        link.command = ordered;
        LOGGER.info(String.format("%s; VCMD; Vehicle command (id, command, type, waypoints); %s; %s; %s; %s;", time(), link.id,
                link.commandSeq, ordered.get("type"), ordered.get("waypoints") instanceof List<?> l ? l.size() : 0));
        if (!"velocity".equals(ordered.get("type")))   // teleop changes are too frequent for the event list
            note(link, "VCMD", "Command " + link.commandSeq + ": " + ordered.get("type")
                    + (ordered.get("waypoints") instanceof List<?> l ? " (" + l.size() + (l.size() == 1 ? " waypoint)" : " waypoints)") : ""));
    }

    private static double round(double d) {
        return Math.round(d * 1e7) / 1e7;
    }

    private static String clean(Object o, String def) {
        if (o == null) return def;
        String s = String.valueOf(o).replaceAll("[;\\r\\n]", " ").strip();
        if (s.isEmpty()) return def;
        return s.length() > 80 ? s.substring(0, 80) : s;
    }

    private double time() {
        return simulator.getState().getTime();
    }

    /** For the sim loop: the agent is a gateway vehicle that may take a task right now. */
    public static boolean canTakeTask(Agent a) {
        return a instanceof AgentReal r && "ok".equals(r.getLink()) && "haris".equals(r.getControl()) && !r.isTimedOut();
    }
}

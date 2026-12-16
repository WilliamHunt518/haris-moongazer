package server.vehicles;

import server.Simulator;
import server.model.Coordinate;
import server.model.agents.Agent;
import server.model.agents.AgentReal;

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
    private static final int MAX_WAYPOINTS = 99;
    private static final Logger LOGGER = Logger.getLogger(VehicleGateway.class.getName());

    private final Simulator simulator;
    private final Map<String, Link> links = new ConcurrentHashMap<>();
    private volatile SafetyPolicy policy;

    /** Server-side record of one vehicle's connection. */
    static final class Link {
        final String id;
        final String token;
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

    /** Called when a scenario loads: the old vehicles' agents are gone, so they have to register again. */
    public synchronized void configure(Object realVehiclesJson) {
        links.clear();
        Coordinate centre = simulator.getState().getGameCentre();
        if (centre == null) centre = simulator.getState().getHubLocation();
        policy = SafetyPolicy.fromScenario(realVehiclesJson, centre);
        if (policy != null)
            LOGGER.info(String.format("%s; VCONF; Real vehicles allowed (limits); %s;", time(), tool.GsonUtils.toJson(policy.describe())));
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
            throw new Refused(403, "This mission does not allow real vehicles (scenario key \"realVehicles\")");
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

        AgentReal agent = simulator.getAgentController().addRealAgent(pos.getLatitude(), pos.getLongitude(),
                platform, model, p.arrivalRadius, p.maxSpeed);
        Link link = new Link(agent.getId(), UUID.randomUUID().toString(), platform, name, agent);
        links.put(link.id, link);
        if (!p.insideFence(pos))
            agent.setVehicleMessage("Started outside the geofence");
        applyTelemetry(link, body);

        // Real vehicles fly in real time, so the mission does too
        simulator.setTiming(1.0, null);

        if (body.get("video") instanceof Map<?, ?> v && v.get("src") != null) {
            Map<String, Object> feed = new LinkedHashMap<>();
            feed.put("id", "vehicle-" + link.id);
            feed.put("agent", link.id);
            feed.put("label", name + " camera");
            feed.put("kind", v.get("kind"));
            feed.put("src", v.get("src"));
            if (simulator.getFeedController().put(feed) != null) link.feedId = (String) feed.get("id");
        }
        LOGGER.info(String.format("%s; VREG; Vehicle registered (id, platform, model, name, lat, lng); %s; %s; %s; %s; %s; %s;",
                time(), link.id, platform, model, name, pos.getLatitude(), pos.getLongitude()));

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("protocol", PROTOCOL);
        resp.put("id", link.id);
        resp.put("token", link.token);
        resp.put("telemetryHz", 4);
        resp.put("limits", p.describe());
        return resp;
    }

    public synchronized Map<String, Object> telemetry(String id, String token, Map<?, ?> body) throws Refused {
        Link link = authorise(id, token);
        boolean wasLost = "lost".equals(link.agent.getLink());
        link.lastSeen = System.currentTimeMillis();
        if (!"ok".equals(link.agent.getLink())) {
            LOGGER.info(String.format("%s; VLINK; Vehicle link (id, state); %s; ok;", time(), id));
            link.agent.setLink("ok");
            link.agent.setMarker("UAV");
        }
        if (wasLost) link.agent.setTimedOut(false);
        applyTelemetry(link, body);
        if (body.get("command") instanceof Map<?, ?> c && c.get("id") instanceof Number n && n.longValue() >= 0) {
            String status = clean(c.get("status"), "");
            String key = n.longValue() + "/" + status;
            if (!key.equals(link.lastAck)) {
                link.lastAck = key;
                LOGGER.info(String.format("%s; VACK; Vehicle command status (id, command, status, reason); %s; %s; %s; %s;",
                        time(), id, n.longValue(), status, clean(c.get("reason"), "")));
                if ("rejected".equals(status) || "failed".equals(status))
                    link.agent.setVehicleMessage("Vehicle " + status + " command " + n.longValue() + ": " + clean(c.get("reason"), ""));
            }
        }
        updateCommand(link);
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("command", link.command);
        return resp;
    }

    /** Operator command for one vehicle: hold, rth (return home), or resume (follow the allocation again). */
    public synchronized void operatorCommand(String id, String type) throws Refused {
        Link link = links.get(id);
        if (link == null) throw new Refused(404, "No such vehicle");
        switch (type) {
            case "hold", "rth" -> link.override = type;
            case "resume" -> link.override = null;
            default -> throw new Refused(400, "type must be hold, rth or resume");
        }
        LOGGER.info(String.format("%s; VOPCMD; Operator vehicle command (id, type); %s; %s;", time(), id, type));
        updateCommand(link);
    }

    public synchronized void leave(String id, String token) throws Refused {
        Link link = authorise(id, token);
        links.remove(id);
        if (link.feedId != null) simulator.getFeedController().remove(link.feedId);
        simulator.getAgentController().deleteAgent(id, true);
        LOGGER.info(String.format("%s; VBYE; Vehicle left (id); %s;", time(), id));
    }

    /** Vehicles and their link state, without tokens. */
    public List<Map<String, Object>> list() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Link l : links.values()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", l.id);
            m.put("name", l.name);
            m.put("platform", l.platform);
            m.put("model", l.agent.getModel());
            m.put("link", l.agent.getLink());
            m.put("control", l.agent.getControl());
            m.put("flightState", l.agent.getFlightState());
            m.put("secondsSinceTelemetry", (System.currentTimeMillis() - l.lastSeen) / 1000.0);
            m.put("override", l.override);
            m.put("command", l.command);
            m.put("message", l.agent.getVehicleMessage());
            out.add(m);
        }
        return out;
    }

    public Map<String, Object> limits() {
        SafetyPolicy p = policy;
        return p == null ? null : p.describe();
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
                // A lost vehicle drops its task so the operator or allocator can give it to another drone
                if ("lost".equals(state)) link.agent.setTimedOut(true);
            }
            if ("ok".equals(state)) updateCommand(link);
        }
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
        if (!control.equals(link.agent.getControl())) {
            link.agent.setControl(control);
            link.agent.setManuallyControlled("pilot".equals(control));
            LOGGER.info(String.format("%s; VCTRL; Vehicle control (id, control); %s; %s;", time(), link.id, control));
            if ("haris".equals(control)) link.commandSignature = "";   // send the current mission again from here
        }
        String fs = clean(body.get("flightState"), link.agent.getFlightState());
        if (!fs.equals(link.agent.getFlightState())) {
            link.agent.setFlightState(fs);
            LOGGER.info(String.format("%s; VFLT; Vehicle flight state (id, state); %s; %s;", time(), link.id, fs));
        }
        if (body.get("message") instanceof String msg && !msg.isBlank())
            link.agent.setVehicleMessage(clean(msg, ""));

        long now = System.currentTimeMillis();
        if (now - link.lastTelemetryLog >= 1000) {
            link.lastTelemetryLog = now;
            LOGGER.info(String.format("%s; VTEL; Vehicle telemetry (id, lat, lng, alt, heading, battery, control, flightState); %s; %s; %s; %s; %s; %s; %s; %s;",
                    time(), link.id, pos.getLatitude(), pos.getLongitude(), alt, heading, battery, control, fs));
        }
    }

    /** Works out what the vehicle should be doing and, if that changed, issues it as a new command. */
    private void updateCommand(Link link) {
        SafetyPolicy p = policy;
        if (p == null || "pilot".equals(link.agent.getControl())) return;

        Map<String, Object> cmd = new LinkedHashMap<>();
        String sig;
        if (link.override != null) {
            cmd.put("type", link.override);
            sig = link.override;
        } else {
            List<Map<String, Object>> wps = new ArrayList<>();
            String reason = null;
            List<Coordinate> route;
            synchronized (link.agent.getRoute()) {
                route = new ArrayList<>(link.agent.getRoute());
            }
            if (link.agent.getTask() != null && !link.agent.isTimedOut()) {
                for (Coordinate c : route) {
                    if (wps.size() >= MAX_WAYPOINTS) break;
                    reason = p.check(c, p.cruiseAltitude);
                    if (reason != null) break;   // stop the mission before the first unsafe point
                    Map<String, Object> w = new LinkedHashMap<>();
                    w.put("lat", round(c.getLatitude()));
                    w.put("lng", round(c.getLongitude()));
                    w.put("alt", p.cruiseAltitude);
                    wps.add(w);
                }
            }
            if (reason != null) {
                String msg = "Mission cut short: next waypoint is " + reason;
                if (!msg.equals(link.agent.getVehicleMessage())) {
                    link.agent.setVehicleMessage(msg);
                    LOGGER.info(String.format("%s; VSAFE; Waypoint refused (id, reason, waypointsKept); %s; %s; %s;", time(), link.id, reason, wps.size()));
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
        Map<String, Object> ordered = new LinkedHashMap<>();
        ordered.put("id", cmd.remove("id"));
        ordered.putAll(cmd);
        link.command = ordered;
        LOGGER.info(String.format("%s; VCMD; Vehicle command (id, command, type, waypoints); %s; %s; %s; %s;", time(), link.id,
                link.commandSeq, ordered.get("type"), ordered.get("waypoints") instanceof List<?> l ? l.size() : 0));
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

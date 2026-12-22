package server.vehicles;

import server.Simulator;
import server.model.Coordinate;
import server.model.agents.Agent;
import server.model.task.PatrolTask;
import server.model.task.RegionTask;
import server.model.task.Task;
import tool.GsonUtils;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

/**
 * A mission built on the spot, with no scenario file: "I'm here, I want to connect my drones and build a mission now".
 * It is the sandbox, plus a hub that can be placed and moved, and a fence and limits that are set on the page
 * (sandbox.html?field=1, web/app/field.js). See docs/real-vehicles.md, "A mission from where you are".
 *
 * <p>The safety rules are the gateway's, unchanged. What this adds is the order: no real vehicle can join before a
 * fence and a flying height have been set by a person, there are no defaults for those, and they can't change while a
 * vehicle is in the air.
 *
 * <p>The mission is saved after every change to {@code local-data/missions/last.json} on this computer, which git
 * ignores, because it holds where the person is.
 */
public class FieldMission {

    static final double MIN_RADIUS = 5, MAX_RADIUS = 2000;
    static final double MIN_HEIGHT = 2;
    private static final Logger LOGGER = Logger.getLogger(FieldMission.class.getName());

    private final Simulator simulator;
    private File folder = defaultFolder();
    private volatile boolean active;
    private volatile Map<String, Object> limits;      // as the person set them; null until they have
    private String savedSignature = "";
    private final CanopyHeights canopy = new CanopyHeights();

    public FieldMission(Simulator simulator) {
        this.simulator = simulator;
    }

    /** local-data sits next to server/ in a checkout; HARIS_LOCAL_DATA moves it. */
    private static File defaultFolder() {
        String env = System.getenv("HARIS_LOCAL_DATA");
        File base = env != null && !env.isBlank() ? new File(env)
                : new File(new File("..", "tools").isDirectory() ? "../local-data" : "local-data");
        return new File(base, "missions");
    }

    void setFolder(File folder) {
        this.folder = folder;
    }

    public boolean isActive() {
        return active;
    }

    /** Called when the server resets or a scenario loads. Takes no lock: the reset holds the simulator's. */
    public void clear() {
        active = false;
        limits = null;
        savedSignature = "";
    }

    /** An empty mission in real time, with real vehicles refused until {@link #setLimits}. Not while one is in the air. */
    public synchronized void start() throws VehicleGateway.Refused {
        String up = simulator.getVehicleGateway().airborne();
        if (up != null) throw new VehicleGateway.Refused(409, up + " is in the air. Land every drone before starting a new mission.");
        simulator.reset();
        simulator.startSandboxMode();
        simulator.setTiming(1.0, null);
        simulator.getState().setGameId("Mission from here");
        active = true;
        LOGGER.info(String.format("%s; FLDST; Mission from here started;", time()));
    }

    /** Places the hub, or moves it. The hub is a marker for the base: drones return to where they took off. */
    public synchronized void setHub(Map<?, ?> body) throws VehicleGateway.Refused {
        requireActive();
        Coordinate c = SafetyPolicy.coord(body);
        if (c == null || Math.abs(c.getLatitude()) > 90 || Math.abs(c.getLongitude()) > 180)
            throw new VehicleGateway.Refused(400, "lat and lng are needed");
        Object hub = simulator.getState().getHub();
        if (hub instanceof Agent a && simulator.getState().getAgents().contains(a)) {
            a.setCoordinate(c);
        } else {
            simulator.getAgentController().addHubAgent(c.getLatitude(), c.getLongitude());
        }
        simulator.getState().setHubLocation(c);
        if (simulator.getState().getGameCentre() == null) simulator.getState().setGameCentre(c);
        LOGGER.info(String.format("%s; FLDHUB; Hub placed (lat, lng); %s; %s;", time(), c.getLatitude(), c.getLongitude()));
        save();
    }

    /**
     * The fence, the heights and the speed. Everything a person must decide has to be in the body: there is no default
     * fence and no default flying height. Refused while a vehicle is in the air.
     */
    public synchronized void setLimits(Map<?, ?> body) throws VehicleGateway.Refused {
        requireActive();
        Map<String, Object> clean = cleanLimits(body);
        simulator.getVehicleGateway().configureLive(clean);
        limits = clean;
        save();
    }

    static Map<String, Object> cleanLimits(Map<?, ?> body) throws VehicleGateway.Refused {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> fence = new LinkedHashMap<>();
        if (!(body.get("geofence") instanceof Map<?, ?> f)) throw new VehicleGateway.Refused(400, "Set the fence first");
        List<Map<String, Double>> polygon = points(f.get("polygon"));
        Coordinate centre = SafetyPolicy.coord(f.get("centre"));
        if (polygon.size() >= 3) {
            fence.put("polygon", polygon);
        } else if (centre != null) {
            double r = SafetyPolicy.num(f, "radius", 0);
            if (r < MIN_RADIUS || r > MAX_RADIUS)
                throw new VehicleGateway.Refused(400, String.format("The fence radius must be from %.0f to %.0f m", MIN_RADIUS, MAX_RADIUS));
            fence.put("centre", point(centre));
            fence.put("radius", r);
        } else {
            throw new VehicleGateway.Refused(400, "The fence needs a centre and a radius, or a shape of three or more points");
        }
        out.put("geofence", fence);

        double top = SafetyPolicy.num(body, "maxAltitude", Double.NaN);
        double cruise = SafetyPolicy.num(body, "cruiseAltitude", Double.NaN);
        double speed = SafetyPolicy.num(body, "maxSpeed", Double.NaN);
        if (Double.isNaN(cruise)) throw new VehicleGateway.Refused(400, "Choose the flying height");
        if (Double.isNaN(top)) throw new VehicleGateway.Refused(400, "Choose the greatest height");
        if (Double.isNaN(speed)) throw new VehicleGateway.Refused(400, "Choose the speed");
        if (top < MIN_HEIGHT + 1 || top > SafetyPolicy.HARD_MAX_ALTITUDE)
            throw new VehicleGateway.Refused(400, String.format("The greatest height must be from %.0f to %.0f m", MIN_HEIGHT + 1, SafetyPolicy.HARD_MAX_ALTITUDE));
        if (cruise < MIN_HEIGHT || cruise > top)
            throw new VehicleGateway.Refused(400, String.format("The flying height must be from %.0f m up to the greatest height", MIN_HEIGHT));
        if (speed < 0.5 || speed > SafetyPolicy.HARD_MAX_SPEED)
            throw new VehicleGateway.Refused(400, String.format("The speed must be from 0.5 to %.0f m/s", SafetyPolicy.HARD_MAX_SPEED));
        out.put("maxAltitude", top);
        out.put("minAltitude", MIN_HEIGHT);
        out.put("cruiseAltitude", cruise);
        out.put("maxSpeed", speed);
        out.put("arrivalRadius", 3.0);
        out.put("linkLossAction", "hold");

        List<Map<String, Object>> areas = new ArrayList<>();
        if (body.get("keepOut") instanceof List<?> list) {
            if (list.size() > SafetyPolicy.MAX_KEEP_OUT)
                throw new VehicleGateway.Refused(400, "At most " + SafetyPolicy.MAX_KEEP_OUT + " no-fly areas");
            for (Object o : list) {
                if (!(o instanceof Map<?, ?> a)) continue;
                Map<String, Object> area = new LinkedHashMap<>();
                area.put("label", a.get("label") instanceof String s ? s : "no-fly area");
                if (a.get("source") instanceof String s) area.put("source", s);
                if (a.get("height") instanceof Number h && h.doubleValue() > 0 && h.doubleValue() < 200) area.put("height", h.doubleValue());
                List<Map<String, Double>> shape = points(a.get("polygon"));
                Coordinate at = SafetyPolicy.coord(a.get("centre"));
                double r = SafetyPolicy.num(a, "radius", 0);
                if (shape.size() >= 3) area.put("polygon", shape);
                else if (at != null && r >= 0.5 && r <= MAX_RADIUS) {
                    area.put("centre", point(at));
                    area.put("radius", r);
                } else throw new VehicleGateway.Refused(400, "A no-fly area needs a centre and a radius, or a shape");
                areas.add(area);
            }
        }
        out.put("keepOut", areas);
        return out;
    }

    private static Map<String, Double> point(Coordinate c) {
        Map<String, Double> m = new LinkedHashMap<>();
        m.put("lat", c.getLatitude());
        m.put("lng", c.getLongitude());
        return m;
    }

    private static List<Map<String, Double>> points(Object o) {
        List<Map<String, Double>> out = new ArrayList<>();
        if (o instanceof List<?> list)
            for (Object p : list) {
                Coordinate c = SafetyPolicy.coord(p);
                if (c != null) out.add(point(c));
            }
        return out;
    }

    /**
     * Why a new task can't be added, or null. In a mission from here every task has to be flyable: inside the fence,
     * and neither in nor across a no-fly area. Other missions are left as they were.
     */
    public synchronized String refuseTask(List<Coordinate> route) {
        if (!active) return null;
        if (limits == null) return "Set the fence first.";
        String why = simulator.getVehicleGateway().refuseRoute(route);
        return why == null ? null : "That task would be " + why + ".";
    }

    /**
     * A first guess at the trees round a point, from the public canopy height map: everything at least {@code above}
     * metres tall, as no-fly areas for the page to show. Nothing is put in force. Not synchronized: it waits on the
     * network.
     */
    public Map<String, Object> guessTrees(Map<?, ?> body) throws VehicleGateway.Refused {
        requireActive();
        Coordinate c = SafetyPolicy.coord(body.get("centre"));
        double reach = SafetyPolicy.num(body, "reach", Double.NaN), above = SafetyPolicy.num(body, "above", Double.NaN);
        if (c == null || !(reach >= MIN_RADIUS && reach <= 500) || !(above >= 2 && above <= 120))
            throw new VehicleGateway.Refused(400, "centre, reach (5 to 500 m) and above (2 to 120 m) are needed");
        try {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("areas", canopy.guess(c.getLatitude(), c.getLongitude(), reach, above));
            m.put("source", CanopyHeights.SOURCE);
            return m;
        } catch (IOException | RuntimeException e) {
            throw new VehicleGateway.Refused(502, "Couldn't read tree heights: " + e.getMessage());
        }
    }

    public synchronized Map<String, Object> view() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("active", active);
        if (!active) return m;
        Coordinate hub = hubIfPlaced();
        m.put("hub", hub == null ? null : point(hub));
        m.put("limits", limits);
        m.put("airborne", simulator.getVehicleGateway().airborne());
        m.put("saved", describeSaved());
        save();
        return m;
    }

    private Coordinate hubIfPlaced() {
        Object hub = simulator.getState().getHub();
        return hub instanceof Agent a && simulator.getState().getAgents().contains(a) ? a.getCoordinate() : null;
    }

    // ----- Saved on this computer only -----

    private File file() {
        return new File(folder, "last.json");
    }

    private Map<String, Object> snapshot() {
        Map<String, Object> m = new LinkedHashMap<>();
        Coordinate hub = hubIfPlaced();
        if (hub != null) m.put("hub", point(hub));
        if (limits != null) m.put("limits", limits);
        List<Map<String, Object>> tasks = new ArrayList<>();
        for (Task t : new ArrayList<>(simulator.getState().getTasks())) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("type", t.getType());
            if (t instanceof RegionTask r) x.put("corners", coords(r.getCorners()));
            else if (t instanceof PatrolTask p) x.put("path", coords(p.getPoints()));
            else if (t.getType() == Task.TASK_WAYPOINT || t.getType() == Task.TASK_MONITOR) x.putAll(point(t.getCoordinate()));
            else continue;
            tasks.add(x);
        }
        m.put("tasks", tasks);
        return m;
    }

    private static List<Map<String, Double>> coords(List<Coordinate> list) {
        List<Map<String, Double>> out = new ArrayList<>();
        for (Coordinate c : list) out.add(point(c));
        return out;
    }

    /** Writes the mission down if it has changed. An empty mission never replaces a saved one. */
    private void save() {
        Map<String, Object> now = snapshot();
        if (now.get("hub") == null && now.get("limits") == null) return;
        String signature = GsonUtils.toJson(now);
        if (signature.equals(savedSignature)) return;
        now.put("savedAt", System.currentTimeMillis());
        try {
            Files.createDirectories(folder.toPath());
            File tmp = new File(folder, "last.json.tmp");
            Files.writeString(tmp.toPath(), GsonUtils.toJson(now), StandardCharsets.UTF_8);
            Files.move(tmp.toPath(), file().toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            savedSignature = signature;
        } catch (IOException e) {
            LOGGER.warning("Could not save the mission to " + file() + ": " + e.getMessage());
        }
    }

    private Map<?, ?> readSaved() {
        try {
            if (file().isFile() && GsonUtils.fromJson(Files.readString(file().toPath(), StandardCharsets.UTF_8)) instanceof Map<?, ?> m)
                return m;
        } catch (IOException | RuntimeException e) {
            LOGGER.warning("Could not read " + file() + ": " + e.getMessage());
        }
        return null;
    }

    /** What the saved mission holds, for the page to offer it, without its positions. Null when this mission is it. */
    private Map<String, Object> describeSaved() {
        if (hubIfPlaced() != null || limits != null) return null;
        Map<?, ?> s = readSaved();
        if (s == null) return null;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("savedAt", s.get("savedAt"));
        m.put("tasks", s.get("tasks") instanceof List<?> l ? l.size() : 0);
        m.put("fence", s.get("limits") != null);
        return m;
    }

    /** Puts the saved mission back: hub, fence and limits, and the tasks that still fit. Returns how many tasks didn't. */
    public synchronized int restore() throws VehicleGateway.Refused {
        requireActive();
        Map<?, ?> s = readSaved();
        if (s == null) throw new VehicleGateway.Refused(404, "There is no saved mission on this computer");
        if (s.get("hub") instanceof Map<?, ?> h) setHub(h);
        if (s.get("limits") instanceof Map<?, ?> l) setLimits(l);
        int dropped = 0;
        if (limits != null && s.get("tasks") instanceof List<?> tasks) {
            for (Object o : tasks) {
                if (!(o instanceof Map<?, ?> t) || !(t.get("type") instanceof Number type)) continue;
                List<Coordinate> path = new ArrayList<>();
                Object shape = t.get("corners") != null ? t.get("corners") : t.get("path");
                if (shape instanceof List<?> pts) {
                    for (Object p : pts) {
                        Coordinate c = SafetyPolicy.coord(p);
                        if (c != null) path.add(c);
                    }
                } else if (SafetyPolicy.coord(t) != null) path.add(SafetyPolicy.coord(t));
                if (path.isEmpty() || refuseTask(path) != null) {
                    dropped++;
                } else if (t.get("corners") != null && path.size() == 4) {
                    simulator.getTaskController().createRegionTask(path.get(0), path.get(1), path.get(2), path.get(3));
                } else if (t.get("path") != null && path.size() >= 2) {
                    simulator.getTaskController().createPatrolTask(path);
                } else if (path.size() == 1) {
                    simulator.getTaskController().createTask(type.intValue(), path.get(0).getLatitude(), path.get(0).getLongitude());
                } else dropped++;
            }
        }
        save();
        return dropped;
    }

    private void requireActive() throws VehicleGateway.Refused {
        if (!active) throw new VehicleGateway.Refused(409, "Start a mission from here first");
    }

    private double time() {
        return simulator.getState().getTime();
    }
}

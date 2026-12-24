package server.vehicles;

import server.Simulator;
import server.model.Coordinate;
import server.model.agents.Agent;
import server.model.task.PathTask;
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
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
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
    static final int MAX_SIMULATED = 8;
    static final double SIMULATED_START = 4;   // metres from the hub
    private volatile boolean active;
    private volatile Map<String, Object> limits;      // as the person set them; null until they have
    private String savedSignature = "";
    private final CanopyHeights canopy = new CanopyHeights();
    private final java.net.http.HttpClient http = java.net.http.HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(10)).build();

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
        packs = null;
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

    // ----- Tasks set aside -----
    // After a drone has landed and had its pack changed, the tasks that were about during its flight and that no drone
    // has are old news: the allocator leaves them alone until the operator puts them back (or drags one onto a drone).
    // Not synchronized: the gateway calls in while it holds its own lock.

    private final Map<String, String> setAside = new ConcurrentHashMap<>();     // task id -> the drone's name

    public void setAside(Set<String> tasks, String drone) {
        if (!active) return;
        List<String> now = new ArrayList<>();
        for (Task t : new ArrayList<>(simulator.getState().getTasks()))
            if (tasks.contains(t.getId()) && t.getType() != Task.TASK_PATH && t.getAgents().isEmpty() && !simulator.getState().getTempAllocation().containsValue(t.getId())
                    && setAside.putIfAbsent(t.getId(), drone) == null) now.add(t.getId());
        if (!now.isEmpty())
            LOGGER.info(String.format("%s; FLDASD; Tasks set aside after a pack change (drone, tasks); %s; %s;", time(), drone, String.join(" ", now)));
    }

    public boolean isSetAside(String taskId) {
        return setAside.containsKey(taskId);
    }

    /** The operator wants them flown after all: all of them, or those in {@code tasks}. */
    public void putBack(Map<?, ?> body) {
        Object ids = body == null ? null : body.get("tasks");
        List<String> back = new ArrayList<>();
        for (String id : new ArrayList<>(setAside.keySet()))
            if (!(ids instanceof List<?> l) || l.contains(id)) {
                setAside.remove(id);
                back.add(id);
            }
        if (!back.isEmpty()) LOGGER.info(String.format("%s; FLDBCK; Tasks put back (tasks); %s;", time(), String.join(" ", back)));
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
        setAside.clear();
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
        for (Agent agent : new ArrayList<>(simulator.getState().getAgents())) pace(agent);
        save();
    }

    /**
     * Adds a simulated drone, for rehearsing with or without real ones. Like a real drone it can't join before the
     * fence is in force. It starts beside the hub, a few metres out so that drones don't sit on top of each other.
     */
    public synchronized String addSimulated() throws VehicleGateway.Refused {
        requireActive();
        Coordinate hub = hubIfPlaced();
        if (hub == null) throw new VehicleGateway.Refused(409, "Place the hub first");
        if (limits == null) throw new VehicleGateway.Refused(409, "Set the fence first");
        int simulated = 0;
        for (Agent agent : new ArrayList<>(simulator.getState().getAgents()))
            if (agent.isSimulated() && !(agent instanceof server.model.agents.Hub)) simulated++;
        if (simulated >= MAX_SIMULATED) throw new VehicleGateway.Refused(409, "At most " + MAX_SIMULATED + " simulated drones");
        double bearing = Math.toRadians(simulated * 360.0 / MAX_SIMULATED);
        double north = SIMULATED_START * Math.cos(bearing), east = SIMULATED_START * Math.sin(bearing);
        double lat = hub.getLatitude() + north / 111320.0;
        double lng = hub.getLongitude() + east / (111320.0 * Math.cos(Math.toRadians(hub.getLatitude())));
        Agent agent = simulator.getAgentController().addVirtualAgent(lat, lng, 0);
        LOGGER.info(String.format("%s; FLDSIM; Simulated drone added (id); %s;", time(), agent.getId()));
        return agent.getId();
    }

    private final Map<String, String> held = new java.util.concurrent.ConcurrentHashMap<>();   // simulated drone -> why it holds

    /**
     * Why a simulated drone must not fly its next leg, or null. A real drone holds when its next waypoint is outside
     * the fence or the straight line to it crosses a no-fly area; a simulated one does the same, so that a rehearsal
     * shows what the real flight would do. Called on every step of a simulated drone.
     */
    public String holds(Agent agent) {
        if (!active || limits == null) return null;
        Coordinate next;
        synchronized (agent.getRoute()) {
            next = agent.getRoute().isEmpty() ? null : agent.getRoute().get(0);
        }
        VehicleGateway gateway = simulator.getVehicleGateway();
        String why = next == null ? null : gateway.refuseLeg(agent.getCoordinate(), next, gateway.flyingHeight(agent.getId()));
        if (why == null) {
            held.remove(agent.getId());
        } else if (!why.equals(held.put(agent.getId(), why))) {
            LOGGER.info(String.format("%s; FLDHLD; Simulated drone holds (id, reason); %s; next waypoint is %s;", time(), agent.getId(), why));
        }
        return why;
    }

    /**
     * A simulated drone in this mission flies as a real one would: at the mission's speed and flying height, not at the
     * simulator's 12 m/s. Then a rehearsal takes as long as the real thing.
     */
    public void pace(Agent agent) {
        Map<String, Object> l = limits;
        if (!active || l == null || !agent.isSimulated() || agent instanceof server.model.agents.Hub) return;
        agent.setSpeed(SafetyPolicy.num(l, "maxSpeed", agent.getSpeed()));
        double height = simulator.getVehicleGateway().flyingHeight(agent.getId());
        agent.setAltitude(Double.isNaN(height) ? SafetyPolicy.num(l, "cruiseAltitude", agent.getAltitude()) : height);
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
        // Height layers: the flying height is the lowest drone's, and each further drone flies this much higher
        double spacing = SafetyPolicy.num(body, "layerSpacing", 0);
        if (spacing != 0 && (spacing < SafetyPolicy.MIN_LAYER_SPACING || spacing > SafetyPolicy.MAX_LAYER_SPACING))
            throw new VehicleGateway.Refused(400, String.format("The height between drones must be 0 (all at one height) or from %.0f to %.0f m",
                    SafetyPolicy.MIN_LAYER_SPACING, SafetyPolicy.MAX_LAYER_SPACING));
        out.put("layerSpacing", spacing);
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

    static final double MAX_GUESS_REACH = 500;
    private static final String[] OVERPASS = {"https://overpass-api.de/api/interpreter", "https://overpass.private.coffee/api/interpreter",
            "https://ovp.dresel.systems/api/interpreter"};   // the last has Europe only
    private static final double GRID = 0.01;          // degrees: OpenStreetMap is asked for whole squares of about 1 km
    static final int MOST_MAPPED = 20000;

    /** The middle and reach of a guess: {centre, reach}. A reach beyond {@link #MAX_GUESS_REACH} is cut to it, not refused. */
    private double[] guessArea(Map<?, ?> body) throws VehicleGateway.Refused {
        requireActive();
        Coordinate c = SafetyPolicy.coord(body.get("centre"));
        double reach = SafetyPolicy.num(body, "reach", Double.NaN);
        if (c == null || Math.abs(c.getLatitude()) > 85 || Math.abs(c.getLongitude()) > 180 || !(reach > 0))
            throw new VehicleGateway.Refused(400, "Set the hub and the fence first");
        return new double[]{c.getLatitude(), c.getLongitude(), Math.min(MAX_GUESS_REACH, reach)};
    }

    /**
     * A first guess at the trees round a point, from the public canopy height map: everything at least {@code above}
     * metres tall, as no-fly areas for the page to show. Nothing is put in force. Not synchronized: it waits on the
     * network.
     */
    public Map<String, Object> guessTrees(Map<?, ?> body) throws VehicleGateway.Refused {
        double[] a = guessArea(body);
        double above = Math.max(2, Math.min(SafetyPolicy.HARD_MAX_ALTITUDE, SafetyPolicy.num(body, "above", 3)));
        try {
            Map<String, Object> m = new LinkedHashMap<>();
            List<Map<String, Object>> areas = canopy.guess(a[0], a[1], a[2], above);
            m.put("areas", areas);
            m.put("more", areas.size() >= CanopyHeights.MAX_AREAS);          // only the nearest were kept
            m.put("source", CanopyHeights.SOURCE);
            m.put("reach", a[2]);
            m.put("above", above);
            return m;
        } catch (IOException | RuntimeException e) {
            throw new VehicleGateway.Refused(502, "Couldn't read tree heights: " + e.getMessage());
        }
    }

    /** The OpenStreetMap question for the grid squares that cover the area: buildings, trees, woods, hedges, power lines. */
    static String mappedQuery(double lat, double lng, double reach) {
        double dLat = reach / 111320, dLng = dLat / Math.cos(Math.toRadians(lat));
        String box = String.format(java.util.Locale.ROOT, "(%.2f,%.2f,%.2f,%.2f);", Math.floor((lat - dLat) / GRID) * GRID, Math.floor((lng - dLng) / GRID) * GRID,
                Math.ceil((lat + dLat) / GRID) * GRID, Math.ceil((lng + dLng) / GRID) * GRID);
        StringBuilder q = new StringBuilder("[out:json][timeout:25];(");
        for (String what : List.of("way[\"building\"]", "relation[\"building\"]", "node[\"natural\"=\"tree\"]", "way[\"natural\"~\"^(wood|tree_row|scrub)$\"]",
                "way[\"landuse\"~\"^(forest|orchard)$\"]", "way[\"barrier\"=\"hedge\"]", "way[\"power\"~\"^(line|minor_line)$\"]"))
            q.append(what).append(box);
        return q.append(");out geom ").append(MOST_MAPPED).append(";").toString();
    }

    /**
     * What OpenStreetMap has mapped round a point, as its servers answer it ({elements}), for the page to turn into
     * suggested no-fly areas. Asked from here and not from the browser, so that a failure can be told plainly, and for
     * whole grid squares, so that the request doesn't give the exact spot. Not synchronized: it waits on the network.
     */
    public Map<String, Object> mapped(Map<?, ?> body) throws VehicleGateway.Refused {
        double[] a = guessArea(body);
        String form = "data=" + java.net.URLEncoder.encode(mappedQuery(a[0], a[1], a[2]), StandardCharsets.UTF_8);
        List<String> failures = new ArrayList<>();
        for (String server : OVERPASS) {
            String host = java.net.URI.create(server).getHost();
            try {
                java.net.http.HttpResponse<String> r = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(server))
                        .timeout(java.time.Duration.ofSeconds(40)).header("Content-Type", "application/x-www-form-urlencoded")
                        .header("User-Agent", "HARIS-Moongazer").POST(java.net.http.HttpRequest.BodyPublishers.ofString(form)).build(),
                        java.net.http.HttpResponse.BodyHandlers.ofString());
                if (r.statusCode() != 200) {
                    failures.add(host + " answered " + r.statusCode() + (r.statusCode() == 429 ? " (too many requests)" : r.statusCode() == 504 ? " (too busy)" : ""));
                } else if (!r.body().stripLeading().startsWith("{")) {
                    // a server in trouble answers 200 with a page that says why
                    java.util.regex.Matcher why = java.util.regex.Pattern.compile("Error</strong>:?\\s*([^<]+)|Error:\\s*([^<]+)").matcher(r.body());
                    failures.add(host + " is out of order" + (why.find() ? " (" + clip(why.group(1) != null ? why.group(1) : why.group(2)) + ")" : ""));
                } else if (GsonUtils.fromJson(r.body()) instanceof Map<?, ?> answer && answer.get("elements") instanceof List<?> elements) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("elements", elements);
                    m.put("reach", a[2]);
                    m.put("tooMany", elements.size() >= MOST_MAPPED);
                    // an answer that ran out of time still comes back as 200, with a remark
                    if (answer.get("remark") instanceof String remark && elements.isEmpty()) failures.add(host + " gave up: " + clip(remark));
                    else return m;
                } else failures.add(host + " sent something that isn't map data");
            } catch (java.net.http.HttpTimeoutException e) {
                failures.add(host + " didn't answer in 40 seconds");
            } catch (IOException | RuntimeException e) {
                failures.add(host + " couldn't be reached (" + clip(e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage())) + ")");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                failures.add("interrupted");
            }
        }
        throw new VehicleGateway.Refused(502, "Couldn't ask OpenStreetMap: " + String.join("; ", failures));
    }

    private static String clip(String s) {
        s = s.replaceAll("\\s+", " ").strip();
        return s.length() > 120 ? s.substring(0, 120) : s;
    }

    public synchronized Map<String, Object> view() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("active", active);
        if (!active) return m;
        Coordinate hub = hubIfPlaced();
        m.put("hub", hub == null ? null : point(hub));
        m.put("limits", limits);
        m.put("airborne", simulator.getVehicleGateway().airborne());
        // Every drone, real or simulated, so that a page can always say which is which
        List<Map<String, Object>> drones = new ArrayList<>();
        for (Agent agent : new ArrayList<>(simulator.getState().getAgents())) {
            if (agent instanceof server.model.agents.Hub) continue;
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("id", agent.getId());
            d.put("simulated", agent.isSimulated());
            d.put("altitude", Math.round(agent.getAltitude() * 10) / 10.0);
            if (limits != null) d.put("flyingHeight", simulator.getVehicleGateway().flyingHeight(agent.getId()));
            d.put("working", agent.getTask() != null);
            if (agent.isSimulated() && held.get(agent.getId()) != null)
                d.put("message", "Mission cut short: next waypoint is " + held.get(agent.getId()));
            drones.add(d);
        }
        m.put("drones", drones);
        // Tasks no drone has: one drawn while every drone was busy stays like this until the tasks are shared out again
        List<String> open = new ArrayList<>();
        for (server.model.task.Task t : new ArrayList<>(simulator.getState().getTasks()))
            if (t.getAgents().isEmpty() && t.getType() != Task.TASK_PATH) open.add(t.getId());
        open.removeIf(setAside::containsKey);
        m.put("openTasks", open);
        // Every task with the drones that have it, so that the page can offer "Give Task-1 to Drone 1" by name
        List<Map<String, Object>> tasks = new ArrayList<>();
        for (Task t : new ArrayList<>(simulator.getState().getTasks())) {
            if (t.getType() == Task.TASK_GROUND || t.getType() == Task.TASK_PATH) continue;         // paths: pathTasks
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("id", t.getId());
            x.put("kind", t.getType() == Task.TASK_PATROL ? "patrol" : t.getType() == Task.TASK_REGION ? "area" : t.getType() == Task.TASK_WAYPOINT ? "point" : "task");
            List<String> has = new ArrayList<>();
            for (Agent a : new ArrayList<>(simulator.getState().getAgents())) if (t.getId().equals(a.getAllocatedTaskId())) has.add(a.getId());
            x.put("drones", has);
            x.put("setAside", setAside.containsKey(t.getId()));
            tasks.add(x);
        }
        m.put("tasks", tasks);
        // Tasks left over from before a drone's pack change: not shared out until the operator puts them back
        setAside.keySet().removeIf(id -> simulator.getState().getTask(id) == null);
        List<Map<String, Object>> aside = new ArrayList<>();
        setAside.forEach((id, drone) -> aside.add(Map.of("id", id, "drone", drone)));
        aside.sort(java.util.Comparator.comparing(a -> String.valueOf(a.get("id"))));
        m.put("setAside", aside);
        m.put("paths", describePaths());
        m.put("pathTasks", describePathTasks());
        m.put("guided", simulator.getVehicleGateway().describeGuided());
        Map<String, Object> switches = new LinkedHashMap<>();
        for (Map<String, Object> v : simulator.getVehicleGateway().list()) {
            GuidedFlight.Switch s = GuidedFlight.readSwitch(switchesFile(), String.valueOf(v.get("name")));
            if (s != null) switches.put(String.valueOf(v.get("id")), s.channel());
        }
        m.put("switches", switches);
        m.put("saved", describeSaved());
        save();
        return m;
    }

    /** Where the hub is, or null when no mission is running or none is placed. */
    public Coordinate hub() {
        return active ? hubIfPlaced() : null;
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
            else if (t instanceof PathTask p) {
                x.putAll(point(t.getCoordinate()));
                x.put("flownPath", p.getPath());
            } else if (t.getType() == Task.TASK_WAYPOINT || t.getType() == Task.TASK_MONITOR) x.putAll(point(t.getCoordinate()));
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

    // ----- Paths a person has flown, for HARIS to fly again (FlownPath) -----

    static final int MOST_PATHS = 8;
    static final double PATH_SPEED = 1;

    private File pathsFolder() {
        return new File(folder, "paths");
    }

    // ----- Giving a task to a drone by name -----

    /**
     * JSON {task, vehicle}: that drone has that task from now on, without the proposal-and-confirm round of the
     * allocator. A drone the pilot is flying keeps the task and starts it at the hand-over, which the page says.
     * Without a vehicle, the task is taken off whichever drone has it.
     */
    public synchronized void give(Map<?, ?> body) throws VehicleGateway.Refused {
        requireActive();
        Task task = simulator.getState().getTask(String.valueOf(body.get("task")));
        if (task == null) throw new VehicleGateway.Refused(404, "That task is no longer on the map");
        if (body.get("vehicle") == null) {
            for (Agent a : new ArrayList<>(simulator.getState().getAgents()))
                if (task.getId().equals(a.getAllocatedTaskId())) {
                    simulator.getAllocator().moveToDroppedAllocation(a.getId());
                    simulator.getState().getTempAllocation().remove(a.getId());
                    a.setAllocatedTaskId(null);
                }
            LOGGER.info(String.format("%s; FLDGIV; Task taken off its drone (task); %s;", time(), task.getId()));
            return;
        }
        Agent agent = simulator.getState().getAgent(String.valueOf(body.get("vehicle")));
        if (agent == null || agent instanceof server.model.agents.Hub) throw new VehicleGateway.Refused(404, "That drone is not in the mission");
        if (agent.isTimedOut()) throw new VehicleGateway.Refused(409, "That drone's link is lost");
        for (Map<String, Object> v : simulator.getVehicleGateway().list())
            if (agent.getId().equals(v.get("id")) && v.get("battery") instanceof Map<?, ?> b && Boolean.TRUE.equals(b.get("low")))
                throw new VehicleGateway.Refused(409, v.get("name") + " is down on low battery. Fit a fresh pack first");
        simulator.getAllocator().copyRealAllocToTempAlloc();          // confirming replaces everything: keep what the others have
        simulator.getAllocator().putInTempAllocation(agent.getId(), task.getId());
        simulator.getAllocator().confirmAllocation(simulator.getState().getTempAllocation());
        simulator.getVehicleGateway().holdUntilGo(agent.getId());
        LOGGER.info(String.format("%s; FLDGIV; Task given to a drone (task, drone); %s; %s;", time(), task.getId(), agent.getId()));
    }

    // ----- A path plotted on the map -----
    // The same thing as a flown path, made from points the person clicked, at the mission's flying height. It is flown
    // from wherever the drone is when the person presses the button: straight up or down to its flying height, out
    // along the points, and back to above where it started, where it holds for the pilot.

    static final String PLOTTED = "plotted";
    static final double PLOT_STEP = 2;              // metres between the points it is stored as (FlownPath.MAX_JUMP is 3)
    static final int MOST_CORNERS = 40;

    /** Adds a straight stretch to a path, as points close enough together to count as known ground. */
    private static void stretch(FlownPath f, double lat, double lng, double alt) {
        if (f.points.isEmpty()) {
            f.points.add(new FlownPath.Point(0, lat, lng, alt));
            return;
        }
        FlownPath.Point a = f.points.get(f.points.size() - 1), b = new FlownPath.Point(0, lat, lng, alt);
        int steps = (int) Math.ceil(FlownPath.metres(a, b) / PLOT_STEP);
        for (int i = 1; i <= steps; i++) {
            double k = (double) i / steps;
            f.points.add(new FlownPath.Point(a.t() + i, a.lat() + (b.lat() - a.lat()) * k, a.lng() + (b.lng() - a.lng()) * k, a.alt() + (b.alt() - a.alt()) * k));
        }
    }

    /** JSON {points: [[lat, lng], ...]}: keeps a plotted path, or refuses it with the reason (outside the fence, too short). */
    private void plot(Map<?, ?> body) throws VehicleGateway.Refused {
        if (limits == null) throw new VehicleGateway.Refused(409, "Set the fence first");
        if (!(body.get("points") instanceof List<?> list) || list.size() < 2 || list.size() > MOST_CORNERS)
            throw new VehicleGateway.Refused(400, "A plotted path needs 2 to " + MOST_CORNERS + " points");
        double height = SafetyPolicy.num(limits, "cruiseAltitude", Double.NaN);
        FlownPath f = new FlownPath();
        for (Object o : list) {
            if (!(o instanceof List<?> x) || x.size() != 2 || !(x.get(0) instanceof Number lat) || !(x.get(1) instanceof Number lng)
                    || !Double.isFinite(lat.doubleValue()) || !Double.isFinite(lng.doubleValue()))
                throw new VehicleGateway.Refused(400, "Each point is [latitude, longitude]");
            stretch(f, lat.doubleValue(), lng.doubleValue(), height);
        }
        f.source = PLOTTED;
        f.drone = "Plotted";
        String why = simulator.getVehicleGateway().pathProblem(f);
        if (why != null) throw new VehicleGateway.Refused(409, "Not kept: " + why);
        try {
            f.write(pathsFolder());
        } catch (IOException e) {
            throw new VehicleGateway.Refused(500, "Couldn't save the path: " + e.getMessage());
        }
        LOGGER.info(String.format("%s; FLDPLT; Path plotted (points, metres, height); %s; %.0f; %s;", time(), list.size(), f.length(), height));
    }

    /** A plotted path as one drone would fly it now: from where it is, at its flying height, and back. A flown path is left as it is. */
    private FlownPath forDrone(FlownPath f, String vehicle) {
        Agent agent = simulator.getState().getAgent(vehicle);
        if (!PLOTTED.equals(f.source) || agent == null || limits == null) return f;
        return roundTrip(f, agent.getCoordinate(), Math.max(agent.getAltitude(), FlownPath.LOWEST), simulator.getVehicleGateway().flyingHeight(vehicle));
    }

    private static FlownPath roundTrip(FlownPath f, Coordinate from, double fromHeight, double height) {
        FlownPath out = new FlownPath();
        out.id = f.id;
        out.source = f.source;
        out.drone = f.drone;
        out.recordedAt = f.recordedAt;
        stretch(out, from.getLatitude(), from.getLongitude(), fromHeight);
        stretch(out, from.getLatitude(), from.getLongitude(), height);
        for (FlownPath.Point p : f.waypoints()) stretch(out, p.lat(), p.lng(), height);
        stretch(out, from.getLatitude(), from.getLongitude(), height);
        return out;
    }

    /**
     * What can be said about a plotted path before anyone takes off: how far and how long the round trip is from the
     * hub (or from a drone that is already up), and whether that fits one full pack of each drone that has figures.
     */
    private Map<String, Object> plotCheck(FlownPath f) {
        Map<String, Object> m = new LinkedHashMap<>();
        VehicleGateway gateway = simulator.getVehicleGateway();
        double height = SafetyPolicy.num(limits, "cruiseAltitude", 0);
        m.put("height", height);
        m.put("maxAltitude", SafetyPolicy.num(limits, "maxAltitude", 0));
        m.put("speed", PATH_SPEED);
        List<Map<String, Object>> drones = new ArrayList<>();
        for (Map<String, Object> v : gateway.list()) {
            String id = String.valueOf(v.get("id")), name = String.valueOf(v.get("name"));
            Agent agent = simulator.getState().getAgent(id);
            if (agent == null || "lost".equals(v.get("link"))) continue;
            FlownPath trip = roundTrip(f, agent.getCoordinate(), FlownPath.LOWEST, gateway.flyingHeight(id));
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("id", id);
            d.put("name", name);
            d.put("metres", Math.round(trip.length()));
            d.put("seconds", Math.round(VehicleGateway.pathSeconds(trip, PATH_SPEED)));
            d.put("problem", gateway.pathProblem(trip));          // the way out and back is checked against the fence too
            double[] pack = pack(name);
            d.put("packSeconds", pack == null ? null : pack[0]);
            d.put("left", v.get("battery") instanceof Map<?, ?> b && b.get("left") instanceof Number n ? n.doubleValue() : null);
            drones.add(d);
        }
        m.put("drones", drones);
        if (drones.isEmpty() && hubIfPlaced() != null) {
            FlownPath trip = roundTrip(f, hubIfPlaced(), FlownPath.LOWEST, height);
            m.put("fromHub", Map.of("metres", Math.round(trip.length()), "seconds", Math.round(VehicleGateway.pathSeconds(trip, PATH_SPEED))));
        }
        return m;
    }

    private FlownPath path(Map<?, ?> body) throws VehicleGateway.Refused {
        // looked up in the list, so that a name can't point outside the folder
        for (FlownPath f : FlownPath.list(pathsFolder(), Integer.MAX_VALUE)) if (f.id.equals(body.get("path"))) return f;
        throw new VehicleGateway.Refused(404, "That path is no longer on this computer");
    }

    /**
     * JSON {do: record | stopRecording | fly | delete, vehicle, path, speed}. A repeat is only ever started by a person
     * pressing the button, after the hand-over. Stopping one is POST /vehicles/{id}/command {type: hold}.
     */
    public synchronized void path(String what, Map<?, ?> body) throws VehicleGateway.Refused {
        requireActive();
        VehicleGateway gateway = simulator.getVehicleGateway();
        String vehicle = String.valueOf(body.get("vehicle"));
        switch (what) {
            case "record" -> {
                if (limits == null) throw new VehicleGateway.Refused(409, "Set the fence first");
                gateway.record(vehicle);
            }
            case "stopRecording" -> {
                FlownPath f = gateway.stopRecording(vehicle);
                try {
                    f.write(pathsFolder());
                } catch (IOException e) {
                    throw new VehicleGateway.Refused(500, "Couldn't save the path: " + e.getMessage());
                }
            }
            case "fly" -> gateway.flyPath(vehicle, forDrone(path(body), vehicle), SafetyPolicy.num(body, "speed", PATH_SPEED));
            case "plot" -> plot(body);
            case "task" -> {
                // a path as a task: one there is, or one to be recorded from about this place
                if (limits == null) throw new VehicleGateway.Refused(409, "Set the fence first");
                FlownPath f = body.get("path") == null ? null : path(body);
                Coordinate at = f != null ? f.waypoints().get(0).at() : SafetyPolicy.coord(body);
                if (at == null) throw new VehicleGateway.Refused(400, "lat and lng are needed, or a path");
                String why = refuseTask(List.of(at));
                if (why != null) throw new VehicleGateway.Refused(409, why);
                PathTask t = simulator.getTaskController().createPathTask(at);
                if (f != null) t.setPath(f.id, at);
            }
            case "findSwitch" -> gateway.startGuided(vehicle, switchesFile(), true, null, null, null, PATH_SPEED, f -> { }, () -> { });
            case "checkSwitch" -> gateway.checkSwitch(String.valueOf(body.get("position")), Boolean.TRUE.equals(body.get("right")));
            case "guide" -> guide(vehicle, body);
            case "stopGuide" -> gateway.stopGuided();
            case "delete" -> {
                FlownPath f = path(body);
                // put aside rather than erased: a path takes a flight to make
                File bin = new File(pathsFolder(), "deleted");
                try {
                    Files.createDirectories(bin.toPath());
                    Files.move(new File(pathsFolder(), f.id + ".json").toPath(), new File(bin, f.id + ".json").toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException e) {
                    throw new VehicleGateway.Refused(500, "Couldn't delete it: " + e.getMessage());
                }
                LOGGER.info(String.format("%s; VPATH; Path deleted, kept in paths/deleted (path); %s;", time(), f.id));
            }
            default -> throw new VehicleGateway.Refused(400, "do must be record, stopRecording, fly, plot, task, findSwitch, checkSwitch, guide, stopGuide or delete");
        }
    }

    private File switchesFile() {
        return new File(folder, "switches.json");
    }

    /**
     * A flight worked from the remote: JSON {vehicle, task | path | record: true, speed}. The task is the one named, or else the
     * drone's own, of whatever kind. HARIS does it when the switch says so; without a task or a path, one is recorded first.
     */
    private void guide(String vehicle, Map<?, ?> body) throws VehicleGateway.Refused {
        Agent agent = simulator.getState().getAgent(vehicle);
        Task t = body.get("task") != null ? simulator.getState().getTask(String.valueOf(body.get("task")))
                : body.get("path") == null && !Boolean.TRUE.equals(body.get("record")) && agent != null ? agent.getTask() : null;
        if (body.get("task") != null && t == null) throw new VehicleGateway.Refused(404, "That task is no longer on the map");
        if (t != null && !(t instanceof PathTask) && (agent == null || !t.getId().equals(agent.getAllocatedTaskId())))
            throw new VehicleGateway.Refused(409, "Give " + t.getId() + " to the drone first");
        PathTask task = t instanceof PathTask p ? p : null;
        if (task != null && !task.getAgents().isEmpty() && task.getAgents().stream().noneMatch(a -> a.getId().equals(vehicle)))
            throw new VehicleGateway.Refused(409, task.getId() + " has been given to another drone");
        String known = task != null ? task.getPath() : body.get("path") == null ? null : String.valueOf(body.get("path"));
        FlownPath f = known == null ? null : path(Map.of("path", known));
        boolean plotted = f != null && PLOTTED.equals(f.source);
        GuidedFlight.Job job = plotted ? new GuidedFlight.Job(null, () -> forDrone(f, vehicle)) : t != null && task == null ? new GuidedFlight.Job(t, null) : null;
        PathTask[] flying = {task};
        simulator.getVehicleGateway().startGuided(vehicle, switchesFile(), false, f, job, task != null && f == null ? task.getCoordinate() : null,
                SafetyPolicy.num(body, "speed", PATH_SPEED), kept -> {
                    try {
                        kept.write(pathsFolder());
                    } catch (IOException e) {
                        throw new RuntimeException("the path couldn't be saved: " + e.getMessage(), e);
                    }
                    PathTask into = task != null && !plotted ? task : simulator.getTaskController().createPathTask(kept.waypoints().get(0).at());
                    flying[0] = into;
                    into.setPath(kept.id, kept.waypoints().get(0).at());
                }, () -> {
                    if (flying[0] != null) flying[0].setFlown();
                });
    }

    private List<Map<String, Object>> describePathTasks() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Task t : new ArrayList<>(simulator.getState().getTasks())) {
            if (!(t instanceof PathTask p)) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", t.getId());
            m.put("path", p.getPath());
            m.put("flown", p.isFlown());
            m.put("drones", t.getAgents().stream().map(Agent::getId).toList());
            out.add(m);
        }
        return out;
    }

    private List<Map<String, Object>> describePaths() {
        List<Map<String, Object>> out = new ArrayList<>();
        VehicleGateway gateway = simulator.getVehicleGateway();
        for (FlownPath f : FlownPath.list(pathsFolder(), MOST_PATHS)) {
            Map<String, Object> m = new LinkedHashMap<>();
            List<FlownPath.Point> w = f.waypoints();
            m.put("id", f.id);
            m.put("drone", f.drone);
            m.put("source", f.source);
            m.put("recordedAt", f.recordedAt);
            m.put("metres", Math.round(f.length()));
            m.put("lowest", w.stream().mapToDouble(FlownPath.Point::alt).min().orElse(0));
            m.put("highest", w.stream().mapToDouble(FlownPath.Point::alt).max().orElse(0));
            m.put("open", Math.round(f.open()));
            m.put("gaps", Math.round(f.gaps()[0]));
            m.put("longestGap", Math.round(f.gaps()[1]));
            List<List<Double>> line = new ArrayList<>();
            for (FlownPath.Point p : w) line.add(List.of(p.lat(), p.lng()));
            m.put("line", line);
            m.put("problem", gateway.pathProblem(f));
            m.put("warning", f.warning());
            Map<String, Object> notReady = new LinkedHashMap<>(), earlier = new LinkedHashMap<>();
            for (Map<String, Object> v : gateway.list()) {
                String id = String.valueOf(v.get("id"));
                notReady.put(id, gateway.refusePath(id, forDrone(f, id), PATH_SPEED));
                earlier.put(id, !PLOTTED.equals(f.source) && gateway.fromEarlierFlight(id, f));
            }
            m.put("earlier", earlier);
            m.put("notReady", notReady);
            if (PLOTTED.equals(f.source)) {
                m.put("plotted", true);
                m.put("check", plotCheck(f));
            }
            out.add(m);
        }
        return out;
    }

    // ----- Battery packs -----

    /**
     * What the person has said about each drone's pack, by the drone's name: how long it flies on a full one before it
     * lands itself (seconds), and the charge at which it does that (0 to 1). They belong to the drone, not to one
     * mission, so they are kept in their own file and outlive "Start again".
     */
    private Map<String, Map<String, Object>> packs;

    private File packsFile() {
        return new File(folder, "packs.json");
    }

    /**
     * Has its own lock and calls nothing that takes another: the gateway asks for a pack while it holds its own lock, and the
     * page's requests hold this mission's lock while they wait for the gateway's. With one lock here the two could wait for
     * each other for ever, and HARIS would stop answering.
     */
    private Map<String, Map<String, Object>> packs() {
        synchronized (packsLock) { return readPacks(); }
    }

    private final Object packsLock = new Object();

    private Map<String, Map<String, Object>> readPacks() {
        if (packs == null) {
            Map<String, Map<String, Object>> packs = java.util.Collections.synchronizedMap(new LinkedHashMap<>());
            try {
                if (packsFile().isFile() && GsonUtils.fromJson(Files.readString(packsFile().toPath(), StandardCharsets.UTF_8)) instanceof Map<?, ?> m)
                    for (Map.Entry<?, ?> e : m.entrySet())
                        if (e.getValue() instanceof Map<?, ?> v) {
                            Map<String, Object> pack = new LinkedHashMap<>();
                            pack.put("flightSeconds", SafetyPolicy.num(v, "flightSeconds", 0));
                            pack.put("landsAt", SafetyPolicy.num(v, "landsAt", DEFAULT_LANDS_AT));
                            packs.put(String.valueOf(e.getKey()), pack);
                        }
            } catch (IOException | RuntimeException e) {
                LOGGER.warning("Could not read " + packsFile() + ": " + e.getMessage());
            }
            this.packs = packs;
        }
        return packs;
    }

    static final double DEFAULT_LANDS_AT = 0.35;     // Will's drones land themselves with 350 of 1000 mAh left
    static final double MIN_FLIGHT_SECONDS = 20, MAX_FLIGHT_SECONDS = 3600;

    /** {flightSeconds, landsAt} for the drone of this name, or null when nobody has said. */
    public double[] pack(String name) {
        Map<String, Object> p = packs().get(name);
        if (p == null || SafetyPolicy.num(p, "flightSeconds", 0) <= 0) return null;
        return new double[]{SafetyPolicy.num(p, "flightSeconds", 0), SafetyPolicy.num(p, "landsAt", DEFAULT_LANDS_AT)};
    }

    /**
     * Sets a drone's pack figures, and with newPack says that a fresh pack has been fitted. JSON {name, flightSeconds,
     * landsAt (percent), newPack}. flightSeconds 0 forgets the drone's figures.
     */
    public synchronized void setPack(Map<?, ?> body) throws VehicleGateway.Refused {
        if (!(body.get("name") instanceof String name) || name.isBlank()) throw new VehicleGateway.Refused(400, "name is needed");
        if (body.get("flightSeconds") != null) {
            double seconds = SafetyPolicy.num(body, "flightSeconds", Double.NaN);
            double landsAt = SafetyPolicy.num(body, "landsAt", DEFAULT_LANDS_AT * 100) / 100.0;
            if (seconds == 0) {
                packs().remove(name);
            } else {
                if (!(seconds >= MIN_FLIGHT_SECONDS && seconds <= MAX_FLIGHT_SECONDS))
                    throw new VehicleGateway.Refused(400, String.format("The flight time must be from %.0f to %.0f seconds", MIN_FLIGHT_SECONDS, MAX_FLIGHT_SECONDS));
                if (!(landsAt >= 0 && landsAt <= 0.8))
                    throw new VehicleGateway.Refused(400, "The charge it lands at must be from 0 to 80 percent");
                Map<String, Object> pack = new LinkedHashMap<>();
                pack.put("flightSeconds", seconds);
                pack.put("landsAt", landsAt);
                packs().put(name, pack);
            }
            try {
                Files.createDirectories(folder.toPath());
                Files.writeString(packsFile().toPath(), GsonUtils.toJson(packs()), StandardCharsets.UTF_8);
            } catch (IOException e) {
                LOGGER.warning("Could not save " + packsFile() + ": " + e.getMessage());
            }
            LOGGER.info(String.format("%s; FLDPCK; Pack figures set (name, flightSeconds, landsAt); %s; %s; %s;", time(), name, seconds, landsAt));
        }
        if (Boolean.TRUE.equals(body.get("newPack"))) simulator.getVehicleGateway().newPack(name);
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
                } else if (type.intValue() == Task.TASK_PATH) {
                    PathTask x = simulator.getTaskController().createPathTask(path.get(0));
                    for (FlownPath f : FlownPath.list(pathsFolder(), Integer.MAX_VALUE)) if (f.id.equals(t.get("flownPath"))) x.setPath(f.id, path.get(0));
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

package server.controller;

import server.Simulator;
import server.model.Coordinate;
import server.model.State;
import server.model.agents.Agent;
import server.model.agents.AgentProgrammed;
import server.model.agents.AgentReal;
import server.model.agents.Hub;
import server.model.target.AdjustableTarget;
import server.model.target.Target;
import server.model.terrain.Movement;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Random;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The companion: a program on the operator's own machine or network that draws the mission in 3D (Eardstapa, in
 * Unreal) and takes the drones' scan pictures. HARIS works the same without one. Protocol: docs/companion.md.
 *
 * <p>The companion polls {@link #update}: where every vehicle is, and which scan pictures are wanted. A picture is
 * asked for when a drone is over its target, and handed to the operator when the scan would have arrived anyway. If the
 * picture isn't there by then HARIS waits a few seconds, and after that shows the scenario's own image file.
 */
public class CompanionController extends AbstractController {

    public static final int PROTOCOL = 1;
    /** Height given to the companion for simulated drones when the scenario sets no "flyingHeight", in metres. */
    public static final double DEFAULT_HEIGHT = 30;
    /** Silent for this long, the companion counts as gone. */
    static final long GONE_MS = 5000;
    /** How long a scan that is due waits for its picture, counted from when the picture was asked for. */
    static final long PICTURE_WAIT_MS = 10000;
    public static final int MAX_PICTURE_BYTES = 8 * 1024 * 1024;
    public static final int MAX_FRAME_BYTES = 1024 * 1024;
    private static final int MAX_SEEN = 4000;       // characters: it goes in a header
    private static final int MAX_PICTURES = 200;
    private static final String PATH = "companion/pictures/";

    /** A request the companion made that can't be met, with the HTTP status to answer. */
    public static class Refused extends Exception {
        public final int status;

        public Refused(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    /** One picture: asked for when the drone was over the target, filled in when the companion sends it. */
    private static final class Scan {
        String id, target, agent, type;
        boolean deep;
        long asked;
        Map<String, Object> request;
        byte[] picture;
        List<Map<String, Object>> detections = Collections.emptyList();
    }

    /** A live view from a vehicle, wanted for as long as somebody keeps asking for it. */
    private static final class Camera {
        /** The vehicle it is on. A vehicle's first camera has the vehicle's id; a further one has "<vehicle>~<name>". */
        String agent;
        Look look;
        boolean pilot;
        long wanted, kept, seq;
        /** Frames that the link lost or held back, for the diagnostics. */
        long lost;
        /** A camera at the hub keeps this vehicle in the middle of its picture, or null. */
        String aim;
        /** How good the link from this vehicle is by the rule of distance, 0 to 1; 1 when that rule is off. */
        double quality = 1;
        final ArrayList<Frame> frames = new ArrayList<>();
        /** {when, bytes} of the frames that got through in the last two seconds. */
        final ArrayDeque<long[]> arrived = new ArrayDeque<>();
    }

    private static final class Frame {
        byte[] picture;
        String type, from, seen;
        long taken, seq;
        /** Milliseconds from when the companion captured it to when it posted it, or -1 when it didn't say. */
        long ms = -1;
    }

    /** A frame on its way to a page: the camera's id, the frame, and what is known about the feed. */
    public record Sent(String id, String type, byte[] picture, Map<String, Object> about) {}

    /** The camera at the hub: the id it is asked for by, and how high its mast is, in metres. */
    public static final String HUB = "HUB";
    static final double MAST = 6;

    /** How far a vehicle's pictures reach by the rule of distance when the scenario has no communication range, in metres. */
    static final double FEED_RANGE = 1200;
    private boolean linkByDistance;

    /** Frames held for one camera while they wait out the link's delay. */
    private static final int MAX_HELD = 100;
    private long linkDelayMs, linkGapMs;
    private double linkLoss;
    private Random linkChance = new Random(1);

    /** A live view is asked of the companion for this long after the page last wanted it, and a frame is fresh this long. */
    static final long CAMERA_MS = 2000;
    private static final int CAMERA_WIDTH = 960, CAMERA_HEIGHT = 540;

    private final Map<String, Scan> scans = new LinkedHashMap<>();
    private final Map<String, Camera> cameras = new LinkedHashMap<>();
    private String token, name;
    private long lastSeen;
    private int nextScan = 1;     // never starts again, so a browser can't show an earlier mission's picture
    private int mission = 1;
    private boolean showingOther;

    public CompanionController(Simulator simulator) {
        super(simulator, CompanionController.class.getName());
    }

    long now() {
        return System.currentTimeMillis();
    }

    /** The scenario has finished loading: whatever the companion read while it loaded is out of date. */
    public synchronized void loaded() {
        mission++;
    }

    /** A new or cleared mission: the companion reads the world again, and pictures of the old one go. */
    public synchronized void reset() {
        scans.clear();
        cameras.clear();
        linkByDistance = false;     // a tick box of the old mission
        mission++;
    }

    /** The companion is to draw something else from now on (a recorded flight, or the mission again): it reads the world again. */
    synchronized void showOther() {
        cameras.clear();
        mission++;
        showingOther = simulator.getReplayController().isOpen();
    }

    public synchronized boolean isConnected() {
        return token != null && now() - lastSeen < GONE_MS;
    }

    public synchronized Map<String, Object> connect(Map<?, ?> body) throws Refused {
        if (!(body.get("protocol") instanceof Number p) || p.intValue() != PROTOCOL)
            throw new Refused(400, "This HARIS speaks companion protocol " + PROTOCOL);
        if (isConnected()) throw new Refused(409, "Another companion is connected: " + name);
        token = UUID.randomUUID().toString();
        name = clean(body.get("name"), 40, "companion");
        lastSeen = now();
        scans.values().removeIf(s -> s.picture == null);     // asked of the companion before
        LOGGER.info(String.format("%s; CMPON; Companion connected (name); %s;", simulator.getState().getTime(), name));
        return Map.of("protocol", PROTOCOL, "token", token);
    }

    public synchronized void disconnect(String t) throws Refused {
        check(t);
        token = null;
        LOGGER.info(String.format("%s; CMPOFF; Companion disconnected (name); %s;", simulator.getState().getTime(), name));
    }

    /** For anyone: whether a companion is there. */
    public synchronized Map<String, Object> status() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("protocol", PROTOCOL);
        m.put("connected", isConnected());
        if (isConnected()) m.put("name", name);
        return m;
    }

    /** What to build: the place and what is in it. Read once per mission. Holds the truth, so only for the companion. */
    public Map<String, Object> world(String t) throws Refused {
        State state = simulator.getState();
        Map<String, Object> m = new LinkedHashMap<>();
        ReplayController replay = simulator.getReplayController();
        // The replay's lock first, here and in update, as the replay calls in here while holding its own. And it is asked
        // before this one is taken, because it looks at the mission's vehicles, whose lock is held when a scan is asked for
        synchronized (replay) {
            boolean recorded = replay.showing() != null;
            synchronized (this) {
                check(t);
                if (recorded) return replay.world(mission);
                m.put("mission", mission);
            }
        }
        m.put("name", state.getGameId());
        m.put("centre", at(state.getGameCentre()));
        m.put("hub", at(state.getHubLocation()));
        m.put("terrain", state.getTerrainFile());
        if (state.getConditions() != null) m.put("conditions", state.getConditions());
        if (state.getCameraLook() != null) m.put("camera", state.getCameraLook());
        List<Map<String, Object>> targets = new ArrayList<>();
        synchronized (state.getTargets()) {
            for (Target target : state.getTargets()) {
                Map<String, Object> o = new LinkedHashMap<>(at(target.getCoordinate()));
                o.put("id", target.getId());
                if (target instanceof AdjustableTarget a) o.put("real", a.isReal());
                targets.add(o);
            }
        }
        m.put("targets", targets);
        return m;
    }

    /** What moves: polled many times a second. */
    public Map<String, Object> update(String t) throws Refused {
        State state = simulator.getState();
        Map<String, Object> m = new LinkedHashMap<>();
        List<Map<String, Object>> wanted = new ArrayList<>();
        ReplayController replay = simulator.getReplayController();
        boolean recorded;
        synchronized (replay) {
        recorded = replay.showing() != null;
        synchronized (this) {
            check(t);
            m.put("mission", mission);
            for (Scan s : scans.values())
                if (s.picture == null && now() - s.asked < PICTURE_WAIT_MS) wanted.add(s.request);
            cameras.values().removeIf(c -> now() - c.wanted >= CAMERA_MS);
            List<Map<String, Object>> views = new ArrayList<>();
            cameras.forEach((id, c) -> {
                Map<String, Object> view = new LinkedHashMap<>();
                view.put("agent", c.agent);
                if (!id.equals(c.agent)) view.put("id", id);
                c.quality = linkByDistance ? qualityOf(c.agent) : 1;
                if (c.quality < 1) {
                    view.put("quality", Math.round(c.quality * 100) / 100.0);
                    view.put("rate", Math.round(rateAt(c.quality)));
                }
                view.put("tilt", c.look.tilt);
                view.put("width", c.look.small ? CAMERA_WIDTH / 2 : CAMERA_WIDTH);
                view.put("height", c.look.small ? CAMERA_HEIGHT / 2 : CAMERA_HEIGHT);
                if (!c.look.mode.equals(MODES.get(0))) view.put("mode", c.look.mode);
                if (!c.look.view.equals(VIEWS.get(0))) view.put("view", c.look.view);
                if (c.look.light) view.put("light", true);
                if (c.look.pan != 0) view.put("pan", c.look.pan);
                if (c.look.zoom != 1) view.put("zoom", c.look.zoom);
                // The hub's own camera is on a mast there, not on a vehicle, and turns to the vehicle it is aimed at
                if (c.agent.equals(HUB)) {
                    Coordinate hub = simulator.getState().getHubLocation();
                    if (hub == null) return;
                    Map<String, Object> at = new LinkedHashMap<>(at(hub));
                    at.put("height", MAST);
                    view.put("at", at);
                    if (c.aim != null) view.put("aim", c.aim);
                }
                views.add(view);
            });
            m.put("cameras", views);
            // A recorded flight is being watched: its vehicles in place of the mission's, and no scans to take
            if (recorded) {
                replay.update(m);
                return m;
            }
        }
        }
        m.put("time", state.getTime());
        m.put("speed", state.getSimSpeed());
        m.put("running", state.isInProgress());
        List<Map<String, Object>> vehicles = new ArrayList<>();
        synchronized (state.getAgents()) {
            for (Agent a : state.getAgents()) if (!(a instanceof Hub)) vehicles.add(vehicle(a));
        }
        m.put("vehicles", vehicles);
        m.put("targets", state.getTargets().size());     // a changed number means: read the world again
        m.put("scans", wanted);
        return m;
    }

    private Map<String, Object> vehicle(Agent a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", a.getId());
        m.put("kind", kind(a));
        m.put("real", a instanceof AgentReal);
        m.putAll(at(a.getCoordinate()));
        m.put("height", height(a));
        m.put("heading", ((a.getHeading() % 360) + 360) % 360);
        // Somebody is flying it, or it flies beside the one they fly
        String role = simulator.getHandFlightController().role(a.getId());
        if ("wingman".equals(role)) m.put("wingman", true);
        else if (role != null) m.put("piloted", true);
        // A vehicle is drawn as what the scenario made it, whether or not somebody flies it
        if (a.getCraft() != null) m.put("model", a.getCraft());
        double roll = simulator.getHandFlightController().roll(a.getId());
        if (roll != 0) m.put("roll", Math.round(roll * 10) / 10.0);
        return m;
    }

    static String kind(Agent a) {
        if (a.getMovement() == Movement.GROUND) return "ground";
        if (a.getMovement() == Movement.WATER) return "water";
        return a instanceof AgentProgrammed p && "UseCasePolicy".equals(p.getPolicyType()) ? "ground" : "air";
    }

    /** Metres above the ground. Simulated drones have a stand-in height of 3 m unless the scenario or a request sets one. */
    static double height(Agent a) {
        if (!kind(a).equals("air")) return 0;
        if (a instanceof AgentReal) return a.getAltitude();
        double h = a.getAltitude();
        return h == Agent.UNSET_ALTITUDE || h == 0 ? DEFAULT_HEIGHT : h;
    }

    /** A drone is over its target: ask for the picture, if there is a companion to take it. */
    public synchronized void drone(Agent agent, Target target, boolean deep) {
        if (showingOther) return;       // the companion is drawing a recorded flight, and can't take this picture
        if (target == null || !isConnected() || find(target.getId(), deep) != null) return;
        Scan s = new Scan();
        s.id = "S" + nextScan++;
        s.target = target.getId();
        s.agent = agent.getId();
        s.deep = deep;
        s.asked = now();
        s.request = new LinkedHashMap<>(vehicle(agent));
        s.request.put("agent", s.request.remove("id"));
        s.request.put("id", s.id);
        s.request.put("target", s.target);
        s.request.put("targetAt", at(target.getCoordinate()));
        s.request.put("detail", deep ? "high" : "low");
        s.request.put("time", simulator.getState().getTime());
        scans.put(s.id, s);
        // The oldest pictures go first if a long mission makes very many
        while (scans.size() > MAX_PICTURES) scans.remove(scans.keySet().iterator().next());
    }

    /** The companion's picture: {type: image/jpeg or image/png, picture: base64, visible: 0..1, detections: [...]}. */
    public synchronized void deliver(String t, String id, Map<?, ?> body) throws Refused {
        check(t);
        Scan s = scans.get(id);
        if (s == null) throw new Refused(404, "No such scan in this mission");
        if (s.picture != null) throw new Refused(409, "That scan already has its picture");
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(String.valueOf(body.get("picture")));
        } catch (IllegalArgumentException e) {
            throw new Refused(400, "The picture must be base64");
        }
        String type = typeOf(bytes);
        if (type == null) throw new Refused(400, "The picture must be a JPEG or a PNG");
        if (bytes.length > MAX_PICTURE_BYTES) throw new Refused(413, "The picture is over 8 MB");
        s.detections = detections(body.get("detections"));
        s.type = type;
        s.picture = bytes;
        // How much of the person can be seen is the truth, for the log only: the operator's page is never sent it
        Object visible = body.get("visible") instanceof Number v ? v.doubleValue() : null;
        LOGGER.info(String.format("%s; CMPSCN; Companion took a scan (id, target, agent, detail, height, takenAt, visible, detections); %s; %s; %s; %s; %s; %s; %s; %s;",
                simulator.getState().getTime(), s.id, s.target, s.agent, s.request.get("detail"), s.request.get("height"),
                s.request.get("time"), visible, s.detections.size()));
    }

    /** The styles of picture a live view can have, and where its camera can sit. The first of each is the usual one. */
    public static final List<String> MODES = List.of("ordinary", "thermal", "thermal-black", "night"), VIEWS = List.of("nose", "chase", "cockpit", "down");

    /**
     * What somebody wants to see through a vehicle's camera.
     *
     * @param tilt  degrees below level
     * @param mode  one of MODES; anything else is the ordinary picture
     * @param view  one of VIEWS; anything else is the camera under the nose
     * @param small a quarter of the picture, for a view shown beside the main one
     * @param light a searchlight under the drone, for the night
     */
    public record Look(double tilt, String mode, String view, boolean small, boolean light, double pan, double zoom) {
        public Look {
            mode = mode != null && MODES.contains(mode) ? mode : MODES.get(0);
            view = view != null && VIEWS.contains(view) ? view : VIEWS.get(0);
            pan = Double.isFinite(pan) ? Math.max(-180, Math.min(180, pan)) : 0;
            zoom = Double.isFinite(zoom) ? Math.max(1, Math.min(30, zoom)) : 1;
        }

        public Look(double tilt, String mode, String view, boolean small, boolean light) {
            this(tilt, mode, view, small, light, 0, 1);
        }

        public Look(double tilt) {
            this(tilt, null, null, false, false);
        }

        /** The same camera for a view beside the main one: it looks ahead, and isn't zoomed in. */
        public Look smaller() {
            return new Look(tilt, mode, view, true, false);
        }

        /** @param pan degrees the camera is turned to the right of the way the vehicle points; @param zoom 1 to 8 times */
        public Look turned(double pan, double zoom) {
            return new Look(tilt, mode, view, small, light, pan, zoom);
        }
    }

    /**
     * Somebody is looking through this vehicle's camera: called several times a second for as long as they are.
     *
     * @return 1 when a frame can be shown, or 0 when there is no companion or its frames have stopped
     */
    public synchronized int watch(String agent, Look look) {
        return watch(agent, agent, look);
    }

    /** As above for a further camera on the same vehicle, such as a thermal one beside the main one: its id is "<vehicle>~<name>". */
    public synchronized int watch(String id, String agent, Look look) {
        if (!isConnected()) return 0;
        Camera c = cameras.computeIfAbsent(id, a -> new Camera());
        c.agent = agent;
        if (c.look == null || !c.look.mode.equals(look.mode) || !c.look.view.equals(look.view))
            LOGGER.info(String.format("%s; CMPCAM; Live view changed (agent, style, camera); %s; %s; %s;", simulator.getState().getTime(), agent, look.mode, look.view));
        c.look = look;
        c.pilot = false;
        c.wanted = now();
        return shown(c) != null ? 1 : 0;
    }

    /** The vehicles whose cameras can be looked through: those of the recorded flight that is open, or else the mission's. */
    private Map<String, String> watchable() {
        Map<String, String> m = simulator.getReplayController().vehicles();
        if (m != null) return m;
        m = new LinkedHashMap<>();
        State state = simulator.getState();
        synchronized (state.getAgents()) {
            for (Agent a : state.getAgents()) if (!(a instanceof Hub)) m.put(a.getId(), kind(a));
        }
        return m;
    }

    /** For the camera wall: whether a companion is there, and whose cameras there are. */
    public Map<String, Object> wall() {
        Map<String, String> all = watchable();
        Map<String, Object> m = status();
        List<Map<String, Object>> vehicles = new ArrayList<>();
        all.forEach((id, kind) -> vehicles.add(Map.of("id", id, "kind", kind)));
        m.put("vehicles", vehicles);
        m.put("views", VIEWS);
        m.put("modes", MODES);
        m.put("byDistance", linkByDistance);
        return m;
    }

    /**
     * For the hub screen: where the hub is, and every vehicle with what the hub knows of it, including how far away it
     * is and how good its link is by the rule of distance (whether or not that rule is switched on for the pictures).
     */
    public Map<String, Object> hub() {
        Map<String, Object> m = status();
        State state = simulator.getState();
        Coordinate hub = state.getHubLocation();
        List<Map<String, Object>> vehicles = new ArrayList<>();
        if (hub != null) {
            m.put("hub", at(hub));
            List<Agent> agents;
            synchronized (state.getAgents()) {
                agents = new ArrayList<>(state.getAgents());
            }
            for (Agent a : agents) {
                if (a instanceof Hub) continue;
                Map<String, Object> v = vehicle(a);
                v.put("distance", Math.round(a.getCoordinate().getDistance(hub)));
                v.put("battery", a.getBattery());
                v.put("speed", a.getSpeed());
                v.put("task", a.getAllocatedTaskId());
                v.put("working", a.isWorking());
                v.put("contact", !a.isTimedOut());
                v.put("link", Math.round(qualityOf(a.getId()) * 100) / 100.0);
                vehicles.add(v);
            }
        }
        m.put("vehicles", vehicles);
        m.put("byDistance", linkByDistance);
        m.put("time", state.getTime());
        return m;
    }

    /**
     * A page wants the view from a vehicle: {agent, tilt, mode, view, pan, zoom, small, light}. Asked again a few times a second
     * for as long as it is wanted.
     *
     * @return whether a frame can be shown yet
     */
    public boolean look(Map<?, ?> body) throws Refused {
        String agent = String.valueOf(body.get("agent"));
        Map<String, String> all = watchable();
        boolean hub = agent.equals(HUB) && simulator.getState().getHubLocation() != null;
        if (!hub && !all.containsKey(agent)) throw new Refused(404, "No such vehicle");
        String aim = hub && body.get("aim") != null && all.containsKey(String.valueOf(body.get("aim"))) ? String.valueOf(body.get("aim")) : null;
        double tilt = body.get("tilt") instanceof Number n && Double.isFinite(n.doubleValue()) ? Math.max(0, Math.min(89, n.doubleValue())) : 25;
        Look look = new Look(tilt, String.valueOf(body.get("mode")), String.valueOf(body.get("view")), Boolean.TRUE.equals(body.get("small")), Boolean.TRUE.equals(body.get("light")))
                .turned(body.get("pan") instanceof Number n ? n.doubleValue() : 0, body.get("zoom") instanceof Number n ? n.doubleValue() : 1);
        // A vehicle's camera zooms up to 8 times; the one on the hub's mast is a long lens, up to 30
        if (!agent.equals(HUB) && look.zoom() > 8) look = look.turned(look.pan(), 8);
        // A further camera on the same vehicle: {id: "<vehicle>~<name>"}
        String id = body.get("id") == null ? agent : String.valueOf(body.get("id"));
        if (!id.equals(agent) && !(id.startsWith(agent + "~") && id.length() <= agent.length() + 24)) throw new Refused(400, "A further camera's id is the vehicle's, a ~ and a short name");
        synchronized (this) {
            Camera c = cameras.get(id);
            // Somebody flying this vehicle by hand chooses its camera: the wall shows what they see
            if (c != null && c.pilot && now() - c.wanted < CAMERA_MS) return shown(c) != null;
            boolean frame = watch(id, agent, look) > 0;
            if (cameras.get(id) != null) cameras.get(id).aim = aim;
            return frame;
        }
    }

    /** As watch, for the one who is flying the vehicle: their choice of camera wins over a page that only watches. */
    public synchronized int watchAsPilot(String agent, Look look) {
        int frames = watch(agent, look);
        Camera c = cameras.get(agent);
        if (c != null) c.pilot = true;
        return frames;
    }

    /** A frame of a live view: {picture: base64 JPEG or PNG}. Only the newest is kept. */
    public void frame(String t, String agent, Map<?, ?> body) throws Refused {
        // The picture is unpacked before anything else waits for it
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(String.valueOf(body.get("picture")));
        } catch (IllegalArgumentException e) {
            throw new Refused(400, "The picture must be base64");
        }
        String type = typeOf(bytes);
        synchronized (this) {
            frame(t, agent, body, bytes, type);
            notifyAll();
        }
    }

    private void frame(String t, String agent, Map<?, ?> body, byte[] bytes, String type) throws Refused {
        check(t);
        Camera c = cameras.get(agent);
        if (c == null || now() - c.wanted >= CAMERA_MS) throw new Refused(404, "Nobody is looking through that camera");
        if (type == null) throw new Refused(400, "The picture must be a JPEG or a PNG");
        if (bytes.length > MAX_FRAME_BYTES) throw new Refused(413, "The frame is over 1 MB");
        // A poor radio link, when the scenario asks for one or the vehicle is far from the hub: some frames never arrive,
        // and no more than so many a second
        double loss = Math.max(linkLoss, lossAt(c.quality));
        long gap = Math.max(linkGapMs, c.quality < 1 ? Math.round(1000 / rateAt(c.quality)) - 5 : 0);
        if ((loss > 0 && linkChance.nextDouble() < loss) || (gap > 0 && now() - c.kept < gap)) {
            c.lost++;
            return;
        }
        Frame f = new Frame();
        f.picture = bytes;
        f.type = type;
        // Where the frame was drawn from, which is a little behind where the drone is by now: the page draws its labels from this
        String[] keys = {"lat", "lng", "height", "heading", "tilt"};
        StringBuilder from = new StringBuilder();
        for (String k : keys) if (body.get(k) instanceof Number n && Double.isFinite(n.doubleValue())) from.append(from.isEmpty() ? "" : ",").append(n.doubleValue());
        f.from = from.toString().split(",").length == keys.length ? from.toString() : null;
        // A sixth number when the picture is wider or narrower than usual: degrees from side to side
        if (f.from != null && body.get("fov") instanceof Number n && n.doubleValue() >= 10 && n.doubleValue() <= 170) f.from += "," + n.doubleValue();
        // And a seventh when the camera leans: degrees, right side down
        if (f.from != null && body.get("roll") instanceof Number n && Math.abs(n.doubleValue()) <= 180) f.from += (f.from.split(",").length == keys.length ? ",70," : ",") + n.doubleValue();
        // And the other vehicles in it, as id,lat,lng,height;... with the ids encoded as in an address
        StringBuilder seen = new StringBuilder();
        if (body.get("seen") instanceof List<?> all) for (Object o : all) {
            if (seen.length() > MAX_SEEN || !(o instanceof Map<?, ?> v) || v.get("id") == null) continue;
            if (!(v.get("lat") instanceof Number lat && v.get("lng") instanceof Number lng && v.get("height") instanceof Number height)) continue;
            seen.append(seen.isEmpty() ? "" : ";").append(URLEncoder.encode(String.valueOf(v.get("id")), StandardCharsets.UTF_8))
                    .append(',').append(lat.doubleValue()).append(',').append(lng.doubleValue()).append(',').append(height.doubleValue());
        }
        f.seen = seen.isEmpty() ? null : seen.toString();
        f.taken = c.kept = now();
        f.seq = ++c.seq;
        if (body.get("ms") instanceof Number n && n.doubleValue() >= 0 && n.doubleValue() < 60000) f.ms = n.longValue();
        c.arrived.add(new long[]{f.taken, bytes.length});
        while (c.arrived.size() > 1 && f.taken - c.arrived.peekFirst()[0] > 2000) c.arrived.removeFirst();
        c.frames.add(f);
        while (c.frames.size() > MAX_HELD) c.frames.remove(0);
    }

    /** The newest frame that has had time to come down the link, or null when there is none that is fresh. */
    private Frame shown(Camera c) {
        if (c == null) return null;
        long due = now() - Math.max(linkDelayMs, delayAt(c.quality));
        while (c.frames.size() > 1 && c.frames.get(1).taken <= due) c.frames.remove(0);
        Frame f = c.frames.isEmpty() ? null : c.frames.get(0);
        return f == null || f.taken > due || due - f.taken >= CAMERA_MS ? null : f;
    }

    /** @return {type, bytes, "lat,lng,height,heading,tilt" or null, "id,lat,lng,height;..." or null} of the newest frame, or null when there is none that is fresh */
    public synchronized Object[] newestFrame(String agent) {
        Frame f = shown(cameras.get(agent));
        return f == null ? null : new Object[]{f.type, f.picture, f.from, f.seen};
    }

    /**
     * Frames newer than the page has, for several cameras in one answer, so that a page needs one connection for all its
     * pictures. Waits a little for one to arrive when there is none yet.
     *
     * @param have for each camera wanted, the number of the last frame the page got (0 for none)
     * @param wait the longest to wait, in milliseconds
     */
    public synchronized List<Sent> frames(Map<String, Long> have, long wait) {
        long until = now() + Math.max(0, Math.min(2000, wait));
        List<Sent> out = new ArrayList<>();
        while (true) {
            for (Map.Entry<String, Long> e : have.entrySet()) {
                Camera c = cameras.get(e.getKey());
                Frame f = shown(c);
                if (f == null || f.seq == e.getValue()) continue;
                Map<String, Object> about = new LinkedHashMap<>();
                about.put("id", e.getKey());
                about.put("seq", f.seq);
                about.put("type", f.type);
                about.put("bytes", f.picture.length);
                if (f.from != null) about.put("view", f.from);
                if (f.seen != null) about.put("seen", f.seen);
                // For the diagnostics: how old the picture is by now, and what came down the link in the last two seconds
                about.put("age", now() - f.taken + Math.max(0, f.ms));
                if (f.ms >= 0) about.put("made", f.ms);
                long span = c.arrived.size() < 2 ? 0 : c.arrived.peekLast()[0] - c.arrived.peekFirst()[0], sum = 0;
                for (long[] a : c.arrived) sum += a[1];
                if (span > 0) {
                    about.put("rate", Math.round((c.arrived.size() - 1) * 10000.0 / span) / 10.0);
                    about.put("kbps", Math.round((sum - c.arrived.peekFirst()[1]) * 8.0 / span));
                }
                about.put("lost", c.lost);
                if (c.quality < 1) about.put("quality", Math.round(c.quality * 100) / 100.0);
                about.put("style", c.look.mode);
                about.put("camera", c.look.view);
                out.add(new Sent(e.getKey(), f.type, f.picture, about));
            }
            long left = until - now();
            if (!out.isEmpty() || left <= 0) return out;
            try {
                // A frame that waits out a slow link becomes due without anything arriving
                wait(Math.min(left, 40));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return out;
            }
        }
    }

    /**
     * A first, simple rule for pictures from far away, to be revised: the link is as good as can be within a third of the
     * range from the hub and falls evenly to a tenth at the range; beyond it, a twentieth. The range is the scenario's
     * communicationRange, and FEED_RANGE at least. Off unless a page switches it on.
     */
    private double qualityOf(String agent) {
        State state = simulator.getState();
        Agent a = state.getAgent(agent);
        Coordinate hub = state.getHubLocation();
        if (a == null || hub == null || a instanceof Hub) return 1;
        double range = Math.max(state.getCommunicationRange(), FEED_RANGE), d = a.getCoordinate().getDistance(hub) / range;
        return d <= 1 / 3.0 ? 1 : d >= 1 ? 0.05 : 1 - 0.9 * (d - 1 / 3.0) / (2 / 3.0);
    }

    /** By the same rule: the most pictures a second, the share lost, and the delay in milliseconds at a quality. */
    private static double rateAt(double quality) {
        return 2 + 18 * quality;
    }

    private static double lossAt(double quality) {
        return quality >= 1 ? 0 : 0.4 * (1 - quality) * (1 - quality);
    }

    private static long delayAt(double quality) {
        return quality >= 1 ? 0 : Math.round(500 * (1 - quality));
    }

    /** Switches the rule of distance on or off for every live view. */
    public synchronized boolean setLinkByDistance(boolean on) {
        if (on != linkByDistance)
            LOGGER.info(String.format("%s; CMPLNK; Pictures from far away come down a poorer link (on); %s;", simulator.getState().getTime(), on));
        linkByDistance = on;
        if (!on) cameras.values().forEach(c -> c.quality = 1);
        return on;
    }

    /**
     * How good the link is that live views come down: for studies of flying by hand over a poor one.
     *
     * @param delay seconds each frame is held back, 0 to 3
     * @param rate  the most frames a second that get through, 1 to 30, or 0 for all of them
     * @param loss  the share of frames that never arrive, 0 to 0.9
     */
    public synchronized void setLink(double delay, double rate, double loss) {
        linkDelayMs = Math.round(Math.max(0, Math.min(3, delay)) * 1000);
        linkGapMs = rate <= 0 ? 0 : Math.round(1000 / Math.max(1, Math.min(30, rate))) - 5;      // a little under, or steady frames just miss
        linkLoss = Math.max(0, Math.min(0.9, loss));
        linkChance = new Random(1);
        cameras.values().forEach(c -> c.frames.clear());
        if (linkDelayMs > 0 || linkGapMs > 0 || linkLoss > 0)
            LOGGER.info(String.format("%s; CMPLNK; Live views come down a poor link (delay s, most frames a second, share lost); %s; %s; %s;",
                    simulator.getState().getTime(), linkDelayMs / 1000.0, rate <= 0 ? "all" : String.valueOf(Math.max(1, Math.min(30, rate))), linkLoss));
    }

    /** Whether a scan that is due should wait a little longer for its picture. */
    public synchronized boolean isWaitingFor(String target, boolean deep) {
        Scan s = find(target, deep);
        return s != null && s.picture == null && isConnected() && now() - s.asked < PICTURE_WAIT_MS;
    }

    /** @return the path the browser loads the picture from, or null when the scenario's own image is to be used */
    public synchronized String pictureFor(String target, boolean deep) {
        Scan s = find(target, deep);
        return s == null || s.picture == null ? null : PATH + s.id;
    }

    public synchronized byte[] picture(String id) {
        Scan s = scans.get(id);
        return s == null ? null : s.picture;
    }

    public synchronized String pictureType(String id) {
        Scan s = scans.get(id);
        return s == null ? null : s.type;
    }

    /** What the operator may know about a picture, or null. */
    public synchronized Map<String, Object> about(String id) {
        Scan s = scans.get(id);
        if (s == null || s.picture == null) return null;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("by", name);
        m.put("agent", s.agent);
        m.put("height", s.request.get("height"));
        m.put("time", s.request.get("time"));
        m.put("detections", s.detections);
        return m;
    }

    private Scan find(String target, boolean deep) {
        for (Scan s : scans.values()) if (s.deep == deep && s.target.equals(target)) return s;
        return null;
    }

    private void check(String t) throws Refused {
        if (token == null || !token.equals(t)) throw new Refused(401, "Connect first");
        lastSeen = now();
    }

    private static Map<String, Object> at(Coordinate c) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (c == null) return m;
        m.put("lat", c.getLatitude());
        m.put("lng", c.getLongitude());
        return m;
    }

    private static String typeOf(byte[] b) {
        if (b.length > 3 && (b[0] & 0xff) == 0xff && (b[1] & 0xff) == 0xd8 && (b[2] & 0xff) == 0xff) return "image/jpeg";
        if (b.length > 8 && (b[0] & 0xff) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return "image/png";
        return null;
    }

    /** Boxes in the viewer's format; anything else is left out. */
    static List<Map<String, Object>> detections(Object json) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (!(json instanceof List<?> list)) return out;
        for (Object o : list) {
            if (out.size() >= 100 || !(o instanceof Map<?, ?> d) || !(d.get("box") instanceof List<?> box) || box.size() != 4
                    || !box.stream().allMatch(v -> v instanceof Number n && n.doubleValue() >= 0 && n.doubleValue() <= 1)) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("label", clean(d.get("label"), 40, "object"));
            if (d.get("score") instanceof Number n) m.put("score", n.doubleValue());
            m.put("box", box);
            out.add(m);
        }
        return out;
    }

    private static String clean(Object o, int max, String otherwise) {
        String s = o == null ? "" : String.valueOf(o).replaceAll("[;\\r\\n]", " ").strip();
        return s.isEmpty() ? otherwise : s.length() > max ? s.substring(0, max) : s;
    }
}

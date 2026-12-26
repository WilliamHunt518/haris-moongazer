package server.controller;

import server.HostedMode;
import server.Simulator;
import server.controller.CompanionController.Refused;
import server.model.agents.Agent;
import server.model.agents.AgentReal;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Watching a kept flight again in the 3D companion (docs/recorded-flights.md).
 *
 * <p>While a flight is open, the companion is told where its vehicles were instead of where the mission's are, and so
 * draws the flight from any angle. That is all a replay does. It reads a file and answers the companion and the
 * Recorded flights page: it never touches the mission, its vehicles or their tasks, and it has no way to the vehicle
 * gateway, so nothing of it can reach a real drone. And the 3D view belongs to a real drone that is in the air: a flight
 * can't be opened then, and an open one closes.
 *
 * <p>Flights come from three places: missions that {@link FlightRecorder} kept and paths flown with the remote, both in
 * {@code local-data} on this computer, and examples of simulated flights in {@code web/recordings}.
 */
public class ReplayController extends AbstractController {

    static final List<Double> SPEEDS = List.of(0.25, 0.5, 1.0, 2.0, 5.0, 10.0, 30.0);
    private static final int TRACK_POINTS = 800;       // of one vehicle, for the page's drawing
    private static final int PATH_POINTS = 2000;       // of one vehicle, for the companion's line in the air

    private File flights, paths, examples = new File("web/recordings");
    private final Map<String, Object[]> summaries = new HashMap<>();      // id -> {modified, length, summary}

    private Recording open;
    private String openId, follow;
    private double at, speed = 1;
    private boolean playing;
    private long stamp;

    public ReplayController(Simulator simulator) {
        super(simulator, ReplayController.class.getName());
        File recorded = FlightRecorder.defaultFolder();
        setFolders(recorded, new File(new File(recorded.getParentFile(), "missions"), "paths"), examples);
    }

    synchronized void setFolders(File flights, File paths, File examples) {
        this.flights = flights;
        this.paths = paths;
        this.examples = examples;
        summaries.clear();
    }

    long now() {
        return System.currentTimeMillis();
    }

    // ----- Which flights there are -----

    private Map<String, File> files() {
        Map<String, File> all = new LinkedHashMap<>();
        File writing = simulator.getFlightRecorder().writing();
        add(all, "flight", flights, ".jsonl", writing);
        add(all, "path", paths, ".json", null);
        add(all, "example", examples, ".jsonl", null);
        return all;
    }

    private static void add(Map<String, File> all, String kind, File folder, String ending, File except) {
        File[] files = folder == null ? null : folder.listFiles((d, n) -> n.endsWith(ending));
        if (files == null) return;
        for (File f : files) if (f.isFile() && !f.equals(except)) all.put(kind + "/" + f.getName(), f);
    }

    private static Recording read(String id, File file) throws IOException {
        Recording r = id.startsWith("path/") ? Recording.readPath(file) : Recording.read(file);
        if (id.startsWith("example/")) r.source = "example";
        return r;
    }

    /** Every flight that can be watched, newest first. A file that can't be read is left out. */
    public synchronized List<Map<String, Object>> list() {
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, File> files = files();
        summaries.keySet().retainAll(files.keySet());
        files.forEach((id, file) -> {
            Object[] known = summaries.get(id);
            if (known == null || (long) known[0] != file.lastModified() || (long) known[1] != file.length()) {
                Map<String, Object> summary = null;
                try {
                    Recording r = read(id, file);
                    if (!r.tracks.isEmpty() && r.duration > 0) summary = summary(id, r);
                } catch (IOException | RuntimeException e) {
                    // not a flight
                }
                summaries.put(id, known = new Object[]{file.lastModified(), file.length(), summary});
            }
            if (known[2] != null) out.add((Map<String, Object>) known[2]);
        });
        out.sort(Comparator.comparing((Map<String, Object> m) -> "example".equals(m.get("source")))
                .thenComparing(m -> -((Number) m.get("started")).longValue()));
        return out;
    }

    private static Map<String, Object> summary(String id, Recording r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("name", r.name);
        m.put("source", r.source);
        m.put("started", r.started);
        m.put("duration", r.duration);
        m.put("vehicles", r.tracks.size());
        m.put("real", r.hasReal());
        m.put("metres", r.tracks.values().stream().mapToDouble(Recording::length).max().orElse(0));
        if (r.terrain != null) m.put("terrain", r.terrain);
        return m;
    }

    // ----- Watching one -----

    /** A real drone that is flying now: the 3D view is its, and no replay takes it away. */
    private String flyingNow() {
        List<Agent> agents;
        synchronized (simulator.getState().getAgents()) {
            agents = new ArrayList<>(simulator.getState().getAgents());
        }
        for (Agent a : agents)
            if (a instanceof AgentReal r && List.of("flying", "returning", "rth", "landing").contains(r.getFlightState())) return a.getId();
        return null;
    }

    /** Whether a flight is open, without looking at anything else. */
    boolean isOpen() {
        return open != null;
    }

    /** The flight that the companion should be shown, or null for the mission itself. */
    synchronized Recording showing() {
        if (open != null && flyingNow() != null) shut("a real drone took off");
        return open;
    }

    public synchronized Map<String, Object> open(String id) throws Refused {
        if (HostedMode.enabled()) throw new Refused(403, "Not available in the online demo");
        String flying = flyingNow();
        if (flying != null) throw new Refused(409, flying + " is in the air. The 3D view stays with it until it has landed.");
        File file = files().get(String.valueOf(id));       // only a file that was listed, never a path from the request
        if (file == null) throw new Refused(404, "No such flight");
        Recording r;
        try {
            r = read(id, file);
        } catch (IOException | RuntimeException e) {
            throw new Refused(422, "That file can't be read as a flight");
        }
        if (r.tracks.isEmpty()) throw new Refused(422, "There are no vehicles in that flight");
        open = r;
        openId = id;
        follow = null;
        at = 0;
        playing = true;
        stamp = now();
        simulator.getCompanionController().showOther();
        LOGGER.info(String.format("%s; RPLON; Recorded flight opened (name, source, seconds, vehicles); %s; %s; %s; %s;",
                simulator.getState().getTime(), r.name.replace(';', ' '), r.source, Math.round(r.duration), r.tracks.size()));
        return status();
    }

    public synchronized Map<String, Object> close() {
        if (open != null) shut("closed");
        return status();
    }

    private void shut(String why) {
        open = null;
        openId = follow = null;
        playing = false;
        simulator.getCompanionController().showOther();
        LOGGER.info(String.format("%s; RPLOFF; Recorded flight closed (why); %s;", simulator.getState().getTime(), why));
    }

    /** Seconds into the flight. Playing stops at the end. */
    synchronized double time() {
        if (open == null) return 0;
        if (playing) {
            long now = now();
            at = Math.min(open.duration, at + (now - stamp) / 1000.0 * speed);
            stamp = now;
            if (at >= open.duration) playing = false;
        }
        return at;
    }

    /**
     * Play, pause, move to a moment, or change the speed: whichever of {playing, t, speed, follow} the body has.
     * "follow" names the vehicle that the companion's window should stay with, and anything else lets it go.
     */
    public synchronized Map<String, Object> set(Map<?, ?> body) throws Refused {
        if (showing() == null) throw new Refused(409, "No flight is open");
        time();
        if (body.get("t") instanceof Number t && Double.isFinite(t.doubleValue())) at = Math.max(0, Math.min(open.duration, t.doubleValue()));
        if (body.get("speed") instanceof Number s) {
            if (!SPEEDS.contains(s.doubleValue())) throw new Refused(400, "The speed must be one of " + SPEEDS);
            speed = s.doubleValue();
        }
        if (body.containsKey("follow")) follow = body.get("follow") instanceof String f && open.tracks.containsKey(f) ? f : null;
        if (body.get("playing") instanceof Boolean p) {
            if (p && at >= open.duration) at = 0;       // play at the end starts again
            playing = p;
        }
        stamp = now();
        return status();
    }

    /** For the page: what is open and where every vehicle in it is now. */
    public synchronized Map<String, Object> status() {
        Map<String, Object> m = new LinkedHashMap<>();
        Recording r = showing();
        CompanionController companion = simulator.getCompanionController();
        m.put("companion", companion.status());
        String flying = flyingNow();
        if (flying != null) m.put("flying", flying);
        if (r == null) return m;
        double t = time();
        m.put("open", openId);
        m.put("name", r.name);
        m.put("source", r.source);
        m.put("started", r.started);
        m.put("duration", r.duration);
        m.put("t", t);
        m.put("playing", playing);
        m.put("speed", speed);
        m.put("vehicles", r.at(t));
        if (follow != null) m.put("follow", follow);
        if (r.terrain != null) m.put("terrain", r.terrain);
        return m;
    }

    /** For the page's drawing: each vehicle's way as [seconds, lat, lng, height], thinned evenly. */
    public synchronized Map<String, Object> tracks() throws Refused {
        Recording r = showing();
        if (r == null) throw new Refused(409, "No flight is open");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("open", openId);
        if (r.centre != null) m.put("centre", Map.of("lat", r.centre[0], "lng", r.centre[1]));
        List<Map<String, Object>> all = new ArrayList<>();
        for (Recording.Track track : r.tracks.values()) {
            int step = Math.max(1, (int) Math.ceil(track.points.size() / (double) TRACK_POINTS));
            List<double[]> points = new ArrayList<>();
            for (int i = 0; i < track.points.size(); i += step) points.add(java.util.Arrays.copyOf(track.points.get(i), 4));
            if ((track.points.size() - 1) % step != 0) points.add(java.util.Arrays.copyOf(track.points.get(track.points.size() - 1), 4));
            all.add(Map.of("id", track.id, "kind", track.kind, "real", track.real, "points", points));
        }
        m.put("tracks", all);
        return m;
    }

    /** @return the ids and kinds of the open flight's vehicles, or null when no flight is open */
    public synchronized Map<String, String> vehicles() {
        Recording r = showing();
        if (r == null) return null;
        Map<String, String> m = new LinkedHashMap<>();
        r.tracks.values().forEach(track -> m.put(track.id, track.kind));
        return m;
    }

    /** The page wants the companion's view from one of the flight's vehicles. @return whether a frame can be shown */
    public synchronized boolean look(Map<?, ?> body) throws Refused {
        Recording r = showing();
        if (r == null) throw new Refused(409, "No flight is open");
        String agent = String.valueOf(body.get("agent"));
        if (!r.tracks.containsKey(agent)) throw new Refused(404, "No such vehicle in this flight");
        double tilt = body.get("tilt") instanceof Number n ? Math.max(0, Math.min(89, n.doubleValue())) : 25;
        return simulator.getCompanionController().watch(agent, new CompanionController.Look(tilt, String.valueOf(body.get("mode")), String.valueOf(body.get("view")), false, false)) > 0;
    }

    // ----- What the companion is told -----

    /** In place of the mission's world. */
    synchronized Map<String, Object> world(int mission) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mission", mission);
        m.put("name", "Recorded: " + open.name);
        m.put("centre", place(open.centre));
        m.put("hub", place(open.hub != null ? open.hub : open.centre));
        m.put("terrain", open.terrain);
        if (open.conditions != null) m.put("conditions", open.conditions);
        if (open.camera != null) m.put("camera", open.camera);
        m.put("targets", open.targets);
        m.put("recorded", true);
        // Each vehicle's whole way, for a line in the air. Heights are as recorded: above the ground, or above take-off for a real drone
        List<Map<String, Object>> paths = new ArrayList<>();
        for (Recording.Track track : open.tracks.values()) {
            int step = Math.max(1, (int) Math.ceil(track.points.size() / (double) PATH_POINTS));
            List<Map<String, Object>> points = new ArrayList<>();
            // Every few points, and always the last one
            for (int i = 0; i < track.points.size(); i += step == 1 ? 1 : (i + step < track.points.size() ? step : Math.max(1, track.points.size() - 1 - i))) {
                double[] p = track.points.get(i);
                Map<String, Object> point = new LinkedHashMap<>();
                point.put("lat", p[1]);
                point.put("lng", p[2]);
                point.put("height", p[3]);
                point.put("t", p[0]);
                points.add(point);
            }
            paths.add(Map.of("agent", track.id, "points", points));
        }
        m.put("paths", paths);
        return m;
    }

    /** In place of the mission's moving parts. There are no scans to take: those pictures were taken at the time. */
    synchronized void update(Map<String, Object> m) {
        double t = time();
        m.put("time", t);
        m.put("speed", speed);
        m.put("running", playing);
        m.put("vehicles", open.at(t));
        m.put("targets", open.targets.size());
        m.put("scans", List.of());
        m.put("recorded", true);
        if (follow != null) m.put("follow", follow);
    }

    private static Map<String, Object> place(double[] p) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (p != null) {
            m.put("lat", p[0]);
            m.put("lng", p[1]);
        }
        return m;
    }
}

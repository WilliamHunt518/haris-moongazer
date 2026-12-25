package server.controller;

import com.google.gson.Gson;
import server.HostedMode;
import server.Simulator;
import server.model.Coordinate;
import server.model.State;
import server.model.agents.Agent;
import server.model.agents.AgentReal;
import server.model.agents.Hub;
import server.model.target.AdjustableTarget;
import server.model.target.Target;

import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Logger;

/**
 * Keeps where every vehicle was during a mission, so that it can be watched again (docs/recorded-flights.md).
 *
 * <p>Twice per simulated second it writes a line with the vehicles that have moved since the line before. The file goes to
 * {@code local-data/flights}, on this computer only and never in git, because a mission with a real drone in it holds
 * where the person was. Missions of simulated drones are tidied up: only the newest {@link #KEPT} stay. One with a real
 * vehicle in it is never deleted by HARIS, and its name ends in "-real".
 *
 * <p>It only reads the mission. It is off in the online demo, and with {@code HARIS_RECORD_FLIGHTS=0}.
 */
public class FlightRecorder {

    static final double EVERY = 0.5;          // simulated seconds between two lines
    static final double SHORTEST = 10;        // a mission shorter than this isn't worth keeping
    static final int KEPT = 40;
    static final String REAL = "-real";
    private static final Logger LOGGER = Logger.getLogger(FlightRecorder.class.getName());

    private final Simulator simulator;
    private final Gson gson = new Gson();
    private File folder = defaultFolder();
    private boolean on = !"0".equals(System.getenv("HARIS_RECORD_FLIGHTS")) && !"false".equalsIgnoreCase(System.getenv("HARIS_RECORD_FLIGHTS"));

    private File file;
    private BufferedWriter out;
    private double first, last, lastWritten;
    private boolean real;
    private final Map<String, double[]> written = new HashMap<>();

    public FlightRecorder(Simulator simulator) {
        this.simulator = simulator;
    }

    /** local-data sits next to server/ in a checkout; HARIS_LOCAL_DATA moves it. */
    static File defaultFolder() {
        String env = System.getenv("HARIS_LOCAL_DATA");
        File base = env != null && !env.isBlank() ? new File(env) : new File(new File("..", "tools").isDirectory() ? "../local-data" : "local-data");
        return new File(base, "flights");
    }

    synchronized void setFolder(File folder) {
        this.folder = folder;
        this.on = true;
    }

    synchronized File getFolder() {
        return folder;
    }

    /** The file being written now, which isn't offered for watching until it is finished. */
    synchronized File writing() {
        return file;
    }

    /** Once per step of the mission. A failure to write ends the recording and never the mission. */
    public synchronized void tick() {
        if (!on || HostedMode.enabled()) return;
        State state = simulator.getState();
        double t = state.getTime();
        if (out != null && t - last < EVERY - 1e-9) return;
        try {
            List<Agent> agents;
            synchronized (state.getAgents()) {
                agents = new ArrayList<>(state.getAgents());
            }
            agents.removeIf(a -> a instanceof Hub);
            if (out == null) {
                if (agents.isEmpty()) return;
                start(state, t);
            }
            Map<String, Object> vehicles = new LinkedHashMap<>();
            Map<String, double[]> seen = new HashMap<>();
            for (Agent a : agents) {
                Coordinate c = a.getCoordinate();
                if (c == null) continue;
                double[] now = {c.getLatitude(), c.getLongitude(), CompanionController.height(a), ((a.getHeading() % 360) + 360) % 360};
                seen.put(a.getId(), now);
                double[] before = written.get(a.getId());
                if (before != null && Arrays.equals(before, now)) continue;
                List<Object> p = new ArrayList<>(List.of(round(now[0], 7), round(now[1], 7), round(now[2], 2), round(now[3], 1)));
                if (before == null) {
                    p.add(CompanionController.kind(a));
                    p.add(a instanceof AgentReal);
                    if (a instanceof AgentReal && !real) keepForGood();
                }
                vehicles.put(a.getId(), p);
            }
            List<String> gone = new ArrayList<>(written.keySet());
            gone.removeAll(seen.keySet());
            written.keySet().retainAll(seen.keySet());
            written.putAll(seen);
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("t", round(t, 3));
            if (!vehicles.isEmpty()) line.put("v", vehicles);
            if (!gone.isEmpty()) line.put("gone", gone);
            last = t;
            // A line with only the time is still worth a few bytes every ten seconds: it says how long the mission lasted
            if (vehicles.isEmpty() && gone.isEmpty() && Math.round(t / EVERY) % 20 != 0) return;
            out.write(gson.toJson(line));
            out.newLine();
            out.flush();
            lastWritten = t;
        } catch (IOException | RuntimeException e) {
            LOGGER.warning("The flight is no longer being recorded: " + e);
            shut();
            on = false;
        }
    }

    private void start(State state, double t) throws IOException {
        Files.createDirectories(folder.toPath());
        String scenario = String.valueOf(state.getGameId()).replaceAll("[^A-Za-z0-9]+", "-").replaceAll("^-|-$", "");
        String stem = new SimpleDateFormat("yyyy-MM-dd-HHmmss", Locale.ROOT).format(new Date()) + (scenario.isEmpty() ? "" : "-" + (scenario.length() > 40 ? scenario.substring(0, 40) : scenario));
        file = new File(folder, stem + ".jsonl");
        for (int n = 2; file.exists() || new File(folder, stem + REAL + ".jsonl").exists(); n++) file = new File(folder, (stem += "-" + n) + ".jsonl");
        Map<String, Object> head = new LinkedHashMap<>();
        head.put("harisFlight", 1);
        head.put("name", state.getGameId());
        head.put("started", System.currentTimeMillis());
        head.put("centre", at(state.getGameCentre()));
        head.put("hub", at(state.getHubLocation()));
        if (state.getTerrainFile() != null) head.put("terrain", state.getTerrainFile());
        if (state.getConditions() != null) head.put("conditions", state.getConditions());
        if (state.getCameraLook() != null) head.put("camera", state.getCameraLook());
        List<Map<String, Object>> targets = new ArrayList<>();
        synchronized (state.getTargets()) {
            for (Target target : state.getTargets()) {
                Map<String, Object> o = at(target.getCoordinate());
                if (o == null) continue;
                o.put("id", target.getId());
                if (target instanceof AdjustableTarget a) o.put("real", a.isReal());
                targets.add(o);
            }
        }
        head.put("targets", targets);
        out = Files.newBufferedWriter(file.toPath(), StandardCharsets.UTF_8);
        out.write(gson.toJson(head));
        out.newLine();
        first = lastWritten = t;
        real = false;
        written.clear();
    }

    /** A real vehicle is in it: from now on the file's name says so, and it is never tidied away. */
    private void keepForGood() throws IOException {
        real = true;
        out.close();
        File named = new File(folder, file.getName().replaceAll("\\.jsonl$", REAL + ".jsonl"));
        if (file.renameTo(named)) file = named;
        out = Files.newBufferedWriter(file.toPath(), StandardCharsets.UTF_8, StandardOpenOption.APPEND);
    }

    /** The mission is over or was reset. */
    public synchronized void finish() {
        if (out == null) return;
        File done = file;
        boolean keep = last - first >= SHORTEST || real;
        // If nothing moved at the end, the last line is older than the mission: say how long it really lasted
        try {
            if (keep && last > lastWritten) out.write(gson.toJson(Map.of("t", round(last, 3))) + System.lineSeparator());
        } catch (IOException e) {
            // the flight is a little shorter
        }
        shut();
        if (!keep) done.delete();
        tidy();
    }

    private void shut() {
        try {
            if (out != null) out.close();
        } catch (IOException e) {
            // nothing more can be done for it
        }
        out = null;
        file = null;
        written.clear();
    }

    private void tidy() {
        File[] files = folder.listFiles((d, n) -> n.endsWith(".jsonl") && !n.endsWith(REAL + ".jsonl"));
        if (files == null || files.length <= KEPT) return;
        Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
        for (int i = KEPT; i < files.length; i++) files[i].delete();
    }

    private static Map<String, Object> at(Coordinate c) {
        if (c == null) return null;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("lat", c.getLatitude());
        m.put("lng", c.getLongitude());
        return m;
    }

    private static double round(double v, int places) {
        double f = Math.pow(10, places);
        return Math.round(v * f) / f;
    }
}

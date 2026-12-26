package server.controller;

import tool.GsonUtils;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Builds a place for the 3D companion from a point on the map (docs/places.md), by running
 * {@code tools/world/make_place.py}: the 2 km square around the point, with its roads, buildings, water, hills and
 * trees from open data, and a scenario to fly there. One at a time, in the background; about half a minute. A larger
 * square, up to 20 km, is built at coarser detail for fast aircraft, and takes a minute or two.
 *
 * The script needs Python 3 with the modules of {@code tools/world/requirements.txt}. Which Python: the environment
 * variable {@code HARIS_PYTHON}, or else the first of python3, python and py that answers.
 */
public class PlaceBuilder {

    /** What was asked can't be done; {@code status} is the HTTP status to answer with. */
    public static class Refused extends Exception {
        public final int status;

        public Refused(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    public static final String PYTHON_ENV_VAR = "HARIS_PYTHON";
    private static final Logger LOGGER = Logger.getLogger(PlaceBuilder.class.getName());
    private static final Pattern NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_-]{0,39}");
    private static final Pattern STEP = Pattern.compile("\\[(\\d+)/(\\d+)] (.*)");
    private static final long MINUTES_ALLOWED = 10;

    private final File web, root, script;
    private final List<String> pythons;
    private Map<String, Object> build;      // the build that is running, or the last one; null before the first

    public PlaceBuilder(String webRef) {
        this(new File(webRef).getAbsoluteFile(), null);
    }

    /** For tests: {@code python} is the command to run instead of looking for one. */
    PlaceBuilder(File web, List<String> python) {
        this.web = web;
        this.root = web.getParentFile() == null ? null : web.getParentFile().getParentFile();
        this.script = root == null ? null : new File(root, "tools/world/make_place.py");
        String own = System.getenv(PYTHON_ENV_VAR);
        this.pythons = python != null ? python : own != null && !own.isBlank() ? List.of(own) : List.of("python3", "python", "py");
    }

    /** For the page: whether places can be built here, those that have been, and how the newest build is doing. */
    public synchronized Map<String, Object> view() {
        Map<String, Object> out = new LinkedHashMap<>();
        boolean here = script != null && script.isFile();
        out.put("available", here);
        if (!here) out.put("why", "The place maker (tools/world/make_place.py) isn't beside this HARIS. It comes with the repository, not with the packaged server.");
        out.put("places", places());
        out.put("build", build == null ? null : new LinkedHashMap<>(build));
        return out;
    }

    /** The places built so far, by name. Each is what the script said of it, and whether its files are still there. */
    private List<Object> places() {
        List<Object> out = new ArrayList<>();
        File[] files = new File(web, "terrain/places").listFiles((d, n) -> n.endsWith(".about.json"));
        if (files == null) return out;
        Arrays.sort(files);
        for (File f : files) {
            try {
                if (!(GsonUtils.fromJson(GsonUtils.readFile(f.getPath())) instanceof Map<?, ?> m) || !(m.get("name") instanceof String name)) continue;
                Map<String, Object> place = new LinkedHashMap<>();
                m.forEach((k, v) -> place.put(String.valueOf(k), v));
                if (!(m.get("scenario") instanceof String s) || !new File(web, "scenarios/" + s).isFile()) place.remove("scenario");
                place.put("in3d", root != null && new File(root, "local-data/world/" + name + "/place.bin").isFile());
                out.add(place);
            } catch (IOException | RuntimeException e) {
                // a file somebody changed by hand: left out
            }
        }
        return out;
    }

    /** Starts building. The answer comes at once; {@link #view()} says how it is going. */
    public synchronized void start(Map<?, ?> asked) throws Refused {
        if (script == null || !script.isFile()) throw new Refused(409, "The place maker isn't beside this HARIS");
        if (build != null && "running".equals(build.get("state"))) throw new Refused(409, "Still building " + build.get("name") + ": one place at a time");
        if (!(asked.get("name") instanceof String name) || !NAME.matcher(name).matches())
            throw new Refused(400, "A place's name starts with a letter and has up to 40 letters, digits, - and _");
        if (!(asked.get("lat") instanceof Double lat) || !(asked.get("lng") instanceof Double lng) || lat.isNaN() || lng.isNaN()
                || Math.abs(lat) > 80 || Math.abs(lng) > 180)
            throw new Refused(400, "Choose a point on the map first");
        int across = 2;
        if (asked.get("across") != null) {
            if (!(asked.get("across") instanceof Double a) || !List.of(2.0, 4.0, 10.0, 20.0).contains(a))
                throw new Refused(400, "A place is 2, 4, 10 or 20 km across");
            across = a.intValue();
        }
        final int km = across;
        if (new File(web, "terrain/" + name + ".geojson").isFile())
            throw new Refused(400, name + " is one of the places that come with HARIS: choose another name");
        Map<String, Object> mine = new LinkedHashMap<>();
        mine.put("name", name);
        mine.put("state", "running");
        mine.put("step", 0);
        mine.put("steps", 4);
        mine.put("text", "Starting");
        build = mine;
        Thread t = new Thread(() -> run(mine, name, lat, lng, km), "place-builder");
        t.setDaemon(true);
        t.start();
    }

    private void run(Map<String, Object> mine, String name, double lat, double lng, int across) {
        String python = findPython();
        if (python == null) {
            fail(mine, "Python 3 wasn't found on this computer. Install it, or set " + PYTHON_ENV_VAR + " to its path, and start HARIS again.");
            return;
        }
        Deque<String> last = new ArrayDeque<>();
        try {
            ProcessBuilder pb = new ProcessBuilder(python, script.getPath(), name, "--at", lat + "," + lng, "--across", String.valueOf(across),
                    "--web", web.getPath(), "--places", new File(root, "local-data/world").getPath());
            pb.redirectErrorStream(true);
            pb.environment().put("PYTHONIOENCODING", "utf-8");
            pb.environment().put("PYTHONUNBUFFERED", "1");
            Process p = pb.start();
            Thread watchdog = new Thread(() -> {
                try {
                    if (!p.waitFor(MINUTES_ALLOWED, TimeUnit.MINUTES)) p.destroyForcibly();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }, "place-builder-watchdog");
            watchdog.setDaemon(true);
            watchdog.start();
            Object result = null;
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                for (String line; (line = r.readLine()) != null; ) {
                    Matcher m = STEP.matcher(line);
                    if (m.matches()) {
                        synchronized (this) {
                            mine.put("step", Integer.parseInt(m.group(1)));
                            mine.put("steps", Integer.parseInt(m.group(2)));
                            mine.put("text", m.group(3));
                        }
                    } else if (line.startsWith("DONE ")) {
                        result = GsonUtils.fromJson(line.substring(5));
                    } else if (!line.isBlank()) {
                        last.addLast(line.strip());
                        if (last.size() > 4) last.removeFirst();
                    }
                }
            }
            int code = p.waitFor();
            watchdog.interrupt();
            if (code == 0 && result != null) {
                synchronized (this) {
                    mine.put("state", "done");
                    mine.put("result", result);
                }
                LOGGER.info("Built the place " + name + " at " + lat + ", " + lng);
            } else {
                fail(mine, why(last, python));
            }
        } catch (IOException | RuntimeException e) {
            fail(mine, "The place maker could not be run (" + e.getMessage() + ")");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            fail(mine, "Interrupted");
        }
    }

    /** The script's own last words, with what to do about the two things that usually go wrong. */
    private String why(Deque<String> last, String python) {
        String said = last.isEmpty() ? "It stopped without saying why." : last.peekLast();
        if (said.contains("ModuleNotFoundError") || said.contains("No module named"))
            return "Python is missing a module (" + said + "). Run once: " + python + " -m pip install -r tools/world/requirements.txt";
        if (said.contains("No Overpass server answered"))
            return "OpenStreetMap's servers didn't answer. They are busy at times: try again in a minute.";
        return said;
    }

    private synchronized void fail(Map<String, Object> mine, String why) {
        mine.put("state", "failed");
        mine.put("error", why);
        LOGGER.warning("Building the place " + mine.get("name") + " failed: " + why);
    }

    private String findPython() {
        for (String python : pythons) {
            try {
                Process p = new ProcessBuilder(python, "-c", "import sys; sys.exit(0 if sys.version_info >= (3, 8) else 1)").redirectErrorStream(true).start();
                p.getInputStream().readAllBytes();
                if (p.waitFor(20, TimeUnit.SECONDS) && p.exitValue() == 0) return python;
                p.destroyForcibly();
            } catch (IOException e) {
                // not installed under this name
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
        }
        return null;
    }
}

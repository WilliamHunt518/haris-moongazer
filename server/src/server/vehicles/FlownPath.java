package server.vehicles;

import server.model.Coordinate;
import tool.GsonUtils;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A path that a person has flown with the remote, for HARIS to fly again (docs/real-vehicles.md, "Repeat a path you have
 * flown"). It is recorded from the drone's reports while the pilot flies, or read out of the drone's own log by
 * tools/vehicles/flown_path.py, which writes the same file.
 *
 * <p>The point of it is that HARIS only flies where the drone has just been. So a stretch with no reports is never
 * filled in with a guess, the heights are the ones flown, and the way from the drone to the start is the pilot's.
 *
 * <p>Files are in {@code local-data/missions/paths}, on this computer only, because they hold where the person is.
 */
final class FlownPath {

    static final double FLOOR = 0.5;            // metres above take-off: lower than this counts as on the ground
    static final double LOWEST = 1;             // metres: anything flown lower is repeated at this height
    static final double LOW = 2;                // metres: a path with less than this under it gets a warning
    static final double SHORT = 5;              // metres: so does one so short that GPS wander matters
    static final double GAP_SECONDS = 1.5;      // this long without a new position is a gap worth telling
    static final double MAX_JUMP = 3;           // metres between two positions; further apart, nobody knows how it got there
    static final double STILL = 0.5;            // metres: the hover before and after the path is cut off to this, climb and landing included
    static final double[] SLACK = {0.3, 0.5, 0.75, 1.0};   // metres the thinned path may be from the flown one, smallest first
    static final double SAG = 0.3;              // metres the height may waver the other way during a climb from the ground or a landing
    static final double LANDING_DRIFT = 3;      // metres across that a landing or a climb may wander and still be one
    static final int MOST_WAYPOINTS = 99;
    static final int MOST_POINTS = 6000;        // about 25 minutes at four a second
    static final double SHORTEST = 1;           // metres

    /** One position: seconds from the start of the recording, latitude, longitude, metres above take-off. */
    record Point(double t, double lat, double lng, double alt) {
        Coordinate at() { return new Coordinate(lat, lng); }
    }

    String id = "", drone = "", source = "live";
    long recordedAt = System.currentTimeMillis();
    long flight;                                // the flight it was recorded on, as the gateway numbers them (when it was armed); 0 if not known
    final List<Point> points = new ArrayList<>();
    private List<Point> thinned;                // the waypoints, worked out when first asked for

    /** Adds a position. False if it is too old to be a new one, too low, or there are too many. */
    boolean add(double t, double lat, double lng, double alt) {
        if (alt < FLOOR && points.isEmpty()) return false;          // the climb to the first safe height isn't part of it
        if (points.size() >= MOST_POINTS) return false;
        Point last = points.isEmpty() ? null : points.get(points.size() - 1);
        if (last != null && t - last.t < 0.1) return false;
        points.add(new Point(t, lat, lng, alt));
        thinned = null;
        return true;
    }

    /**
     * How many points at the start (or, seen backwards, at the end) belong to the climb from the ground or the landing: from
     * the ground up for as long as the height keeps growing and it stays about over one spot. 0 if that end isn't near the ground.
     */
    private static int climb(List<Point> p) {
        if (p.isEmpty() || p.get(0).alt > LOWEST) return 0;
        int top = 0;
        for (int i = 1; i < p.size(); i++) {
            if (p.get(i).at().getDistance(p.get(0).at()) > LANDING_DRIFT || p.get(i).alt < p.get(top).alt - SAG) break;
            if (p.get(i).alt > p.get(top).alt) top = i;
        }
        // Low and level flying has no climb to cut off: only a clear one, a metre or half the way up, counts
        return p.get(top).alt - p.get(0).alt >= Math.min(1, p.get(top).alt / 2) ? top : 0;
    }

    /** Ends a recording: the climb and the landing are cut off, and so is the hovering at either end. */
    void finish() {
        int up = climb(points);
        points.subList(0, up).clear();
        List<Point> back = new ArrayList<>(points);
        java.util.Collections.reverse(back);
        int down = climb(back);
        points.subList(points.size() - down, points.size()).clear();
        while (!points.isEmpty() && points.get(points.size() - 1).alt < FLOOR) points.remove(points.size() - 1);
        if (points.size() > 2) {
            int from = 0, to = points.size() - 1;
            while (from < to && points.get(0).at().getDistance(points.get(from + 1).at()) < STILL) from++;
            while (to > from && points.get(points.size() - 1).at().getDistance(points.get(to - 1).at()) < STILL) to--;
            List<Point> kept = new ArrayList<>(points.subList(from, to + 1));
            points.clear();
            points.addAll(kept);
        }
        thinned = null;
    }

    static double metres(Point a, Point b) {
        return Math.hypot(a.at().getDistance(b.at()), a.alt - b.alt);
    }

    double length() {
        double m = 0;
        List<Point> w = waypoints();
        for (int i = 1; i < w.size(); i++) m += metres(w.get(i - 1), w.get(i));
        return m;
    }

    /** {count, longest in seconds}: how often the reports stopped while it was recorded. */
    double[] gaps() {
        double n = 0, longest = 0;
        for (int i = 1; i < points.size(); i++) {
            double s = points.get(i).t - points.get(i - 1).t;
            if (s > GAP_SECONDS) { n++; longest = Math.max(longest, s); }
        }
        return new double[]{n, longest};
    }

    /** The path as few points as will do: no flown point is further than the slack from the line through them. */
    synchronized List<Point> waypoints() {
        if (thinned != null) return thinned;
        List<Point> out = new ArrayList<>(points);
        for (double slack : SLACK) {
            if (points.size() < 3) break;
            boolean[] keep = new boolean[points.size()];
            keep[0] = keep[points.size() - 1] = true;
            thin(0, points.size() - 1, slack, keep);
            out = new ArrayList<>();
            for (int i = 0; i < keep.length; i++) if (keep[i]) out.add(points.get(i));
            if (out.size() <= MOST_WAYPOINTS) break;
        }
        out.replaceAll(p -> p.alt >= LOWEST ? p : new Point(p.t, p.lat, p.lng, LOWEST));
        return thinned = out;
    }

    private void thin(int a, int b, double slack, boolean[] keep) {
        java.util.ArrayDeque<int[]> todo = new java.util.ArrayDeque<>();
        todo.push(new int[]{a, b});
        while (!todo.isEmpty()) {
            int[] s = todo.pop();
            double far = 0;
            int at = -1;
            for (int i = s[0] + 1; i < s[1]; i++) {
                double d = off(points.get(i), points.get(s[0]), points.get(s[1]));
                if (d > far) { far = d; at = i; }
            }
            if (at >= 0 && far > slack) {
                keep[at] = true;
                todo.push(new int[]{s[0], at});
                todo.push(new int[]{at, s[1]});
            }
        }
    }

    /** Metres (height included) from p to the straight line from a to b. */
    static double off(Point p, Point a, Point b) {
        double k = 111320 * Math.cos(Math.toRadians(a.lat));
        double bx = (b.lng - a.lng) * k, by = (b.lat - a.lat) * 111320, bz = b.alt - a.alt;
        double px = (p.lng - a.lng) * k, py = (p.lat - a.lat) * 111320, pz = p.alt - a.alt;
        double l = bx * bx + by * by + bz * bz, f = l == 0 ? 0 : Math.max(0, Math.min(1, (px * bx + py * by + pz * bz) / l));
        return Math.sqrt((px - f * bx) * (px - f * bx) + (py - f * by) * (py - f * by) + (pz - f * bz) * (pz - f * bz));
    }

    /** Metres from a position to the nearest part of the path. */
    double offPath(Point p) {
        return offLine(p, waypoints());
    }

    /** Metres from the end of the path back to its start. */
    double open() {
        List<Point> w = waypoints();
        return w.isEmpty() ? 0 : metres(w.get(w.size() - 1), w.get(0));
    }

    static double offLine(Point p, List<Point> w) {
        double best = w.size() == 1 ? metres(p, w.get(0)) : Double.MAX_VALUE;
        for (int i = 1; i < w.size(); i++) best = Math.min(best, off(p, w.get(i - 1), w.get(i)));
        return best;
    }

    /** Why HARIS can't fly this path whatever the drone does, or null. */
    String problem(SafetyPolicy p) {
        List<Point> w = waypoints();
        if (w.size() < 2 || length() < SHORTEST) return String.format("it is too short (under %.0f m)", SHORTEST);
        if (w.size() > MOST_WAYPOINTS) return "it is too long or winding: record a shorter one";
        for (int i = 1; i < points.size(); i++) {
            Point a = points.get(i - 1), b = points.get(i);
            if (metres(a, b) > MAX_JUMP)
                return String.format("%.0f s of it are missing, and the drone moved %.0f m meanwhile. Record it again, or read it from the drone's own log",
                        b.t - a.t, metres(a, b));
        }
        if (p == null) return "the fence isn't set yet";
        Coordinate before = null;
        for (Point x : w) {
            // The mission's lowest height is for heights that HARIS chooses. This one was flown by a person a moment ago
            String why = p.checkLeg(before, x.at(), Math.max(x.alt, p.minAltitude));
            if (why != null) return "part of it is " + why;
            before = x.at();
        }
        return null;
    }

    /** What to tell the person about a path that HARIS will fly all the same, or null. */
    String warning() {
        List<String> w = new ArrayList<>();
        double lowest = points.stream().mapToDouble(Point::alt).min().orElse(LOW);
        if (lowest < LOW) w.add(String.format("It is low: %.1f m at its lowest%s. The height reading can be half a metre or more out, so expect it to pass lower or higher than you did",
                lowest, lowest < LOWEST ? String.format(", and what was under %.0f m is flown at %.0f m", LOWEST, LOWEST) : ""));
        if (length() < SHORT) w.add("It is so short that GPS wander can be as big as the path");
        return w.isEmpty() ? null : String.join(". ", w);
    }

    Map<String, Object> toJson() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("drone", drone);
        m.put("source", source);
        m.put("recordedAt", recordedAt);
        m.put("flight", flight);
        List<List<Double>> list = new ArrayList<>();
        for (Point p : points) list.add(List.of(p.t, p.lat, p.lng, p.alt));
        m.put("points", list);
        return m;
    }

    static FlownPath read(File file) throws IOException {
        FlownPath f = new FlownPath();
        f.id = file.getName().replaceFirst("\\.json$", "");
        if (!(GsonUtils.fromJson(Files.readString(file.toPath(), StandardCharsets.UTF_8)) instanceof Map<?, ?> m)
                || !(m.get("points") instanceof List<?> list)) throw new IOException("not a path");
        f.drone = String.valueOf(m.get("drone"));
        f.source = String.valueOf(m.get("source"));
        f.recordedAt = (long) SafetyPolicy.num(m, "recordedAt", file.lastModified());
        f.flight = (long) SafetyPolicy.num(m, "flight", 0);
        for (Object o : list) {
            if (!(o instanceof List<?> x) || x.size() != 4) throw new IOException("not a path");
            double[] v = new double[4];
            for (int i = 0; i < 4; i++) {
                if (!(x.get(i) instanceof Number n) || !Double.isFinite(n.doubleValue())) throw new IOException("not a path");
                v[i] = n.doubleValue();
            }
            f.points.add(new Point(v[0], v[1], v[2], v[3]));
        }
        return f;
    }

    void write(File folder) throws IOException {
        Files.createDirectories(folder.toPath());
        String day = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss")
                .format(java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(recordedAt), java.time.ZoneId.systemDefault()));
        id = day + "-" + drone.replaceAll("[^A-Za-z0-9]+", "-");
        Files.writeString(new File(folder, id + ".json").toPath(), GsonUtils.toJson(toJson()), StandardCharsets.UTF_8);
    }

    /** The newest paths in a folder, newest first. */
    static List<FlownPath> list(File folder, int most) {
        File[] files = folder.listFiles((d, n) -> n.endsWith(".json"));
        List<FlownPath> out = new ArrayList<>();
        if (files == null) return out;
        Arrays.sort(files, (a, b) -> b.getName().compareTo(a.getName()));
        for (File f : files) {
            if (out.size() >= most) break;
            try {
                out.add(read(f));
            } catch (IOException | RuntimeException e) {
                // a file that isn't a path is passed over
            }
        }
        return out;
    }
}

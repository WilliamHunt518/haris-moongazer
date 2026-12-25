package server.controller;

import com.google.gson.Gson;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A flight that was kept, to be watched again (docs/recorded-flights.md): where every vehicle was, a few times a second.
 *
 * <p>It is read from one of two kinds of file. A mission that {@link FlightRecorder} wrote is a text file with a line of
 * JSON for the mission and then a line for each moment. A path flown with the remote (server.vehicles.FlownPath) is one
 * drone's positions, with no headings, so the drone points the way it moves.
 *
 * <p>Nothing between two positions is made up beyond a straight line, and a stretch with no positions for longer than
 * {@link #GAP} is not filled in at all: the vehicle waits where it was last seen.
 */
public final class Recording {

    /** Seconds without a position after which a vehicle is not moved along a line, but waits and then jumps. */
    static final double GAP = 2.0;
    private static final int MOST_LINES = 400_000;     // over two days of a mission, at two lines a second

    /** One vehicle's positions in time order. */
    static final class Track {
        final String id, kind;
        final boolean real;
        final ArrayList<double[]> points = new ArrayList<>();     // {t, lat, lng, height, heading}
        double gone = Double.POSITIVE_INFINITY;                    // when it left the mission, if it did

        Track(String id, String kind, boolean real) {
            this.id = id;
            this.kind = kind;
            this.real = real;
        }
    }

    String name = "", terrain, source = "mission";
    long started;
    double duration;
    double[] centre, hub;                                    // {lat, lng}, or null
    Map<String, Object> conditions, camera;
    final List<Map<String, Object>> targets = new ArrayList<>();
    final Map<String, Track> tracks = new LinkedHashMap<>();

    boolean hasReal() {
        return tracks.values().stream().anyMatch(t -> t.real);
    }

    /** Reads a mission that the recorder kept. */
    static Recording read(File file) throws IOException {
        Recording r = new Recording();
        Gson gson = new Gson();
        double first = Double.NaN;
        try (BufferedReader in = Files.newBufferedReader(file.toPath(), StandardCharsets.UTF_8)) {
            String line = in.readLine();
            if (!(line != null && gson.fromJson(line, Object.class) instanceof Map<?, ?> head && head.get("harisFlight") instanceof Number))
                throw new IOException("Not a recorded flight");
            r.name = text(head.get("name"), file.getName());
            r.source = text(head.get("source"), "mission");
            r.started = head.get("started") instanceof Number n ? n.longValue() : file.lastModified();
            r.terrain = head.get("terrain") instanceof String s && !s.isBlank() ? s : null;
            r.centre = place(head.get("centre"));
            r.hub = place(head.get("hub"));
            r.conditions = object(head.get("conditions"));
            r.camera = object(head.get("camera"));
            if (head.get("targets") instanceof List<?> all)
                for (Object o : all) if (object(o) != null && place(o) != null) r.targets.add(object(o));
            for (int lines = 0; (line = in.readLine()) != null && lines < MOST_LINES; lines++) {
                Object parsed;
                try {
                    parsed = gson.fromJson(line, Object.class);
                } catch (RuntimeException e) {
                    break;      // a last line cut short, when HARIS was stopped while writing it
                }
                if (!(parsed instanceof Map<?, ?> m && m.get("t") instanceof Number time)) continue;
                if (Double.isNaN(first)) first = time.doubleValue();
                double t = time.doubleValue() - first;
                if (t < r.duration) continue;
                r.duration = t;
                if (m.get("v") instanceof Map<?, ?> vehicles) for (Map.Entry<?, ?> e : vehicles.entrySet()) {
                    if (!(e.getValue() instanceof List<?> p) || p.size() < 4) continue;
                    String id = String.valueOf(e.getKey());
                    Track track = r.tracks.get(id);
                    if (track == null || p.size() >= 6) {
                        Track again = new Track(id, p.size() >= 6 ? text(p.get(4), "air") : track == null ? "air" : track.kind, p.size() >= 6 ? Boolean.TRUE.equals(p.get(5)) : track != null && track.real);
                        if (track != null) again.points.addAll(track.points);
                        r.tracks.put(id, track = again);
                    }
                    double[] point = {t, number(p.get(0)), number(p.get(1)), number(p.get(2)), number(p.get(3))};
                    if (Double.isFinite(point[1] + point[2] + point[3] + point[4])) {
                        track.points.add(point);
                        track.gone = Double.POSITIVE_INFINITY;
                    }
                }
                if (m.get("gone") instanceof List<?> gone) for (Object id : gone) {
                    Track track = r.tracks.get(String.valueOf(id));
                    if (track != null) track.gone = t;
                }
            }
        }
        r.tracks.values().removeIf(t -> t.points.isEmpty());
        r.settle();
        return r;
    }

    /** Reads a path that was flown with the remote: {drone, source, recordedAt, points: [[seconds, lat, lng, metres up], ...]}. */
    static Recording readPath(File file) throws IOException {
        Recording r = new Recording();
        if (!(new Gson().fromJson(Files.readString(file.toPath(), StandardCharsets.UTF_8), Object.class) instanceof Map<?, ?> m && m.get("points") instanceof List<?> points))
            throw new IOException("Not a flown path");
        String drone = text(m.get("drone"), "Drone");
        r.name = "Path flown by " + drone;
        r.source = "log".equals(m.get("source")) ? "path from the drone's log" : "path flown with the remote";
        r.started = m.get("recordedAt") instanceof Number n ? n.longValue() : file.lastModified();
        Track track = new Track(drone, "air", true);
        double first = Double.NaN;
        for (Object o : points) {
            if (!(o instanceof List<?> p) || p.size() < 4) continue;
            double t = number(p.get(0));
            if (Double.isNaN(first)) first = t;
            double[] point = {t - first, number(p.get(1)), number(p.get(2)), number(p.get(3)), Double.NaN};
            if (Double.isFinite(point[0] + point[1] + point[2] + point[3]) && (track.points.isEmpty() || point[0] > track.points.get(track.points.size() - 1)[0]))
                track.points.add(point);
        }
        if (track.points.isEmpty()) throw new IOException("The path has no positions");
        r.duration = track.points.get(track.points.size() - 1)[0];
        r.tracks.put(track.id, track);
        r.settle();
        return r;
    }

    /** Fills in what a file didn't say: headings from the direction of travel, and the middle of it all. */
    private void settle() {
        double south = 90, north = -90, west = 180, east = -180;
        for (Track track : tracks.values()) {
            double heading = 0;
            // The first positions have no way they came from: they take the way the vehicle first moves
            for (int i = track.points.size() - 1; i >= 0; i--) {
                double[] p = track.points.get(i);
                south = Math.min(south, p[1]);
                north = Math.max(north, p[1]);
                west = Math.min(west, p[2]);
                east = Math.max(east, p[2]);
            }
            boolean any = false;
            for (int i = 1; i < track.points.size(); i++) {
                double[] a = track.points.get(i - 1), b = track.points.get(i);
                if (!Double.isNaN(b[4])) continue;
                double northward = (b[1] - a[1]) * 111320, eastward = (b[2] - a[2]) * 111320 * Math.cos(Math.toRadians(a[1]));
                if (Math.hypot(northward, eastward) > 0.5) {      // nearer than that it is GPS wander, not a direction
                    heading = (Math.toDegrees(Math.atan2(eastward, northward)) + 360) % 360;
                    if (!any) for (int j = 0; j < i; j++) if (Double.isNaN(track.points.get(j)[4])) track.points.get(j)[4] = heading;
                    any = true;
                }
                b[4] = heading;
            }
            for (double[] p : track.points) if (Double.isNaN(p[4])) p[4] = heading;
        }
        if (centre == null && north >= south) centre = new double[]{(south + north) / 2, (west + east) / 2};
        if (hub == null && !tracks.isEmpty()) {
            double[] p = tracks.values().iterator().next().points.get(0);
            hub = new double[]{p[1], p[2]};
        }
    }

    /** Where every vehicle is at a moment, as the companion is told: id, kind, real, lat, lng, height, heading. */
    List<Map<String, Object>> at(double t) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Track track : tracks.values()) {
            double[] p = where(track, t);
            if (p == null) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", track.id);
            m.put("kind", track.kind);
            m.put("real", track.real);
            m.put("lat", p[1]);
            m.put("lng", p[2]);
            m.put("height", p[3]);
            m.put("heading", p[4]);
            out.add(m);
        }
        return out;
    }

    /** {t, lat, lng, height, heading} of one vehicle at a moment, or null while it isn't in the mission. */
    static double[] where(Track track, double t) {
        List<double[]> points = track.points;
        if (points.isEmpty() || t < points.get(0)[0] - 1e-9 || t >= track.gone) return null;
        int low = 0, high = points.size() - 1;
        while (low < high) {                          // the last position at or before t
            int mid = (low + high + 1) / 2;
            if (points.get(mid)[0] <= t) low = mid;
            else high = mid - 1;
        }
        double[] a = points.get(low);
        if (low == points.size() - 1) return a;
        double[] b = points.get(low + 1);
        if (b[0] - a[0] > GAP) return a;
        double f = (t - a[0]) / (b[0] - a[0]);
        double turn = ((b[4] - a[4]) % 360 + 540) % 360 - 180;      // the short way round
        return new double[]{t, a[1] + (b[1] - a[1]) * f, a[2] + (b[2] - a[2]) * f, a[3] + (b[3] - a[3]) * f, ((a[4] + turn * f) % 360 + 360) % 360};
    }

    /** Metres along the ground that a vehicle covered. */
    static double length(Track track) {
        double m = 0;
        for (int i = 1; i < track.points.size(); i++) {
            double[] a = track.points.get(i - 1), b = track.points.get(i);
            m += Math.hypot((b[1] - a[1]) * 111320, (b[2] - a[2]) * 111320 * Math.cos(Math.toRadians(a[1])));
        }
        return m;
    }

    private static String text(Object o, String otherwise) {
        return o instanceof String s && !s.isBlank() ? s : otherwise;
    }

    private static double number(Object o) {
        return o instanceof Number n ? n.doubleValue() : Double.NaN;
    }

    private static double[] place(Object o) {
        return o instanceof Map<?, ?> m && m.get("lat") instanceof Number lat && m.get("lng") instanceof Number lng ? new double[]{lat.doubleValue(), lng.doubleValue()} : null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(Object o) {
        return o instanceof Map<?, ?> m ? new LinkedHashMap<>((Map<String, Object>) m) : null;
    }
}

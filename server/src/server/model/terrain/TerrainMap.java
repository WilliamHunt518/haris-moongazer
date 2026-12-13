package server.model.terrain;

import server.model.Coordinate;
import tool.GsonUtils;

import java.io.IOException;
import java.util.*;
import java.util.logging.Logger;

/**
 * A scenario's terrain: roads, tracks, buildings and water from a GeoJSON file (made at prep time by
 * tools/terrain/make_terrain.py), rasterised to a grid of small cells. Ground vehicles drive fast on roads, slower on
 * tracks and very slowly over open ground, and cannot enter buildings or water or cross a cliff edge (bridges are
 * roads, so they can cross them). Boats only move on water. Routes are planned with A* over the grid for the quickest time, then straightened
 * wherever a straight line is no slower.
 *
 * Scenario block (every key but "file" is optional; speeds in m/s, sizes in metres):
 * <pre>
 * "terrain": {"file": "terrain/Common.geojson", "cellSize": 5,
 *             "speeds": {"road": 10, "track": 4, "open": 1.5, "water": 6}, "reach": 150}
 * </pre>
 * "reach" is how far from the nearest usable cell a destination may be, e.g. a casualty a little inland from the
 * river a boat is on. A shorthand "terrain": "terrain/Common.geojson" is also accepted.
 */
public final class TerrainMap {
    private static final Logger LOGGER = Logger.getLogger(TerrainMap.class.getName());
    private static final double M_PER_DEG = 6371000.0 * Math.PI / 180.0;  // same earth radius as Coordinate
    static final byte OPEN = 0, BLOCKED = 1, TRACK = 2, ROAD = 3;
    private static final int[] DX = {1, -1, 0, 0, 1, 1, -1, -1};
    private static final int[] DY = {0, 0, 1, -1, 1, -1, 1, -1};

    private final String file;
    private final String attribution;
    private final double west, south, cell, mPerDegLng;
    private final int w, h;
    private final byte[] land;
    private final boolean[] water;
    private double roadSpeed = 10, trackSpeed = 4, openSpeed = 1.5, waterSpeed = 6, reach = 150;
    private final Map<Long, Plan> cache = new LinkedHashMap<>(256, .75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, Plan> e) {
            return size() > 1000;
        }
    };

    /** A planned route: waypoints after the start, ending at (or as near as allowed to) the goal, and its duration. */
    public record Plan(List<Coordinate> route, double seconds) {}

    /** Loads the terrain named by a scenario's "terrain" value. Paths are relative to the web folder. */
    public static TerrainMap load(String webRef, Object config) throws IOException {
        String file = config instanceof String s ? s : GsonUtils.getValue(config, "file");
        if (file == null) throw new IOException("terrain block has no \"file\"");
        double cell = 5;
        if (!(config instanceof String) && GsonUtils.getValue(config, "cellSize") instanceof Double d) cell = Math.max(1, d);
        Object geo = GsonUtils.fromJson(GsonUtils.readFile(webRef + "/" + file));
        TerrainMap map = new TerrainMap(file, geo, cell);
        if (!(config instanceof String)) {
            Object speeds = GsonUtils.getValue(config, "speeds");
            if (speeds != null) {
                if (GsonUtils.getValue(speeds, "road") instanceof Double d) map.roadSpeed = d;
                if (GsonUtils.getValue(speeds, "track") instanceof Double d) map.trackSpeed = d;
                if (GsonUtils.getValue(speeds, "open") instanceof Double d) map.openSpeed = d;
                if (GsonUtils.getValue(speeds, "water") instanceof Double d) map.waterSpeed = d;
            }
            if (GsonUtils.getValue(config, "reach") instanceof Double d) map.reach = d;
        }
        return map;
    }

    @SuppressWarnings("unchecked")
    TerrainMap(String file, Object geo, double cell) {
        this.file = file;
        this.cell = cell;
        Object meta = GsonUtils.getValue(geo, "haris");
        String attr = meta == null ? null : GsonUtils.getValue(meta, "attribution");
        this.attribution = attr != null ? attr : "Map data © OpenStreetMap contributors (ODbL)";

        List<Object> features = GsonUtils.getValue(geo, "features");
        if (features == null) features = List.of();
        double[] box = bbox(geo, features);
        this.west = box[0];
        this.south = box[1];
        double latC = (box[1] + box[3]) / 2;
        this.mPerDegLng = M_PER_DEG * Math.cos(Math.toRadians(latC));
        this.w = Math.max(1, (int) Math.ceil((box[2] - box[0]) * mPerDegLng / cell));
        this.h = Math.max(1, (int) Math.ceil((box[3] - box[1]) * M_PER_DEG / cell));
        this.land = new byte[w * h];
        this.water = new boolean[w * h];

        // Order matters: buildings, water and cliff edges block the ground, then tracks and roads (bridges) open it
        // again (a path along a clifftop stays usable)
        for (String pass : new String[]{"building", "water", "waterway", "cliff", "track", "road"}) {
            for (Object f : features) {
                Object props = GsonUtils.getValue(f, "properties");
                Object geom = GsonUtils.getValue(f, "geometry");
                if (props == null || geom == null || !pass.equals(GsonUtils.getValue(props, "class"))) continue;
                String type = GsonUtils.getValue(geom, "type");
                List<Object> coords = GsonUtils.getValue(geom, "coordinates");
                if (type == null || coords == null) continue;
                double half = switch (pass) {
                    case "road" -> 5;
                    case "track" -> 2;
                    case "cliff" -> 3;
                    case "waterway" -> GsonUtils.getValue(props, "width") instanceof Double d ? d / 2 : 10;
                    default -> 0;
                };
                switch (type) {
                    case "LineString" -> stampLine(toXY(coords), half, pass);
                    case "MultiLineString" -> coords.forEach(l -> stampLine(toXY((List<Object>) l), half, pass));
                    case "Polygon" -> fillRings(rings(coords), pass);
                    case "MultiPolygon" -> {
                        List<double[][]> all = new ArrayList<>();
                        coords.forEach(p -> all.addAll(rings((List<Object>) p)));
                        fillRings(all, pass);
                    }
                    default -> { }
                }
            }
        }
        int roads = 0, tracks = 0, blocked = 0, wet = 0;
        for (int i = 0; i < land.length; i++) {
            if (land[i] == ROAD) roads++;
            else if (land[i] == TRACK) tracks++;
            else if (land[i] == BLOCKED) blocked++;
            if (water[i]) wet++;
        }
        LOGGER.info(String.format("Terrain %s: %dx%d cells of %.0f m; road %d, track %d, blocked %d, water %d",
                file, w, h, cell, roads, tracks, blocked, wet));
    }

    public String getFile() {
        return file;
    }

    public String getAttribution() {
        return attribution;
    }

    /** True if this terrain has any water a boat could use. */
    public boolean hasWater() {
        for (boolean b : water) if (b) return true;
        return false;
    }

    /** Speed in m/s of an agent moving this way at this point; 0 where it cannot go. */
    public double speedAt(Coordinate c, Movement m) {
        int i = index(c);
        return i < 0 ? (m == Movement.GROUND ? openSpeed : 0) : speed(i, m);
    }

    /**
     * Speed an agent should actually move at here. Where it cannot normally go (a boat's last few metres to the shore,
     * a truck leaving a hub drawn inside a building) it moves at the slow open-ground speed, as if on foot.
     */
    public double travelSpeed(Coordinate c, Movement m) {
        double s = speedAt(c, m);
        return s > 0 ? s : openSpeed;
    }

    /** The quickest route from a to b for this movement, or null if b cannot be reached. */
    public Plan plan(Coordinate a, Coordinate b, Movement m) {
        if (m == Movement.AIR) return null;
        int ia = index(a), ib = index(b);
        if (ia < 0 || ib < 0) {
            // Outside the mapped area: straight across open ground for trucks, nowhere for boats
            return m == Movement.GROUND ? new Plan(List.of(b), a.getDistance(b) / openSpeed) : null;
        }
        long key = ((long) m.ordinal() << 60) | ((long) ia << 30) | ib;
        synchronized (cache) {
            if (cache.containsKey(key)) {
                Plan p = cache.get(key);
                return p == null ? null : withEnd(p, b, speed(ib, m) > 0 || (m == Movement.GROUND && !water[ib]));
            }
        }
        Plan p = search(a, b, ia, ib, m);
        synchronized (cache) {
            cache.put(key, p);
        }
        return p;
    }

    private Plan withEnd(Plan p, Coordinate b, boolean endsOnGoal) {
        // Cached by cell: keep the cached path, but end it on this exact goal when the path went right to it
        List<Coordinate> r = new ArrayList<>(p.route());
        if (endsOnGoal) r.set(r.size() - 1, b);
        return new Plan(Collections.unmodifiableList(r), p.seconds());
    }

    // ---- planning ----

    private Plan search(Coordinate a, Coordinate b, int ia, int ib, Movement m) {
        int maxSnap = (int) Math.ceil(reach / cell);
        int sa = nearestPassable(ia, m, maxSnap), sb = nearestPassable(ib, m, maxSnap);
        if (sa < 0 || sb < 0) return null;
        int n = w * h;
        double[] g = new double[n];
        Arrays.fill(g, Double.POSITIVE_INFINITY);
        int[] from = new int[n];
        boolean[] done = new boolean[n];
        double vmax = m == Movement.WATER ? waterSpeed : Math.max(roadSpeed, Math.max(trackSpeed, openSpeed));
        PriorityQueue<double[]> open = new PriorityQueue<>(Comparator.comparingDouble(o -> o[0]));
        g[sa] = 0;
        from[sa] = -1;
        int bx = sb % w, by = sb / w;
        open.add(new double[]{0, sa});
        while (!open.isEmpty()) {
            int cur = (int) open.poll()[1];
            if (done[cur]) continue;
            done[cur] = true;
            if (cur == sb) break;
            int cx = cur % w, cy = cur / w;
            double sc = speed(cur, m);
            for (int k = 0; k < 8; k++) {
                int nx = cx + DX[k], ny = cy + DY[k];
                if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue;
                int nb = ny * w + nx;
                double sn = speed(nb, m);
                if (sn <= 0 || done[nb]) continue;
                // No squeezing diagonally between two blocked cells
                if (k >= 4 && (speed(cy * w + nx, m) <= 0 || speed(ny * w + cx, m) <= 0)) continue;
                double d = (k >= 4 ? Math.sqrt(2) : 1) * cell;
                double ng = g[cur] + d * 0.5 * (1 / sc + 1 / sn);
                if (ng < g[nb]) {
                    g[nb] = ng;
                    from[nb] = cur;
                    double hx = (nx - bx) * cell, hy = (ny - by) * cell;
                    open.add(new double[]{ng + Math.sqrt(hx * hx + hy * hy) / vmax, nb});
                }
            }
        }
        if (!done[sb]) return null;

        // Cell path from start to goal
        List<Integer> cells = new ArrayList<>();
        for (int c = sb; c != -1; c = from[c]) cells.add(c);
        Collections.reverse(cells);
        List<double[]> pts = new ArrayList<>();
        double[] times = new double[cells.size() + 2];
        double[] pa = xy(a);
        pts.add(pa);
        double t = 0;
        double[] prev = pa;
        for (int c : cells) {
            double[] p = {(c % w + .5) * cell, (c / w + .5) * cell};
            t += legTime(prev, p, m, true);
            times[pts.size()] = t;
            pts.add(p);
            prev = p;
        }
        double[] pb = xy(b);
        // Trucks finish on the exact spot (the last bit on foot if it's in a building) but stop at the water's edge,
        // and boats stop at the shore
        boolean goalUsable = speed(ib, m) > 0 || (m == Movement.GROUND && !water[ib]);
        if (goalUsable) {
            t += legTime(prev, pb, m, true);
            times[pts.size()] = t;
            pts.add(pb);
        }

        // Straighten: from each kept point, jump to the furthest point whose straight line is no slower
        List<double[]> kept = new ArrayList<>();
        double total = 0;
        int i = 0;
        kept.add(pts.get(0));
        while (i < pts.size() - 1) {
            int best = i + 1;
            double bestT = legTime(pts.get(i), pts.get(i + 1), m, true);
            for (int j = i + 2; j < pts.size(); j++) {
                double lt = legTime(pts.get(i), pts.get(j), m, false);
                if (lt <= (times[j] - times[i]) * 1.001 + 1e-6) {
                    best = j;
                    bestT = lt;
                } else if (j - best > 12) {
                    break;  // stop looking once well past the last straight run
                }
            }
            total += bestT;
            kept.add(pts.get(best));
            i = best;
        }
        List<Coordinate> route = new ArrayList<>();
        for (int k = 1; k < kept.size(); k++) route.add(toCoord(kept.get(k)));
        if (goalUsable && !route.isEmpty()) route.set(route.size() - 1, b);  // end exactly on the goal
        if (route.isEmpty()) route.add(b);
        return new Plan(Collections.unmodifiableList(route), total);
    }

    /** Time to go straight from p to q. Strict legs must stay on usable cells; lenient ones (to snap onto the grid) don't. */
    private double legTime(double[] p, double[] q, Movement m, boolean lenient) {
        double dx = q[0] - p[0], dy = q[1] - p[1];
        double len = Math.sqrt(dx * dx + dy * dy);
        if (len < 1e-9) return 0;
        int steps = Math.max(1, (int) Math.ceil(len / (cell * 0.4)));
        double seg = len / steps, t = 0;
        for (int s = 0; s < steps; s++) {
            double f = (s + .5) / steps;
            int cx = (int) Math.floor((p[0] + dx * f) / cell), cy = (int) Math.floor((p[1] + dy * f) / cell);
            double v = (cx < 0 || cy < 0 || cx >= w || cy >= h) ? 0 : speed(cy * w + cx, m);
            if (v <= 0) {
                if (!lenient) return Double.POSITIVE_INFINITY;
                v = openSpeed;
            }
            t += seg / v;
        }
        return t;
    }

    private int nearestPassable(int idx, Movement m, int maxR) {
        if (speed(idx, m) > 0) return idx;
        int x0 = idx % w, y0 = idx / w;
        int best = -1;
        double bestD = Double.POSITIVE_INFINITY;
        for (int r = 1; r <= maxR; r++) {
            for (int y = Math.max(0, y0 - r); y <= Math.min(h - 1, y0 + r); y++) {
                for (int x = Math.max(0, x0 - r); x <= Math.min(w - 1, x0 + r); x++) {
                    if (Math.max(Math.abs(x - x0), Math.abs(y - y0)) != r) continue;
                    int i = y * w + x;
                    if (speed(i, m) <= 0) continue;
                    double d = Math.hypot(x - x0, y - y0);
                    if (d < bestD && d <= maxR) {
                        bestD = d;
                        best = i;
                    }
                }
            }
            if (best >= 0 && bestD <= r) return best;
        }
        return best;
    }

    private double speed(int i, Movement m) {
        if (m == Movement.WATER) return water[i] ? waterSpeed : 0;
        return switch (land[i]) {
            case ROAD -> roadSpeed;
            case TRACK -> trackSpeed;
            case OPEN -> openSpeed;
            default -> 0;
        };
    }

    // ---- geometry ----

    private int index(Coordinate c) {
        double[] p = xy(c);
        int x = (int) Math.floor(p[0] / cell), y = (int) Math.floor(p[1] / cell);
        return (x < 0 || y < 0 || x >= w || y >= h) ? -1 : y * w + x;
    }

    private double[] xy(Coordinate c) {
        return new double[]{(c.getLongitude() - west) * mPerDegLng, (c.getLatitude() - south) * M_PER_DEG};
    }

    private Coordinate toCoord(double[] p) {
        return new Coordinate(south + p[1] / M_PER_DEG, west + p[0] / mPerDegLng);
    }

    private double[][] toXY(List<Object> coords) {
        double[][] out = new double[coords.size()][];
        for (int i = 0; i < coords.size(); i++) {
            List<?> c = (List<?>) coords.get(i);
            out[i] = new double[]{(((Number) c.get(0)).doubleValue() - west) * mPerDegLng,
                    (((Number) c.get(1)).doubleValue() - south) * M_PER_DEG};
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private List<double[][]> rings(List<Object> polygon) {
        List<double[][]> out = new ArrayList<>();
        for (Object r : polygon) out.add(toXY((List<Object>) r));
        return out;
    }

    private void mark(int i, String cls) {
        switch (cls) {
            case "building", "cliff" -> land[i] = BLOCKED;
            case "water", "waterway" -> {
                water[i] = true;
                if (land[i] != ROAD && land[i] != TRACK) land[i] = BLOCKED;
            }
            case "track" -> { if (land[i] != ROAD) land[i] = TRACK; }
            case "road" -> land[i] = ROAD;
            default -> { }
        }
    }

    /** Marks every cell whose centre is within half (at least 0.75 of a cell, so lines stay joined) of the line. */
    private void stampLine(double[][] pts, double half, String cls) {
        double r = Math.max(half, cell * 0.75);
        for (int k = 0; k + 1 < pts.length; k++) {
            double[] p = pts[k], q = pts[k + 1];
            int x0 = (int) Math.floor((Math.min(p[0], q[0]) - r) / cell), x1 = (int) Math.floor((Math.max(p[0], q[0]) + r) / cell);
            int y0 = (int) Math.floor((Math.min(p[1], q[1]) - r) / cell), y1 = (int) Math.floor((Math.max(p[1], q[1]) + r) / cell);
            for (int y = Math.max(0, y0); y <= Math.min(h - 1, y1); y++) {
                for (int x = Math.max(0, x0); x <= Math.min(w - 1, x1); x++) {
                    if (distToSegment((x + .5) * cell, (y + .5) * cell, p, q) <= r) mark(y * w + x, cls);
                }
            }
        }
    }

    /** Even-odd scanline fill of the cells whose centres are inside the rings (holes work without matching them up). */
    private void fillRings(List<double[][]> rings, String cls) {
        double minY = Double.POSITIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;
        for (double[][] r : rings) for (double[] p : r) {
            minY = Math.min(minY, p[1]);
            maxY = Math.max(maxY, p[1]);
        }
        int y0 = Math.max(0, (int) Math.floor(minY / cell)), y1 = Math.min(h - 1, (int) Math.floor(maxY / cell));
        double[] xs = new double[64];
        for (int y = y0; y <= y1; y++) {
            double yc = (y + .5) * cell;
            int n = 0;
            for (double[][] r : rings) {
                for (int k = 0; k + 1 < r.length; k++) {
                    double[] p = r[k], q = r[k + 1];
                    if ((p[1] > yc) != (q[1] > yc)) {
                        if (n == xs.length) xs = Arrays.copyOf(xs, n * 2);
                        xs[n++] = p[0] + (yc - p[1]) / (q[1] - p[1]) * (q[0] - p[0]);
                    }
                }
            }
            Arrays.sort(xs, 0, n);
            for (int k = 0; k + 1 < n; k += 2) {
                int xa = Math.max(0, (int) Math.ceil(xs[k] / cell - .5)), xb = Math.min(w - 1, (int) Math.floor(xs[k + 1] / cell - .5));
                for (int x = xa; x <= xb; x++) mark(y * w + x, cls);
            }
        }
    }

    private static double distToSegment(double x, double y, double[] p, double[] q) {
        double dx = q[0] - p[0], dy = q[1] - p[1];
        double l2 = dx * dx + dy * dy;
        double t = l2 == 0 ? 0 : Math.max(0, Math.min(1, ((x - p[0]) * dx + (y - p[1]) * dy) / l2));
        return Math.hypot(x - (p[0] + t * dx), y - (p[1] + t * dy));
    }

    @SuppressWarnings("unchecked")
    private static double[] bbox(Object geo, List<Object> features) {
        List<Object> b = GsonUtils.getValue(geo, "bbox");
        if (b != null && b.size() == 4) {
            return new double[]{((Number) b.get(0)).doubleValue(), ((Number) b.get(1)).doubleValue(),
                    ((Number) b.get(2)).doubleValue(), ((Number) b.get(3)).doubleValue()};
        }
        double[] box = {Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY};
        Deque<Object> stack = new ArrayDeque<>();
        for (Object f : features) {
            Object geom = GsonUtils.getValue(f, "geometry");
            if (geom != null && GsonUtils.getValue(geom, "coordinates") != null) stack.push(GsonUtils.getValue(geom, "coordinates"));
        }
        while (!stack.isEmpty()) {
            List<Object> l = (List<Object>) stack.pop();
            if (!l.isEmpty() && l.get(0) instanceof Number) {
                double x = ((Number) l.get(0)).doubleValue(), y = ((Number) l.get(1)).doubleValue();
                box[0] = Math.min(box[0], x);
                box[1] = Math.min(box[1], y);
                box[2] = Math.max(box[2], x);
                box[3] = Math.max(box[3], y);
            } else {
                l.forEach(stack::push);
            }
        }
        if (box[0] > box[2]) return new double[]{0, 0, 0.001, 0.001};
        return box;
    }
}

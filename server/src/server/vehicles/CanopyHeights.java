package server.vehicles;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * A first guess at where the trees are, for a mission built on the spot ({@link FieldMission}): reads tree heights
 * round a point from the public canopy height map by Meta and the World Resources Institute, and turns everything
 * taller than a given height into no-fly areas for a person to check.
 *
 * <p>The map (CC BY 4.0, https://registry.opendata.aws/dataforgood-fb-forests/) is a model's estimate from satellite
 * photographs taken between about 2009 and 2020, in whole metres, at roughly 1 m. It knows nothing of buildings, masts
 * or wires, it misses trees and gets heights wrong by a few metres, and a tree may have grown or gone since. So this
 * is only ever a suggestion; nothing here is put in force.
 *
 * <p>Each file covers about 78 km (a level 9 map tile) as a BigTIFF with one compressed strip per row of pixels. Only
 * the header and the rows needed are fetched, by HTTP range requests. A whole row is 78 km wide, so the request
 * shows the storage server a band of latitude a few hundred metres deep, and nothing of the longitude.
 */
public class CanopyHeights {

    static final String SOURCE = "canopy map";
    static final int MAX_AREAS = 120;
    static final double CELL = 15.0;                  // metres: the size of the squares a wood is cut into
    static final double MARGIN = 2.0;                 // metres added round every guess
    private static final String BASE = "https://dataforgood-fb-data.s3.amazonaws.com/forests/v1/alsgedi_global_v6_float/chm/";
    private static final double EARTH = 6378137.0, HALF = Math.PI * EARTH;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    /** Heights in whole metres on a grid; north is row 0. */
    static final class Grid {
        final int[][] h;
        final double west, north, step;               // Web Mercator metres of the top-left corner, and of one pixel

        Grid(int[][] h, double west, double north, double step) {
            this.h = h;
            this.west = west;
            this.north = north;
            this.step = step;
        }

        double lat(double row) {
            return Math.toDegrees(2 * Math.atan(Math.exp((north - row * step) / EARTH)) - Math.PI / 2);
        }

        double lng(double col) {
            return Math.toDegrees((west + col * step) / EARTH);
        }
    }

    static double mercatorX(double lng) {
        return Math.toRadians(lng) * EARTH;
    }

    static double mercatorY(double lat) {
        return Math.log(Math.tan(Math.PI / 4 + Math.toRadians(lat) / 2)) * EARTH;
    }

    /** The name of the level 9 tile that holds this point (a "quadkey": one digit 0-3 per level, north-west first). */
    static String tileName(double lat, double lng) {
        int n = 1 << 9;
        int x = (int) Math.max(0, Math.min(n - 1, Math.floor((mercatorX(lng) + HALF) / (2 * HALF) * n)));
        int y = (int) Math.max(0, Math.min(n - 1, Math.floor((HALF - mercatorY(lat)) / (2 * HALF) * n)));
        StringBuilder key = new StringBuilder();
        for (int level = 9; level > 0; level--) {
            int bit = 1 << (level - 1);
            key.append((char) ('0' + ((x & bit) != 0 ? 1 : 0) + ((y & bit) != 0 ? 2 : 0)));
        }
        return key.toString();
    }

    /**
     * Guesses for everything at least {@code above} metres tall within {@code reach} metres of the point, as no-fly
     * areas in the form {@link FieldMission} takes, tallest first.
     */
    public List<Map<String, Object>> guess(double lat, double lng, double reach, double above) throws IOException {
        return areas(read(lat, lng, reach), lat, lng, reach, above);
    }

    private byte[] range(String url, long from, long length) throws IOException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30))
                .header("Range", "bytes=" + from + "-" + (from + length - 1)).build();
        try {
            HttpResponse<byte[]> r = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
            if (r.statusCode() == 404 || r.statusCode() == 403) throw new IOException("the canopy map has no data here");
            if (r.statusCode() != 206 || r.body().length != length) throw new IOException("the canopy map answered " + r.statusCode());
            return r.body();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        }
    }

    /** The heights within {@code reach} metres of the point. */
    Grid read(double lat, double lng, double reach) throws IOException {
        String url = BASE + tileName(lat, lng) + ".tif";
        ByteBuffer head = ByteBuffer.wrap(range(url, 0, 4096)).order(ByteOrder.LITTLE_ENDIAN);
        if (head.getShort(0) != 0x4949 || head.getShort(2) != 43) throw new IOException("the canopy map file isn't in the expected form");
        long ifd = head.getLong(8);
        if (ifd + 8 > 4000) throw new IOException("the canopy map file isn't in the expected form");
        long entries = head.getLong((int) ifd);
        long width = 0, height = 0, offsetsAt = 0, countsAt = 0, scaleAt = 0, tieAt = 0;
        int compression = 0, predictor = 1, bits = 0, rowsPerStrip = 0;
        for (int i = 0; i < entries && ifd + 8 + (i + 1) * 20L <= 4096; i++) {
            int at = (int) ifd + 8 + i * 20;
            int tag = head.getShort(at) & 0xffff, type = head.getShort(at + 2) & 0xffff;
            long value = type == 3 ? head.getShort(at + 12) & 0xffff : type == 4 ? head.getInt(at + 12) & 0xffffffffL : head.getLong(at + 12);
            switch (tag) {
                case 256 -> width = value;
                case 257 -> height = value;
                case 258 -> bits = (int) value;
                case 259 -> compression = (int) value;
                case 273 -> offsetsAt = value;
                case 278 -> rowsPerStrip = (int) value;
                case 279 -> countsAt = value;
                case 317 -> predictor = (int) value;
                case 33550 -> scaleAt = value;
                case 33922 -> tieAt = value;
                default -> { }
            }
        }
        if (bits != 8 || rowsPerStrip != 1 || (compression != 8 && compression != 32946) || width <= 0 || width > 100000 || scaleAt == 0 || tieAt == 0)
            throw new IOException("the canopy map file isn't in the expected form");
        double step = ByteBuffer.wrap(range(url, scaleAt, 8)).order(ByteOrder.LITTLE_ENDIAN).getDouble();
        ByteBuffer tie = ByteBuffer.wrap(range(url, tieAt, 48)).order(ByteOrder.LITTLE_ENDIAN);
        double west = tie.getDouble(24) - tie.getDouble(0) * step, north = tie.getDouble(32) + tie.getDouble(8) * step;

        // Mercator metres are stretched by 1/cos(latitude)
        double span = reach / Math.cos(Math.toRadians(lat));
        int c0 = (int) Math.max(0, Math.floor((mercatorX(lng) - span - west) / step)), c1 = (int) Math.min(width - 1, Math.ceil((mercatorX(lng) + span - west) / step));
        int r0 = (int) Math.max(0, Math.floor((north - mercatorY(lat) - span) / step)), r1 = (int) Math.min(height - 1, Math.ceil((north - mercatorY(lat) + span) / step));
        if (c1 < c0 || r1 < r0 || r1 - r0 > 6000) throw new IOException("the canopy map has no data here");
        int rows = r1 - r0 + 1;
        ByteBuffer offsets = ByteBuffer.wrap(range(url, offsetsAt + 8L * r0, 8L * rows)).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer counts = ByteBuffer.wrap(range(url, countsAt + 8L * r0, 8L * rows)).order(ByteOrder.LITTLE_ENDIAN);
        long first = Long.MAX_VALUE, end = 0;
        for (int i = 0; i < rows; i++) {
            first = Math.min(first, offsets.getLong(i * 8));
            end = Math.max(end, offsets.getLong(i * 8) + counts.getLong(i * 8));
        }
        if (end - first > 64L * 1024 * 1024) throw new IOException("that area is too large to read");
        byte[] data = range(url, first, end - first);
        int[][] h = new int[rows][];
        for (int i = 0; i < rows; i++)
            h[i] = row(data, (int) (offsets.getLong(i * 8) - first), (int) counts.getLong(i * 8), (int) width, predictor, c0, c1);
        return new Grid(h, west + c0 * step, north - r0 * step, step);
    }

    /** One row of pixels: inflated, the differences added up again ("horizontal predictor"), columns c0 to c1 kept. */
    static int[] row(byte[] data, int at, int length, int width, int predictor, int c0, int c1) throws IOException {
        byte[] line = new byte[width];
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(data, at, length);
            int got = 0;
            while (got < width && !inflater.finished()) {
                int n = inflater.inflate(line, got, width - got);
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break;
                got += n;
            }
            if (got != width) throw new IOException("a row of the canopy map is cut short");
        } catch (DataFormatException e) {
            throw new IOException("a row of the canopy map can't be read");
        } finally {
            inflater.end();
        }
        int[] out = new int[c1 - c0 + 1];
        int sum = 0;
        for (int c = 0; c <= c1; c++) {
            sum = predictor == 2 ? (sum + line[c]) & 0xff : line[c] & 0xff;
            if (c >= c0) out[c - c0] = sum == 255 ? 0 : sum;      // 255 marks "no data"
        }
        return out;
    }

    /** Groups of touching pixels at least {@code above} metres tall, each as a circle (small) or an outline (large). */
    static List<Map<String, Object>> areas(Grid g, double lat, double lng, double reach, double above) {
        int rows = g.h.length, cols = rows == 0 ? 0 : g.h[0].length;
        double ground = g.step * Math.cos(Math.toRadians(lat));                 // metres on the ground per pixel
        double cy = (g.north - mercatorY(lat)) / g.step, cx = (mercatorX(lng) - g.west) / g.step;
        boolean[][] seen = new boolean[rows][cols];
        List<Map<String, Object>> out = new ArrayList<>();
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                if (seen[r][c] || g.h[r][c] < above) continue;
                List<int[]> blob = new ArrayList<>();
                ArrayDeque<int[]> todo = new ArrayDeque<>();
                todo.add(new int[]{r, c});
                seen[r][c] = true;
                int top = 0;
                boolean near = false;
                while (!todo.isEmpty()) {
                    int[] p = todo.poll();
                    blob.add(p);
                    top = Math.max(top, g.h[p[0]][p[1]]);
                    near |= Math.hypot(p[0] - cy, p[1] - cx) * ground <= reach;
                    for (int dr = -1; dr <= 1; dr++)
                        for (int dc = -1; dc <= 1; dc++) {
                            int rr = p[0] + dr, cc = p[1] + dc;
                            if (rr < 0 || cc < 0 || rr >= rows || cc >= cols || seen[rr][cc] || g.h[rr][cc] < above) continue;
                            seen[rr][cc] = true;
                            todo.add(new int[]{rr, cc});
                        }
                }
                if (!near || blob.size() < 3) continue;                         // a lone pixel or two is noise
                // A wood is cut into squares, so that a ring of trees doesn't close off the field inside it
                int cell = Math.max(4, (int) Math.round(CELL / ground));
                Map<Long, List<int[]>> parts = new LinkedHashMap<>();
                boolean whole = blob.size() * ground * ground <= 250;
                for (int[] p : blob) parts.computeIfAbsent(whole ? 0L : (long) (p[0] / cell) * 100000 + p[1] / cell, k -> new ArrayList<>()).add(p);
                for (List<int[]> part : parts.values()) out.add(area(g, part, ground, cy, cx, parts.size() == 1));
            }
        }
        out.sort(Comparator.comparingDouble(a -> (double) a.get("away")));          // if there are too many, keep the nearest
        List<Map<String, Object>> kept = new ArrayList<>(out.subList(0, Math.min(MAX_AREAS, out.size())));
        kept.forEach(a -> a.remove("away"));
        return kept;
    }

    private static Map<String, Object> area(Grid g, List<int[]> part, double ground, double cy, double cx, boolean alone) {
        double mr = 0, mc = 0, far = 0;
        int top = 0;
        for (int[] p : part) { mr += p[0]; mc += p[1]; top = Math.max(top, g.h[p[0]][p[1]]); }
        mr /= part.size();
        mc /= part.size();
        for (int[] p : part) far = Math.max(far, Math.hypot(p[0] - mr, p[1] - mc));
        Map<String, Object> a = new LinkedHashMap<>();
        boolean round = part.size() < 3 || far * ground <= 9;
        a.put("label", (alone && round ? "tree, about " : "trees, up to ") + top + " m");
        a.put("height", (double) top);
        a.put("source", SOURCE);
        if (round) {
            a.put("centre", Map.of("lat", g.lat(mr + 0.5), "lng", g.lng(mc + 0.5)));
            a.put("radius", Math.round((far * ground + ground + MARGIN) * 10) / 10.0);
        } else {
            List<Map<String, Double>> outline = new ArrayList<>();
            for (double[] p : widen(hull(part), MARGIN / ground + 1)) outline.add(Map.of("lat", g.lat(p[0] + 0.5), "lng", g.lng(p[1] + 0.5)));
            if (outline.size() < 3) {
                a.put("centre", Map.of("lat", g.lat(mr + 0.5), "lng", g.lng(mc + 0.5)));
                a.put("radius", Math.round((far * ground + ground + MARGIN) * 10) / 10.0);
            } else a.put("polygon", outline);
        }
        a.put("away", Math.hypot(mr - cy, mc - cx));
        return a;
    }

    /** The smallest outline with no dents that holds every pixel (row, column). It can only cover more than the trees. */
    static List<double[]> hull(List<int[]> points) {
        List<int[]> p = new ArrayList<>(points);
        p.sort((a, b) -> a[0] != b[0] ? Integer.compare(a[0], b[0]) : Integer.compare(a[1], b[1]));
        List<int[]> h = new ArrayList<>();
        for (int pass = 0; pass < 2; pass++) {
            int base = h.size();
            for (int i = 0; i < p.size(); i++) {
                int[] q = p.get(pass == 0 ? i : p.size() - 1 - i);
                while (h.size() >= base + 2 && cross(h.get(h.size() - 2), h.get(h.size() - 1), q) <= 0) h.remove(h.size() - 1);
                h.add(q);
            }
            h.remove(h.size() - 1);
        }
        List<double[]> out = new ArrayList<>();
        for (int[] q : h) out.add(new double[]{q[0], q[1]});
        return out;
    }

    private static long cross(int[] o, int[] a, int[] b) {
        return (long) (a[0] - o[0]) * (b[1] - o[1]) - (long) (a[1] - o[1]) * (b[0] - o[0]);
    }

    /** Every corner pushed out from the middle by this many pixels. */
    static List<double[]> widen(List<double[]> outline, double by) {
        double mr = 0, mc = 0;
        for (double[] p : outline) { mr += p[0] / outline.size(); mc += p[1] / outline.size(); }
        List<double[]> out = new ArrayList<>();
        for (double[] p : outline) {
            double d = Math.max(1e-9, Math.hypot(p[0] - mr, p[1] - mc));
            out.add(new double[]{p[0] + (p[0] - mr) * by / d, p[1] + (p[1] - mc) * by / d});
        }
        return out;
    }
}

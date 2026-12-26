package server.handover;

import java.util.List;
import java.util.Map;

/** The heights of a place (its {@code .heights.json}, docs/places.md), in metres east and north of its centre. */
public final class Ground {
    public final double lat, lng;
    private final double step, half;
    private final int size;
    private final float[] heights;

    public Ground(double lat, double lng, double step, int size, float[] heights) {
        this.lat = lat;
        this.lng = lng;
        this.step = step;
        this.size = size;
        this.half = (size - 1) * step / 2;
        this.heights = heights;
    }

    /** @param json the file, read with GsonUtils */
    public static Ground read(Object json) {
        Map<?, ?> m = (Map<?, ?>) json, c = (Map<?, ?>) m.get("centre");
        List<?> h = (List<?>) m.get("heights");
        float[] heights = new float[h.size()];
        for (int i = 0; i < heights.length; i++) heights[i] = ((Number) h.get(i)).floatValue() / 10;      // decimetres
        return new Ground(num(c.get("lat")), num(c.get("lng")), num(m.get("step")), (int) num(m.get("size")), heights);
    }

    private static double num(Object o) {
        return ((Number) o).doubleValue();
    }

    /** Metres above the ground at the centre; beyond the edge, the height at the edge. */
    public double at(double x, double y) {
        double c = Math.max(0, Math.min(size - 1.001, (x + half) / step)), r = Math.max(0, Math.min(size - 1.001, (half - y) / step));
        int j = (int) c, i = (int) r, n = i * size + j;
        c -= j;
        r -= i;
        return (heights[n] * (1 - c) + heights[n + 1] * c) * (1 - r) + (heights[n + size] * (1 - c) + heights[n + size + 1] * c) * r;
    }

    /** Whether nothing of the ground stands between two points, whose heights are above the ground under them. */
    public boolean clear(double x1, double y1, double h1, double x2, double y2, double h2) {
        double a = at(x1, y1) + h1, b = at(x2, y2) + h2, d = Math.hypot(x2 - x1, y2 - y1);
        int n = (int) Math.ceil(d / 15);
        for (int i = 1; i < n; i++) {
            double t = (double) i / n;
            if (at(x1 + (x2 - x1) * t, y1 + (y2 - y1) * t) > a + (b - a) * t) return false;
        }
        return true;
    }

    public double x(double longitude) {
        return (longitude - lng) * 111320 * Math.cos(Math.toRadians(lat));
    }

    public double y(double latitude) {
        return (latitude - lat) * 111320;
    }

    public double latitude(double y) {
        return lat + y / 111320;
    }

    public double longitude(double x) {
        return lng + x / (111320 * Math.cos(Math.toRadians(lat)));
    }
}

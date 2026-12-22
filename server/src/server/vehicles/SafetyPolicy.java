package server.vehicles;

import server.model.Coordinate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Limits every mission the gateway sends to a real vehicle. Set by the scenario's "realVehicles" block.
 *
 * <p>These checks are a second line of defence. The vehicle's own limits (DJI geofencing and max altitude,
 * PX4/ArduPilot fences) and the pilot on the remote controller stay the first: the pilot can always take over,
 * and HARIS never sends take-off or landing.
 */
public class SafetyPolicy {

    /** UK Open category ceiling; no scenario can raise the limit above this. */
    public static final double HARD_MAX_ALTITUDE = 120;
    public static final double HARD_MAX_SPEED = 15;

    final double maxAltitude;       // metres above take-off
    final double minAltitude;
    final double cruiseAltitude;    // altitude for missions; with height layers, the lowest of them
    final double layerSpacing;      // metres between one drone's flying height and the next; 0 = all fly at cruiseAltitude
    final double maxSpeed;          // m/s
    final double arrivalRadius;     // metres: a waypoint counts as reached within this distance
    final double staleSeconds;      // no telemetry for this long: link "stale", no new commands
    final double lostSeconds;       // no telemetry for this long: link "lost", the agent's task is dropped
    final double linkLossSeconds;   // the vehicle's own rule: no answer from HARIS for this long -> linkLossAction
    final String linkLossAction;    // hold | rth
    final Coordinate fenceCentre;   // circle fence, or null when a polygon is used
    final double fenceRadius;
    final List<Coordinate> fencePolygon;
    final List<KeepOut> keepOut;    // no-fly areas inside the fence (trees, buildings), at every height

    /** A no-fly area: a circle, or a polygon. HARIS sends no drone into or across one, whatever the height. */
    static final class KeepOut {
        final String label;
        final Coordinate centre;
        final double radius;
        final List<Coordinate> polygon;

        KeepOut(String label, Coordinate centre, double radius, List<Coordinate> polygon) {
            this.label = label;
            this.centre = centre;
            this.radius = radius;
            this.polygon = polygon;
        }

        boolean contains(Coordinate c) {
            return polygon != null ? insidePolygon(c, polygon) : centre.getDistance(c) <= radius;
        }

        Map<String, Object> describe() {
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("label", label);
            if (polygon != null) m.put("polygon", points(polygon));
            else {
                m.put("centre", Map.of("lat", centre.getLatitude(), "lng", centre.getLongitude()));
                m.put("radius", radius);
            }
            return m;
        }
    }

    static final int MAX_KEEP_OUT = 200;
    // Two drones' barometers can disagree by a metre or more, so layers closer than this wouldn't keep them apart
    public static final double MIN_LAYER_SPACING = 2;
    public static final double MAX_LAYER_SPACING = 20;

    /** How many different flying heights fit between cruiseAltitude and maxAltitude. */
    int layers() {
        return layerSpacing <= 0 ? 1 : 1 + (int) Math.floor((maxAltitude - cruiseAltitude + 1e-6) / layerSpacing);
    }

    /**
     * The flying height of the drone in this layer (0 is the lowest). Never above maxAltitude: when there are more
     * drones than heights, the heights are shared out again from the lowest.
     */
    double heightFor(int layer) {
        return cruiseAltitude + (Math.max(0, layer) % layers()) * layerSpacing;
    }

    private SafetyPolicy(Map<?, ?> json, Coordinate defaultCentre) {
        maxAltitude = Math.min(HARD_MAX_ALTITUDE, num(json, "maxAltitude", 40));
        minAltitude = Math.max(2, Math.min(maxAltitude, num(json, "minAltitude", 10)));
        cruiseAltitude = Math.max(minAltitude, Math.min(maxAltitude, num(json, "cruiseAltitude", 25)));
        double spacing = num(json, "layerSpacing", 0);
        layerSpacing = spacing < MIN_LAYER_SPACING ? 0 : Math.min(MAX_LAYER_SPACING, spacing);
        maxSpeed = Math.max(0.5, Math.min(HARD_MAX_SPEED, num(json, "maxSpeed", 5)));
        arrivalRadius = Math.max(1, num(json, "arrivalRadius", 4));
        staleSeconds = Math.max(1, num(json, "staleSeconds", 3));
        lostSeconds = Math.max(staleSeconds, num(json, "lostSeconds", 15));
        linkLossSeconds = Math.max(1, num(json, "linkLossSeconds", 5));
        linkLossAction = "rth".equals(json.get("linkLossAction")) ? "rth" : "hold";

        Object fence = json.get("geofence");
        List<Coordinate> poly = new ArrayList<>();
        Coordinate centre = defaultCentre;
        double radius = 300;
        if (fence instanceof Map<?, ?> f) {
            if (f.get("polygon") instanceof List<?> pts) {
                for (Object p : pts) {
                    Coordinate c = coord(p);
                    if (c != null) poly.add(c);
                }
            }
            Coordinate c = coord(f.get("centre"));
            if (c != null) centre = c;
            radius = num(f, "radius", radius);
        }
        fencePolygon = poly.size() >= 3 ? poly : null;
        fenceCentre = fencePolygon == null ? centre : null;
        fenceRadius = radius;

        List<KeepOut> areas = new ArrayList<>();
        if (json.get("keepOut") instanceof List<?> list) {
            for (Object o : list) {
                if (!(o instanceof Map<?, ?> a) || areas.size() >= MAX_KEEP_OUT) continue;
                String label = a.get("label") instanceof String l && !l.isBlank() ? l.strip() : "no-fly area";
                label = label.replaceAll("[;\\r\\n]", " ");
                if (label.length() > 40) label = label.substring(0, 40);
                List<Coordinate> shape = new ArrayList<>();
                if (a.get("polygon") instanceof List<?> pts)
                    for (Object p : pts) {
                        Coordinate q = coord(p);
                        if (q != null) shape.add(q);
                    }
                Coordinate at = coord(a.get("centre"));
                double r = num(a, "radius", 0);
                if (shape.size() >= 3) areas.add(new KeepOut(label, null, 0, shape));
                else if (at != null && r > 0) areas.add(new KeepOut(label, at, r, null));
            }
        }
        keepOut = List.copyOf(areas);
    }

    /** @return the policy, or null when the scenario has no "realVehicles" block (real vehicles are then refused). */
    static SafetyPolicy fromScenario(Object json, Coordinate defaultCentre) {
        if (json instanceof Boolean b && b) return new SafetyPolicy(Map.of(), defaultCentre);
        if (json instanceof Map<?, ?> m && !Boolean.FALSE.equals(m.get("enabled"))) return new SafetyPolicy(m, defaultCentre);
        return null;
    }

    /** True when the fence is usable (a polygon, or a circle with a centre). */
    boolean hasFence() {
        return fencePolygon != null || fenceCentre != null;
    }

    /** Inside the fence and in no no-fly area. */
    boolean insideFence(Coordinate c) {
        return insideOuterFence(c) && keepOutAt(c) == null;
    }

    boolean insideOuterFence(Coordinate c) {
        if (fencePolygon != null) return insidePolygon(c, fencePolygon);
        return fenceCentre != null && fenceCentre.getDistance(c) <= fenceRadius;
    }

    /** The label of the no-fly area this point is in, or null. */
    String keepOutAt(Coordinate c) {
        for (KeepOut k : keepOut) if (k.contains(c)) return k.label;
        return null;
    }

    /** @return null if the waypoint is allowed, otherwise the reason it is not. */
    String check(Coordinate c, double altitude) {
        if (!insideOuterFence(c)) return "outside the geofence";
        String area = keepOutAt(c);
        if (area != null) return "in a no-fly area (" + area + ")";
        if (altitude > maxAltitude + 1e-6) return "above the altitude limit";
        if (altitude < minAltitude - 1e-6) return "below the minimum altitude";
        return null;
    }

    /**
     * As {@link #check}, for the whole straight line from one point to the next (about every metre), because a line
     * between two allowed points can still cross a no-fly area or cut the corner of a fence.
     */
    String checkLeg(Coordinate from, Coordinate to, double altitude) {
        String end = check(to, altitude);
        if (end != null || from == null) return end;
        int n = (int) Math.max(1, Math.min(5000, from.getDistance(to)));
        // Not the start itself: a drone that is already outside may still be sent back in
        for (int i = 1; i < n; i++) {
            Coordinate c = new Coordinate(from.getLatitude() + (to.getLatitude() - from.getLatitude()) * i / n,
                    from.getLongitude() + (to.getLongitude() - from.getLongitude()) * i / n);
            if (!insideOuterFence(c)) return "across the geofence";
            String area = keepOutAt(c);
            if (area != null) return "across a no-fly area (" + area + ")";
        }
        return null;
    }

    private static List<Map<String, Double>> points(List<Coordinate> list) {
        List<Map<String, Double>> pts = new ArrayList<>();
        for (Coordinate p : list) pts.add(Map.of("lat", p.getLatitude(), "lng", p.getLongitude()));
        return pts;
    }

    Map<String, Object> describe() {
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("maxAltitude", maxAltitude);
        m.put("minAltitude", minAltitude);
        m.put("cruiseAltitude", cruiseAltitude);
        m.put("layerSpacing", layerSpacing);
        m.put("layers", layers());
        m.put("maxSpeed", maxSpeed);
        m.put("arrivalRadius", arrivalRadius);
        m.put("linkLossSeconds", linkLossSeconds);
        m.put("linkLossAction", linkLossAction);
        Map<String, Object> fence = new java.util.LinkedHashMap<>();
        if (fencePolygon != null) {
            List<Map<String, Double>> pts = new ArrayList<>();
            for (Coordinate p : fencePolygon) pts.add(Map.of("lat", p.getLatitude(), "lng", p.getLongitude()));
            fence.put("polygon", pts);
        } else if (fenceCentre != null) {
            fence.put("centre", Map.of("lat", fenceCentre.getLatitude(), "lng", fenceCentre.getLongitude()));
            fence.put("radius", fenceRadius);
        }
        m.put("geofence", fence);
        if (!keepOut.isEmpty()) {
            List<Map<String, Object>> areas = new ArrayList<>();
            for (KeepOut k : keepOut) areas.add(k.describe());
            m.put("keepOut", areas);
        }
        return m;
    }

    private static boolean insidePolygon(Coordinate c, List<Coordinate> poly) {
        boolean in = false;
        double x = c.getLongitude(), y = c.getLatitude();
        for (int i = 0, j = poly.size() - 1; i < poly.size(); j = i++) {
            double xi = poly.get(i).getLongitude(), yi = poly.get(i).getLatitude();
            double xj = poly.get(j).getLongitude(), yj = poly.get(j).getLatitude();
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) in = !in;
        }
        return in;
    }

    static Coordinate coord(Object o) {
        if (o instanceof Map<?, ?> m && m.get("lat") instanceof Number la && (m.get("lng") instanceof Number || m.get("lon") instanceof Number)) {
            Number lo = m.get("lng") instanceof Number n ? n : (Number) m.get("lon");
            return new Coordinate(la.doubleValue(), lo.doubleValue());
        }
        return null;
    }

    static double num(Map<?, ?> m, String k, double def) {
        return m.get(k) instanceof Number n && !Double.isNaN(n.doubleValue()) ? n.doubleValue() : def;
    }
}

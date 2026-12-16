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
    final double cruiseAltitude;    // altitude for missions
    final double maxSpeed;          // m/s
    final double arrivalRadius;     // metres: a waypoint counts as reached within this distance
    final double staleSeconds;      // no telemetry for this long: link "stale", no new commands
    final double lostSeconds;       // no telemetry for this long: link "lost", the agent's task is dropped
    final double linkLossSeconds;   // the vehicle's own rule: no answer from HARIS for this long -> linkLossAction
    final String linkLossAction;    // hold | rth
    final Coordinate fenceCentre;   // circle fence, or null when a polygon is used
    final double fenceRadius;
    final List<Coordinate> fencePolygon;

    private SafetyPolicy(Map<?, ?> json, Coordinate defaultCentre) {
        maxAltitude = Math.min(HARD_MAX_ALTITUDE, num(json, "maxAltitude", 40));
        minAltitude = Math.max(2, Math.min(maxAltitude, num(json, "minAltitude", 10)));
        cruiseAltitude = Math.max(minAltitude, Math.min(maxAltitude, num(json, "cruiseAltitude", 25)));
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

    boolean insideFence(Coordinate c) {
        if (fencePolygon != null) return insidePolygon(c, fencePolygon);
        return fenceCentre != null && fenceCentre.getDistance(c) <= fenceRadius;
    }

    /** @return null if the waypoint is allowed, otherwise the reason it is not. */
    String check(Coordinate c, double altitude) {
        if (!insideFence(c)) return "outside the geofence";
        if (altitude > maxAltitude + 1e-6) return "above the altitude limit";
        if (altitude < minAltitude - 1e-6) return "below the minimum altitude";
        return null;
    }

    Map<String, Object> describe() {
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("maxAltitude", maxAltitude);
        m.put("minAltitude", minAltitude);
        m.put("cruiseAltitude", cruiseAltitude);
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

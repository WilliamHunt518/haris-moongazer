package server.vehicles;

import org.junit.jupiter.api.Test;
import server.model.Coordinate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** The limits every real-vehicle mission is checked against. */
class SafetyPolicyTest {

    private static final Coordinate C = new Coordinate(50.9294, -1.4080);

    @Test
    void noBlockMeansNoRealVehicles() {
        assertNull(SafetyPolicy.fromScenario(null, C));
        assertNull(SafetyPolicy.fromScenario(false, C));
        assertNull(SafetyPolicy.fromScenario(Map.of("enabled", false), C));
        assertNotNull(SafetyPolicy.fromScenario(true, C));
    }

    @Test
    void circleFenceDefaultsToMissionCentre() {
        SafetyPolicy p = SafetyPolicy.fromScenario(Map.of(), C);
        assertNull(p.check(C, p.cruiseAltitude));
        assertEquals("outside the geofence", p.check(new Coordinate(50.9394, -1.4080), p.cruiseAltitude)); // ~1.1 km north
    }

    @Test
    void polygonFence() {
        List<Map<String, Double>> square = List.of(
                Map.of("lat", 50.92, "lng", -1.41), Map.of("lat", 50.92, "lng", -1.40),
                Map.of("lat", 50.93, "lng", -1.40), Map.of("lat", 50.93, "lng", -1.41));
        SafetyPolicy p = SafetyPolicy.fromScenario(Map.of("geofence", Map.of("polygon", square)), C);
        assertTrue(p.insideFence(new Coordinate(50.925, -1.405)));
        assertFalse(p.insideFence(new Coordinate(50.935, -1.405)));
    }

    @Test
    void scenarioCannotRaiseHardLimits() {
        SafetyPolicy p = SafetyPolicy.fromScenario(Map.of("maxAltitude", 500.0, "maxSpeed", 60.0, "cruiseAltitude", 300.0), C);
        assertEquals(SafetyPolicy.HARD_MAX_ALTITUDE, p.maxAltitude);
        assertEquals(SafetyPolicy.HARD_MAX_SPEED, p.maxSpeed);
        assertTrue(p.cruiseAltitude <= p.maxAltitude);
        assertEquals("above the altitude limit", p.check(C, 121));
        assertEquals("below the minimum altitude", p.check(C, 1));
    }

    @Test
    void noFlyAreasAreOutsideTheFence() {
        Map<String, Object> birch = Map.of("label", "birch", "centre", Map.of("lat", 50.92950, "lng", -1.4080), "radius", 4.0);
        SafetyPolicy p = SafetyPolicy.fromScenario(Map.of("geofence", Map.of("centre", Map.of("lat", 50.9294, "lng", -1.4080), "radius", 30.0),
                "keepOut", List.of(birch)), C);
        Coordinate south = new Coordinate(50.92932, -1.4080), north = new Coordinate(50.92962, -1.4080), east = new Coordinate(50.92932, -1.4078);
        assertEquals("in a no-fly area (birch)", p.check(new Coordinate(50.92951, -1.4080), p.cruiseAltitude));
        assertFalse(p.insideFence(new Coordinate(50.92951, -1.4080)));
        assertNull(p.check(north, p.cruiseAltitude));
        // both ends are allowed, the straight line between them is not
        assertEquals("across a no-fly area (birch)", p.checkLeg(south, north, p.cruiseAltitude));
        assertNull(p.checkLeg(south, east, p.cruiseAltitude));
        assertNull(p.checkLeg(null, north, p.cruiseAltitude));
        assertEquals(1, ((List<?>) p.describe().get("keepOut")).size());
    }

    @Test
    void aLegMayNotCutTheCornerOfAFence() {
        List<Map<String, Double>> ell = List.of(
                Map.of("lat", 50.9290, "lng", -1.4090), Map.of("lat", 50.9300, "lng", -1.4090), Map.of("lat", 50.9300, "lng", -1.4085),
                Map.of("lat", 50.9293, "lng", -1.4085), Map.of("lat", 50.9293, "lng", -1.4075), Map.of("lat", 50.9290, "lng", -1.4075));
        SafetyPolicy p = SafetyPolicy.fromScenario(Map.of("geofence", Map.of("polygon", ell)), C);
        Coordinate top = new Coordinate(50.9299, -1.4088), right = new Coordinate(50.9291, -1.4076);
        assertNull(p.check(top, p.cruiseAltitude));
        assertNull(p.check(right, p.cruiseAltitude));
        assertEquals("across the geofence", p.checkLeg(top, right, p.cruiseAltitude));
    }
}

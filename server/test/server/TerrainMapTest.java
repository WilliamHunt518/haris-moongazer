package server;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import server.model.Coordinate;
import server.model.terrain.Movement;
import server.model.terrain.TerrainMap;
import tool.GsonUtils;

import java.io.File;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Terrain routing: roads beat open ground, buildings and water block trucks, boats stay on water. */
class TerrainMapTest {
    // A 1 km square near 0,0. Degrees per metre are about 1/111195 at the equator.
    private static final double M = 1 / 111195.0;

    @BeforeAll
    static void gson() {
        GsonUtils.create();
    }

    private static double[] p(double xm, double ym) {
        return new double[]{xm * M, ym * M};
    }

    private static Coordinate c(double xm, double ym) {
        return new Coordinate(ym * M, xm * M);
    }

    private static Map<String, Object> feature(String cls, String type, Object coords) {
        return Map.of("type", "Feature", "properties", Map.of("class", cls),
                "geometry", Map.of("type", type, "coordinates", coords));
    }

    private static List<Double> pt(double xm, double ym) {
        double[] q = p(xm, ym);
        return List.of(q[0], q[1]);
    }

    /** Road around three sides of the square (west, north, east), a building block in the middle, a lake in the south. */
    private static TerrainMap synthetic() throws Exception {
        Object geo = Map.of("type", "FeatureCollection",
                "bbox", List.of(0.0, 0.0, 1000 * M, 1000 * M),
                "features", List.of(
                        feature("road", "LineString", List.of(pt(50, 50), pt(50, 950), pt(950, 950), pt(950, 50))),
                        feature("building", "Polygon", List.of(List.of(pt(300, 300), pt(700, 300), pt(700, 700), pt(300, 700), pt(300, 300)))),
                        feature("water", "Polygon", List.of(List.of(pt(200, 0), pt(800, 0), pt(800, 150), pt(200, 150), pt(200, 0))))
                ));
        File f = File.createTempFile("terrain", ".geojson");
        f.deleteOnExit();
        java.nio.file.Files.writeString(f.toPath(), GsonUtils.toJson(geo));
        return TerrainMap.load(f.getParent(), Map.of("file", f.getName(), "speeds", Map.of("road", 10.0, "open", 1.0)));
    }

    @Test
    void trucksTakeTheRoadAroundTheBlock() throws Exception {
        TerrainMap t = synthetic();
        // From the south-west to the south-east corner: the lake and the block are in the way, the road goes round
        TerrainMap.Plan plan = t.plan(c(50, 200), c(950, 200), Movement.GROUND);
        assertNotNull(plan);
        assertEquals(c(950, 200), plan.route().get(plan.route().size() - 1));
        // ~2.5 km of road at 10 m/s is far quicker than 900 m at 1 m/s
        assertTrue(plan.seconds() < 400, "took " + plan.seconds());
        for (Coordinate w : plan.route()) {
            assertTrue(t.speedAt(w, Movement.GROUND) > 0, "waypoint in a building or the lake: " + w);
        }
        // Should go via the north, past the top of the block
        assertTrue(plan.route().stream().anyMatch(w -> w.getLatitude() > 900 * M));
    }

    @Test
    void speedsFollowTheGround() throws Exception {
        TerrainMap t = synthetic();
        assertEquals(10, t.speedAt(c(50, 500), Movement.GROUND), 1e-9);
        assertEquals(1, t.speedAt(c(200, 500), Movement.GROUND), 1e-9);
        assertEquals(0, t.speedAt(c(500, 500), Movement.GROUND), 1e-9);
        assertEquals(0, t.speedAt(c(500, 75), Movement.GROUND), 1e-9);
        assertEquals(6, t.speedAt(c(500, 75), Movement.WATER), 1e-9);
        assertEquals(0, t.speedAt(c(50, 500), Movement.WATER), 1e-9);
    }

    @Test
    void boatsStayOnWaterAndReachTheShore() throws Exception {
        TerrainMap t = synthetic();
        TerrainMap.Plan plan = t.plan(c(250, 50), c(750, 120), Movement.WATER);
        assertNotNull(plan);
        // A point a little inland from the lake is reachable (to the shore), one far inland is not
        assertNotNull(t.plan(c(250, 50), c(500, 200), Movement.WATER));
        assertNull(t.plan(c(250, 50), c(500, 900), Movement.WATER));
    }

    @Test
    void straightLinesWhereNothingIsInTheWay() throws Exception {
        TerrainMap t = synthetic();
        // Along the west road: one straight leg
        TerrainMap.Plan plan = t.plan(c(50, 200), c(50, 800), Movement.GROUND);
        assertEquals(1, plan.route().size(), plan.route().toString());
        assertEquals(60, plan.seconds(), 2);
    }

    @Test
    void digitalTwinTerrainRoutesTrucksOnRoads() throws Exception {
        File geo = new File("web/terrain/DigitalTwin.geojson");
        if (!geo.exists()) return;
        TerrainMap t = TerrainMap.load("web", "terrain/DigitalTwin.geojson");
        Coordinate hub = new Coordinate(50.928955248687274, -1.40882186832185);
        Coordinate target = new Coordinate(50.93443792170355, -1.4063186432343766);
        long t0 = System.nanoTime();
        TerrainMap.Plan plan = t.plan(hub, target, Movement.GROUND);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertNotNull(plan);
        assertTrue(ms < 2000, "planning took " + ms + " ms");
        // Quicker than crossing it all on foot
        assertTrue(plan.seconds() < hub.getDistance(target) / 1.5);
    }
}

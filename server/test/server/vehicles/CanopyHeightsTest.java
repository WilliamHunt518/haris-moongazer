package server.vehicles;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Map;
import java.util.zip.Deflater;

import static org.junit.jupiter.api.Assertions.*;

/** Tree heights into suggested no-fly areas. The network is not used here. */
class CanopyHeightsTest {

    private static final double LAT = 50.9294, LNG = -1.4080;

    /** A grid of 1.2 m Mercator pixels with the point in its middle. */
    private static CanopyHeights.Grid grid(int size) {
        double step = 1.2;
        return new CanopyHeights.Grid(new int[size][size], CanopyHeights.mercatorX(LNG) - size / 2.0 * step, CanopyHeights.mercatorY(LAT) + size / 2.0 * step, step);
    }

    @Test
    void tileNames() {
        assertEquals("031313131", CanopyHeights.tileName(51.5, -0.12));      // London
        assertEquals("031313123", CanopyHeights.tileName(LAT, LNG));
        assertEquals(9, CanopyHeights.tileName(-33.9, 151.2).length());
    }

    @Test
    void aRowIsInflatedAndSummed() throws Exception {
        int[] heights = {0, 0, 5, 7, 7, 12, 255, 0};
        byte[] differences = new byte[heights.length];
        for (int i = 0; i < heights.length; i++) differences[i] = (byte) (heights[i] - (i == 0 ? 0 : heights[i - 1]));
        Deflater d = new Deflater();
        d.setInput(differences);
        d.finish();
        byte[] buffer = new byte[100];
        ByteArrayOutputStream packed = new ByteArrayOutputStream();
        packed.write(new byte[3]);                                           // the strip doesn't start at 0
        while (!d.finished()) packed.write(buffer, 0, d.deflate(buffer));
        byte[] data = packed.toByteArray();
        assertArrayEquals(new int[]{5, 7, 7, 12, 0}, CanopyHeights.row(data, 3, data.length - 3, heights.length, 2, 2, 6));   // 255 is "no data"
        assertThrows(java.io.IOException.class, () -> CanopyHeights.row(data, 3, data.length - 3, heights.length + 5, 2, 0, 3));
    }

    @Test
    void aSingleTreeBecomesACircleRoundIt() {
        CanopyHeights.Grid g = grid(100);
        for (int r = 30; r < 36; r++) for (int c = 60; c < 66; c++) g.h[r][c] = 14;
        g.h[80][80] = 20;                                                    // one pixel alone is noise
        List<Map<String, Object>> areas = CanopyHeights.areas(g, LAT, LNG, 60, 5);
        assertEquals(1, areas.size());
        Map<String, Object> tree = areas.get(0);
        assertEquals("tree, about 14 m", tree.get("label"));
        assertEquals(14.0, tree.get("height"));
        assertEquals(CanopyHeights.SOURCE, tree.get("source"));
        double radius = (double) tree.get("radius");
        assertTrue(radius > 4 && radius < 9, "radius " + radius);           // about 2.3 m to its corner, plus the margin
        Map<?, ?> centre = (Map<?, ?>) tree.get("centre");
        assertTrue((double) centre.get("lat") > LAT && (double) centre.get("lng") > LNG);   // north-east of the middle
        assertTrue(CanopyHeights.areas(g, LAT, LNG, 60, 15).isEmpty());      // nothing that tall
    }

    @Test
    void aRingOfTreesDoesNotCloseOffTheField() {
        CanopyHeights.Grid g = grid(160);
        for (int i = 20; i < 140; i++)
            for (int w = 0; w < 6; w++) { g.h[20 + w][i] = 10; g.h[134 + w][i] = 10; g.h[i][20 + w] = 10; g.h[i][134 + w] = 10; }
        List<Map<String, Object>> areas = CanopyHeights.areas(g, LAT, LNG, 80, 5);
        assertTrue(areas.size() > 8);
        SafetyPolicy p = SafetyPolicy.fromScenario(Map.of("geofence", Map.of("centre", Map.of("lat", LAT, "lng", LNG), "radius", 200.0), "keepOut", areas),
                new server.model.Coordinate(LAT, LNG));
        assertNull(p.check(new server.model.Coordinate(LAT, LNG), p.cruiseAltitude));                 // the middle stays open
        assertNotNull(p.check(new server.model.Coordinate(g.lat(22), g.lng(80)), p.cruiseAltitude));  // the trees don't
    }

    @Test
    void treesOutOfReachAreLeftOut() {
        CanopyHeights.Grid g = grid(300);
        for (int r = 2; r < 8; r++) for (int c = 2; c < 8; c++) g.h[r][c] = 9;   // about 150 m away
        assertTrue(CanopyHeights.areas(g, LAT, LNG, 30, 5).isEmpty());
    }
}

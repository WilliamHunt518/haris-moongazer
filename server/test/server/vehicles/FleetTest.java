package server.vehicles;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class FleetTest {

    private long time = 0;
    private final Fleet fleet = new Fleet() {
        @Override
        long now() {
            return time;
        }
    };

    @Test
    void refusesRequestsWithoutAHelper() {
        assertFalse(fleet.ask(Map.of("type", "setup")));
        assertEquals(false, fleet.view().get("running"));
    }

    @Test
    void handsEachRequestOverOnce() {
        fleet.report(Map.of("drones", List.of()));
        assertTrue(fleet.ask(Map.of("type", "check")));
        assertEquals(List.of(Map.of("type", "check")), fleet.report(Map.of()));
        assertEquals(List.of(), fleet.report(Map.of()));
    }

    @Test
    void dropsRequestsMadeBeforeTheHelperWentAway() {
        fleet.report(Map.of("drones", List.of("a")));
        assertTrue(fleet.ask(Map.of("type", "setup")));
        time += Fleet.HELPER_GONE_MS;
        assertEquals(false, fleet.view().get("running"));
        assertEquals(Map.of(), fleet.view().get("state"));
        assertEquals(List.of(), fleet.report(Map.of()));
    }

    @Test
    void sendsOnlyTheNewSamplesOfARangeWalk() {
        assertEquals(Map.of("running", false), fleet.range(null, 0));
        fleet.report(Map.of("note", "", "range", Map.of("links", List.of(), "walk", Map.of("id", 7L, "samples", List.of("a", "b", "c")))));
        assertEquals(List.of("a", "b", "c"), walk(null, 0).get("samples"));
        assertEquals(List.of("c"), walk("7", 2).get("samples"));
        assertEquals(2, walk("7", 2).get("from"));
        assertEquals(List.of(), walk("7", 99).get("samples"));
        assertEquals(List.of("a", "b", "c"), walk("6", 2).get("samples"), "the page still has an older walk");
        assertEquals(Map.of("note", ""), fleet.view().get("state"), "the Drones page doesn't need the walk");
    }

    private Map<?, ?> walk(String id, int have) {
        return (Map<?, ?>) fleet.range(id, have).get("walk");
    }
}

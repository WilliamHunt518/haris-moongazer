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
}

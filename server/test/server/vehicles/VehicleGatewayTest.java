package server.vehicles;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import server.Simulator;
import server.model.task.Task;

import java.io.File;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** A drone that comes back, and a hand-over that arrives just after an allocation. */
class VehicleGatewayTest {

    private static final Map<String, Object> HUB = Map.of("lat", 50.9294, "lng", -1.4080);

    @BeforeAll
    static void json() {
        tool.GsonUtils.create();     // as the server does when it starts
    }

    private static Simulator mission(File dir) throws Exception {
        Simulator sim = new Simulator();
        FieldMission mission = sim.getFieldMission();
        mission.setFolder(dir);
        mission.start();
        mission.setHub(HUB);
        Map<String, Object> m = new HashMap<>();
        m.put("geofence", Map.of("centre", HUB, "radius", 60.0));
        m.put("maxAltitude", 20.0);
        m.put("cruiseAltitude", 8.0);
        m.put("maxSpeed", 2.0);
        m.put("layerSpacing", 4.0);
        mission.setLimits(m);
        return sim;
    }

    private static Map<String, Object> report(String name, String board, String control, int handovers) {
        Map<String, Object> m = new HashMap<>();
        m.put("name", name);
        m.put("platform", "mavlink");
        m.put("position", Map.of("lat", 50.9294, "lng", -1.4081, "alt", 6.0));
        m.put("control", control);
        m.put("flightState", "flying");
        m.put("handovers", handovers);
        if (board != null) m.put("board", board);
        return m;
    }

    private static Map<?, ?> listed(VehicleGateway g, String id) {
        for (Map<String, Object> v : g.list()) if (id.equals(v.get("id"))) return v;
        return null;
    }

    @Test
    void theSameBoardComingBackIsTheSameVehicleAndWaitsForAFreshHandOver(@TempDir File dir) throws Exception {
        Simulator sim = mission(dir);
        VehicleGateway g = sim.getVehicleGateway();
        Map<String, Object> first = g.register(report("Drone 1", "36002900", "pilot", 0));
        Map<String, Object> other = g.register(report("Drone 2", "46003D00", "pilot", 0));
        String id = (String) first.get("id");
        assertNotEquals(id, other.get("id"));
        assertEquals(12.0, g.flyingHeight((String) other.get("id")));
        g.telemetry(id, (String) first.get("token"), report("Drone 1", "36002900", "haris", 1));
        assertEquals("haris", listed(g, id).get("control"));

        // its adapter restarts while the drone is still in the HARIS mode, and says so
        Map<String, Object> again = g.register(report("Drone 1", "36002900", "haris", 0));
        assertEquals(id, again.get("id"));                               // no second vehicle
        assertEquals(2, g.list().size());
        assertEquals(8.0, g.flyingHeight(id));                           // its own height, still
        assertNotEquals(first.get("token"), again.get("token"));
        assertEquals(403, assertThrows(VehicleGateway.Refused.class,
                () -> g.telemetry(id, (String) first.get("token"), report("Drone 1", "36002900", "haris", 0))).status);
        assertEquals(true, listed(g, id).get("needsHandover"));

        // a task for it changes nothing: it is only told to hold
        String token = (String) again.get("token");
        sim.getTaskController().createTask(Task.TASK_WAYPOINT, 50.9295, -1.4080);
        sim.getAllocator().runAutoAllocation();
        sim.getAllocator().confirmAllocation(sim.getState().getTempAllocation());
        Map<String, Object> answer = g.telemetry(id, token, report("Drone 1", "36002900", "haris", 0));
        assertEquals("hold", ((Map<?, ?>) answer.get("command")).get("type"));
        assertNull(sim.getState().getAgent(id).getTask());

        // the pilot hands over again between two reports: the adapter's count says so
        g.telemetry(id, token, report("Drone 1", "36002900", "haris", 1));
        assertEquals(false, listed(g, id).get("needsHandover"));
    }

    @Test
    void aNameAloneCountsOnlyOnceTheOldVehicleHasGoneQuiet(@TempDir File dir) throws Exception {
        Simulator sim = mission(dir);
        VehicleGateway g = sim.getVehicleGateway();
        Map<String, Object> a = g.register(report("ArduCopter", null, "pilot", 0));
        Map<String, Object> b = g.register(report("ArduCopter", null, "pilot", 0));   // a second live drone of that name
        assertNotEquals(a.get("id"), b.get("id"));
        Thread.sleep(3300);                                              // both quiet for longer than "stale"
        Map<String, Object> c = g.register(report("ArduCopter", null, "pilot", 0));
        assertEquals(a.get("id"), c.get("id"));
        assertEquals(2, g.list().size());
        assertEquals(false, listed(g, (String) c.get("id")).get("needsHandover"));   // its pilot has it: nothing to wait for
    }

    @Test
    void aHandOverHeardJustAfterAnAllocationGetsTheTask(@TempDir File dir) throws Exception {
        Simulator sim = mission(dir);
        VehicleGateway g = sim.getVehicleGateway();
        Map<String, Object> r = g.register(report("Drone 1", "36002900", "pilot", 0));
        String id = (String) r.get("id"), token = (String) r.get("token");
        // the pilot has handed over, but HARIS hasn't heard yet: the allocator passes the drone over
        sim.getTaskController().createTask(Task.TASK_WAYPOINT, 50.9295, -1.4080);
        sim.getAllocator().runAutoAllocation();
        sim.getAllocator().confirmAllocation(sim.getState().getTempAllocation());
        assertNull(sim.getState().getAgent(id).getTask());

        g.telemetry(id, token, report("Drone 1", "36002900", "haris", 1));
        g.allocateForLateHandover();                                     // the simulator does this on its next tick
        assertNotNull(sim.getState().getAgent(id).getTask());
        Map<String, Object> answer = g.telemetry(id, token, report("Drone 1", "36002900", "haris", 1));
        assertEquals("mission", ((Map<?, ?>) answer.get("command")).get("type"));
        assertEquals(List.of(8.0), ((List<?>) ((Map<?, ?>) answer.get("command")).get("waypoints")).stream()
                .map(w -> ((Map<?, ?>) w).get("alt")).toList());
    }
}

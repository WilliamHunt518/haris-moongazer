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

    private static Map<String, Object> flying(String control, double battery, double lat) {
        Map<String, Object> m = report("Drone 1", "36002900", control, 1);
        m.put("position", Map.of("lat", lat, "lng", -1.4080, "alt", 8.0));
        m.put("battery", battery);
        return m;
    }

    @Test
    void aTaskThatThePackCannotFinishIsNotSentAndIsFreed(@TempDir File dir) throws Exception {
        Simulator sim = mission(dir);
        VehicleGateway g = sim.getVehicleGateway();
        FieldMission mission = sim.getFieldMission();
        assertEquals(400, assertThrows(VehicleGateway.Refused.class,
                () -> mission.setPack(Map.of("name", "Drone 1", "flightSeconds", 5))).status);
        mission.setPack(Map.of("name", "Drone 1", "flightSeconds", 70, "landsAt", 35));
        Map<String, Object> r = g.register(flying("haris", 1.0, 50.9294));
        String id = (String) r.get("id"), token = (String) r.get("token");
        Map<?, ?> b = (Map<?, ?>) listed(g, id).get("battery");
        assertEquals(70.0, b.get("left"));
        assertNull(b.get("needs"));

        // 44 m out and 44 m back at 2 m/s, plus the descent, plus a quarter: about 65 s. It fits a full pack...
        sim.getTaskController().createTask(Task.TASK_WAYPOINT, 50.9298, -1.4080);
        sim.getAllocator().runAutoAllocation();
        sim.getAllocator().confirmAllocation(sim.getState().getTempAllocation());
        b = (Map<?, ?>) listed(g, id).get("battery");
        assertEquals(true, b.get("fits"));
        assertTrue((Double) b.get("needs") > 55 && (Double) b.get("needs") < 75, String.valueOf(b.get("needs")));

        // ...but not one that reports 60 percent: (0.60 - 0.35) / 0.65 of 70 s is 27 s
        Map<String, Object> answer = g.telemetry(id, token, flying("haris", 0.60, 50.9294));
        assertEquals("hold", ((Map<?, ?>) answer.get("command")).get("type"));
        assertNull(sim.getState().getAgent(id).getTask());               // freed for another drone
        b = (Map<?, ?>) listed(g, id).get("battery");
        assertEquals(27.0, b.get("left"));
        assertTrue(String.valueOf(b.get("note")).contains("was not sent"));

        // a fresh pack, said by the person: the same task now goes
        g.telemetry(id, token, flying("pilot", 0.60, 50.9294)).size();
        Map<String, Object> landed = flying("pilot", 0.60, 50.9294);
        landed.put("flightState", "landed");
        g.telemetry(id, token, landed);
        mission.setPack(Map.of("name", "Drone 1", "newPack", true));
        // ...once the operator has put it back: a task from before a pack change is set aside
        sim.getAllocator().runAutoAllocation();
        assertTrue(sim.getState().getTempAllocation().isEmpty());
        assertEquals(1, ((java.util.List<?>) mission.view().get("setAside")).size());
        mission.putBack(Map.of());
        sim.getAllocator().runAutoAllocation();
        sim.getAllocator().confirmAllocation(sim.getState().getTempAllocation());
        answer = g.telemetry(id, token, flying("haris", 1.0, 50.9294));
        g.allocateForLateHandover();
        answer = g.telemetry(id, token, flying("haris", 1.0, 50.9294));
        assertEquals("mission", ((Map<?, ?>) answer.get("command")).get("type"));
    }

    @Test
    void aDroneLandingOnLowBatteryIsLeftAloneAndItsTaskFreed(@TempDir File dir) throws Exception {
        Simulator sim = mission(dir);
        VehicleGateway g = sim.getVehicleGateway();
        Map<String, Object> r = g.register(flying("haris", 0.9, 50.9294));
        String id = (String) r.get("id"), token = (String) r.get("token");
        sim.getTaskController().createTask(Task.TASK_WAYPOINT, 50.9296, -1.4080);
        sim.getAllocator().runAutoAllocation();
        sim.getAllocator().confirmAllocation(sim.getState().getTempAllocation());
        assertEquals("mission", ((Map<?, ?>) g.telemetry(id, token, flying("haris", 0.9, 50.9294)).get("command")).get("type"));

        Map<String, Object> low = flying("pilot", 0.36, 50.9295);
        low.put("lowBattery", true);
        low.put("flightState", "landing");
        assertNull(g.telemetry(id, token, low).get("command"));          // nothing is sent
        assertEquals(true, ((Map<?, ?>) listed(g, id).get("battery")).get("low"));
        assertNull(sim.getState().getAgent(id).getTask());
        // the allocator passes it over, even if a report claimed HARIS had it
        low.put("control", "haris");
        g.telemetry(id, token, low);
        sim.getAllocator().runAutoAllocation();
        sim.getAllocator().confirmAllocation(sim.getState().getTempAllocation());
        assertNull(sim.getState().getAgent(id).getTask());
        assertNull(g.telemetry(id, token, low).get("command"));
        // landed and re-armed on the same pack: still left alone, until a fresh pack is reported
        Map<String, Object> again = flying("haris", 0.3, 50.9295);
        assertNull(g.telemetry(id, token, again).get("command"));
        assertEquals(true, ((Map<?, ?>) listed(g, id).get("battery")).get("low"));
        // on the ground, switched off and on: the adapter stops reporting it and HARIS takes the drone again
        Map<String, Object> ground = flying("pilot", 0.3, 50.9295);
        ground.put("flightState", "landed");
        ground.put("lowBattery", true);
        g.telemetry(id, token, ground);
        ground.remove("lowBattery");
        g.telemetry(id, token, ground);
        assertEquals(false, ((Map<?, ?>) listed(g, id).get("battery")).get("low"));
    }

    @Test
    void aTaskGivenDuringALowBatteryLandingIsNotFlownAfterThePackChange(@TempDir File dir) throws Exception {
        Simulator sim = mission(dir);
        VehicleGateway g = sim.getVehicleGateway();
        Map<String, Object> r = g.register(flying("haris", 0.9, 50.9294));
        String id = (String) r.get("id"), token = (String) r.get("token");
        Map<String, Object> low = flying("pilot", 0.36, 50.9294);
        low.put("lowBattery", true);
        low.put("flightState", "landing");
        g.telemetry(id, token, low);
        // the operator drags a task onto it while it is coming down, and confirms
        String task = sim.getTaskController().createTask(Task.TASK_WAYPOINT, 50.92945, -1.4080).getId();
        sim.getAllocator().putInTempAllocation(id, task);
        sim.getAllocator().confirmAllocation(sim.getState().getTempAllocation());
        g.telemetry(id, token, low);
        assertNull(sim.getState().getAgent(id).getAllocatedTaskId());
        // landed, pack changed, drone on again, take-off, hand-over
        Map<String, Object> ground = flying("pilot", 0.3, 50.9294);
        ground.put("flightState", "landed");
        ground.put("lowBattery", true);
        g.telemetry(id, token, ground);                      // down, on the old pack
        ground.remove("lowBattery");
        Thread.sleep(5);
        g.telemetry(id, token, ground);                      // switched off and on
        assertEquals(false, ((Map<?, ?>) listed(g, id).get("battery")).get("low"));
        g.telemetry(id, token, flying("pilot", 1.0, 50.9294));
        Map<?, ?> cmd = (Map<?, ?>) g.telemetry(id, token, flying("haris", 1.0, 50.9294)).get("command");
        sim.getVehicleGateway().allocateForLateHandover();
        cmd = (Map<?, ?>) g.telemetry(id, token, flying("haris", 1.0, 50.9294)).get("command");
        assertEquals("hold", cmd.get("type"));
        assertNull(sim.getState().getAgent(id).getTask());
        // the task is still there, set aside until the operator puts it back
        assertTrue(sim.getFieldMission().isSetAside(task));
        assertEquals(java.util.List.of(), sim.getFieldMission().view().get("openTasks"));
    }

    @Test
    void afterAPackChangeOnlyTheNewTaskIsSharedOut(@TempDir File dir) throws Exception {
        Simulator sim = mission(dir);
        VehicleGateway g = sim.getVehicleGateway();
        FieldMission mission = sim.getFieldMission();
        Map<String, Object> r = g.register(flying("haris", 0.9, 50.9294));
        String id = (String) r.get("id"), token = (String) r.get("token");
        // two tasks drawn during the flight; the first is being flown when the battery failsafe goes off
        String first = sim.getTaskController().createTask(Task.TASK_WAYPOINT, 50.92945, -1.4080).getId();
        sim.getAllocator().runAutoAllocation();
        sim.getAllocator().confirmAllocation(sim.getState().getTempAllocation());
        g.telemetry(id, token, flying("haris", 0.9, 50.9294));
        String second = sim.getTaskController().createTask(Task.TASK_WAYPOINT, 50.92949, -1.4080).getId();
        Map<String, Object> low = flying("pilot", 0.36, 50.9294);
        low.put("lowBattery", true);
        low.put("flightState", "landing");
        g.telemetry(id, token, low);
        Map<String, Object> ground = flying("pilot", 1.0, 50.9294);
        ground.put("flightState", "landed");
        ground.put("lowBattery", true);
        g.telemetry(id, token, ground);
        ground.remove("lowBattery");
        g.telemetry(id, token, ground);                      // pack changed, drone on again
        assertEquals(2, ((java.util.List<?>) mission.view().get("setAside")).size());
        assertEquals(java.util.List.of(), mission.view().get("openTasks"));

        // a new task after the pack change, take-off, hand-over, Run Auto Allocation, Confirm
        String third = sim.getTaskController().createTask(Task.TASK_WAYPOINT, 50.92953, -1.4080).getId();
        g.telemetry(id, token, flying("pilot", 1.0, 50.9294));
        g.telemetry(id, token, flying("haris", 1.0, 50.9294));
        sim.getAllocator().runAutoAllocation();
        sim.getAllocator().confirmAllocation(sim.getState().getTempAllocation());
        assertEquals(third, sim.getState().getAgent(id).getAllocatedTaskId());
        Map<?, ?> cmd = (Map<?, ?>) g.telemetry(id, token, flying("haris", 1.0, 50.9294)).get("command");
        assertEquals(third, cmd.get("taskId"));
        // the old ones wait until the operator puts them back
        mission.putBack(Map.of("tasks", java.util.List.of(second)));
        assertEquals(java.util.List.of(second), mission.view().get("openTasks"));
        assertTrue(mission.isSetAside(first));
    }

    @Test
    void aWarningComesBeforeTheLandingCharge(@TempDir File dir) throws Exception {
        Simulator sim = mission(dir);
        VehicleGateway g = sim.getVehicleGateway();
        Map<String, Object> r = g.register(flying("pilot", 0.6, 50.9294));
        String id = (String) r.get("id"), token = (String) r.get("token");
        assertEquals(false, ((Map<?, ?>) listed(g, id).get("battery")).get("soon"));
        g.telemetry(id, token, flying("pilot", 0.44, 50.9294));
        Map<?, ?> b = (Map<?, ?>) listed(g, id).get("battery");
        assertEquals(true, b.get("soon"));                    // no flight time given: the usual 35 % is assumed
        assertEquals(35L, b.get("soonAt"));
    }
}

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

    static Simulator mission(File dir) throws Exception {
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
        // the pilot has handed over, but HARIS hasn't heard yet: the drone gets the task all the same
        sim.getTaskController().createTask(Task.TASK_WAYPOINT, 50.9295, -1.4080);
        sim.getAllocator().runAutoAllocation();
        sim.getAllocator().confirmAllocation(sim.getState().getTempAllocation());
        assertNotNull(sim.getState().getAgent(id).getTask());

        g.telemetry(id, token, report("Drone 1", "36002900", "haris", 1));
        g.allocateForLateHandover();                                     // the simulator does this on its next tick
        assertNotNull(sim.getState().getAgent(id).getTask());
        Map<String, Object> answer = g.telemetry(id, token, report("Drone 1", "36002900", "haris", 1));
        // ...and holds still with it until a person says go
        assertEquals("hold", ((Map<?, ?>) answer.get("command")).get("type"));
        assertEquals(true, listed(g, id).get("awaitingGo"));
        g.operatorCommand(id, "resume");
        answer = g.telemetry(id, token, report("Drone 1", "36002900", "haris", 1));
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
        g.operatorCommand(id, "resume");                                 // "Fly it": after a hand-over it waits for that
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
    void aPlottedPathIsCheckedBeforeTakeOffAndFlownFromWhereTheDroneIs(@TempDir File dir) throws Exception {
        Simulator sim = mission(dir);
        VehicleGateway g = sim.getVehicleGateway();
        FieldMission mission = sim.getFieldMission();
        // outside the 60 m fence: not kept, with the reason
        VehicleGateway.Refused no = org.junit.jupiter.api.Assertions.assertThrows(VehicleGateway.Refused.class, () -> mission.path("plot",
                Map.of("points", java.util.List.of(java.util.List.of(50.9295, -1.4080), java.util.List.of(50.9310, -1.4080)))));
        assertTrue(no.getMessage().contains("Not kept"), no.getMessage());
        // a 22 m leg north of the hub, plotted before any drone has joined
        mission.path("plot", Map.of("points", java.util.List.of(java.util.List.of(50.9295, -1.4080), java.util.List.of(50.9297, -1.4080))));
        Map<?, ?> p = (Map<?, ?>) ((java.util.List<?>) mission.view().get("paths")).get(0);
        assertEquals(true, p.get("plotted"));
        assertNull(p.get("problem"));
        Map<?, ?> check = (Map<?, ?>) p.get("check");
        assertTrue(check.get("fromHub") instanceof Map<?, ?>);

        // a drone 11 m south of its first corner, with a pack too short for it, then one long enough
        Map<String, Object> r = g.register(flying("haris", 1.0, 50.9294));
        String id = (String) r.get("id"), token = (String) r.get("token");
        g.telemetry(id, token, flying("haris", 1.0, 50.9294));
        mission.setPack(Map.of("name", "Drone 1", "flightSeconds", 30, "landsAt", 35));
        p = (Map<?, ?>) ((java.util.List<?>) mission.view().get("paths")).get(0);
        Map<?, ?> d = (Map<?, ?>) ((java.util.List<?>) ((Map<?, ?>) p.get("check")).get("drones")).get(0);
        assertTrue(((Number) d.get("seconds")).doubleValue() > 30, String.valueOf(d));       // about 67 m at 1 m/s, and the landing
        assertTrue(String.valueOf(((Map<?, ?>) p.get("notReady")).get(id)).contains("the pack has about"));
        mission.setPack(Map.of("name", "Drone 1", "flightSeconds", 240, "landsAt", 35));
        p = (Map<?, ?>) ((java.util.List<?>) mission.view().get("paths")).get(0);
        assertNull(((Map<?, ?>) p.get("notReady")).get(id));          // no "fly it to the start first": it starts where the drone is
        mission.path("fly", Map.of("vehicle", id, "path", p.get("id"), "speed", 1.0));
        Map<?, ?> cmd = (Map<?, ?>) g.telemetry(id, token, flying("haris", 1.0, 50.9294)).get("command");
        java.util.List<?> wps = (java.util.List<?>) cmd.get("waypoints");
        Map<?, ?> last = (Map<?, ?>) wps.get(wps.size() - 1);
        assertEquals(50.9294, ((Number) last.get("lat")).doubleValue(), 1e-6);                // and it comes back there
    }

    @Test
    void aPatrolGivenToALandedDroneByNameHoldsAfterTheHandOverUntilFlyIt(@TempDir File dir) throws Exception {
        Simulator sim = mission(dir);
        VehicleGateway g = sim.getVehicleGateway();
        FieldMission mission = sim.getFieldMission();
        // Drone 1 is on the ground with the pilot in control, as on the day
        Map<String, Object> ground = flying("pilot", 1.0, 50.9294);
        ground.put("flightState", "landed");
        Map<String, Object> r = g.register(ground);
        String id = (String) r.get("id"), token = (String) r.get("token");
        g.telemetry(id, token, ground);
        String patrol = sim.getTaskController().createPatrolTask(java.util.List.of(new server.model.Coordinate(50.92945, -1.4080),
                new server.model.Coordinate(50.92955, -1.4080), new server.model.Coordinate(50.92955, -1.4079))).getId();
        Map<?, ?> t = (Map<?, ?>) ((java.util.List<?>) mission.view().get("tasks")).get(0);
        assertEquals("patrol", t.get("kind"));
        assertEquals(java.util.List.of(), t.get("drones"));
        // given by name, it has the task while still on the ground
        mission.give(Map.of("task", patrol, "vehicle", id));
        t = (Map<?, ?>) ((java.util.List<?>) mission.view().get("tasks")).get(0);
        assertEquals(java.util.List.of(id), t.get("drones"));
        assertNull(g.telemetry(id, token, ground).get("command"));
        // take-off and Loiter: still nothing sent. Hand-over: it holds still, with the task
        assertNull(g.telemetry(id, token, flying("pilot", 1.0, 50.9294)).get("command"));
        Map<?, ?> cmd = (Map<?, ?>) g.telemetry(id, token, flying("haris", 1.0, 50.9294)).get("command");
        assertEquals("hold", cmd.get("type"));
        assertEquals(true, listed(g, id).get("awaitingGo"));
        // "Fly it": the patrol goes out
        g.operatorCommand(id, "resume");
        cmd = (Map<?, ?>) g.telemetry(id, token, flying("haris", 1.0, 50.9294)).get("command");
        assertEquals("mission", cmd.get("type"));
        assertEquals(patrol, cmd.get("taskId"));
        // taken off again by name: it holds
        mission.give(Map.of("task", patrol));
        assertEquals("hold", ((Map<?, ?>) g.telemetry(id, token, flying("haris", 1.0, 50.9294)).get("command")).get("type"));
    }

    private static Map<String, Object> at(String name, String board, String control, double lat, double lng) {
        Map<String, Object> m = report(name, board, control, 1);
        m.put("position", Map.of("lat", lat, "lng", lng, "alt", 8.0));
        m.put("battery", 1.0);
        return m;
    }

    @Test
    void autoAllocationGivesATaskToADroneItsPilotStillHasAndItWaitsForFlyIt(@TempDir File dir) throws Exception {
        Simulator sim = mission(dir);
        VehicleGateway g = sim.getVehicleGateway();
        // Drone 1 is on the ground with its pilot; Drone 2 has been handed over and holds with a task given by name
        Map<String, Object> ground = at("Drone 1", "36002900", "pilot", 50.9294, -1.4080);
        ground.put("flightState", "landed");
        Map<String, Object> r = g.register(ground);
        String id = (String) r.get("id"), token = (String) r.get("token");
        g.telemetry(id, token, ground);
        Map<String, Object> r2 = g.register(at("Drone 2", "46003D00", "pilot", 50.9296, -1.4081));
        String id2 = (String) r2.get("id"), token2 = (String) r2.get("token");
        g.telemetry(id2, token2, at("Drone 2", "46003D00", "pilot", 50.9296, -1.4081));
        String first = sim.getTaskController().createTask(Task.TASK_WAYPOINT, 50.92965, -1.40815).getId();
        sim.getFieldMission().give(Map.of("task", first, "vehicle", id2));
        g.telemetry(id2, token2, at("Drone 2", "46003D00", "haris", 50.9296, -1.4081));
        assertEquals("hold", ((Map<?, ?>) g.telemetry(id2, token2, at("Drone 2", "46003D00", "haris", 50.9296, -1.4081)).get("command")).get("type"));

        // Run Auto Allocation and Confirm: Drone 1 gets the patrol although its pilot has it
        String patrol = sim.getTaskController().createPatrolTask(List.of(new server.model.Coordinate(50.92945, -1.4080),
                new server.model.Coordinate(50.92955, -1.4080), new server.model.Coordinate(50.92955, -1.4079))).getId();
        assertEquals(true, sim.getState().getAgent(id).takesTasks());
        sim.getAllocator().runAutoAllocation();
        assertEquals(patrol, sim.getState().getTempAllocation().get(id));
        sim.getAllocator().confirmAllocation(sim.getState().getTempAllocation());
        assertEquals(patrol, sim.getState().getAgent(id).getAllocatedTaskId());
        assertNull(g.telemetry(id, token, ground).get("command"));
        // that confirm changed nothing for Drone 2, so it goes on waiting for its own go
        assertEquals("hold", ((Map<?, ?>) g.telemetry(id2, token2, at("Drone 2", "46003D00", "haris", 50.9296, -1.4081)).get("command")).get("type"));
        assertEquals(true, listed(g, id2).get("awaitingGo"));
        // Drone 1: take-off, hand-over, it holds; "Fly it" starts the patrol
        g.telemetry(id, token, at("Drone 1", "36002900", "pilot", 50.9294, -1.4080));
        Map<?, ?> cmd = (Map<?, ?>) g.telemetry(id, token, at("Drone 1", "36002900", "haris", 50.9294, -1.4080)).get("command");
        assertEquals("hold", cmd.get("type"));
        assertEquals(true, listed(g, id).get("awaitingGo"));
        g.operatorCommand(id, "resume");
        cmd = (Map<?, ?>) g.telemetry(id, token, at("Drone 1", "36002900", "haris", 50.9294, -1.4080)).get("command");
        assertEquals("mission", cmd.get("type"));
        assertEquals(patrol, cmd.get("taskId"));
    }

    @Test
    void aDroneHarisHoldsWithNoTaskStartsWhenAnAllocationIsConfirmed(@TempDir File dir) throws Exception {
        Simulator sim = mission(dir);
        VehicleGateway g = sim.getVehicleGateway();
        Map<String, Object> r = g.register(flying("pilot", 1.0, 50.9294));
        String id = (String) r.get("id"), token = (String) r.get("token");
        g.telemetry(id, token, flying("pilot", 1.0, 50.9294));
        g.telemetry(id, token, flying("haris", 1.0, 50.9294));
        Thread.sleep(5);
        sim.getTaskController().createTask(Task.TASK_WAYPOINT, 50.92945, -1.4080);
        sim.getAllocator().runAutoAllocation();
        sim.getAllocator().confirmAllocation(sim.getState().getTempAllocation());   // the operator's go for this drone
        assertEquals("mission", ((Map<?, ?>) g.telemetry(id, token, flying("haris", 1.0, 50.9294)).get("command")).get("type"));
    }

    @Test
    void aPatrolCountsFullLapsAndNotAFirstPartLap(@TempDir File dir) throws Exception {
        Simulator sim = mission(dir);
        VehicleGateway g = sim.getVehicleGateway();
        double[][] p = {{50.92945, -1.4080}, {50.92955, -1.4080}, {50.92955, -1.4079}};
        server.model.task.PatrolTask patrol = (server.model.task.PatrolTask) sim.getTaskController().createPatrolTask(List.of(
                new server.model.Coordinate(p[0][0], p[0][1]), new server.model.Coordinate(p[1][0], p[1][1]), new server.model.Coordinate(p[2][0], p[2][1])));
        // the drone joins at the third corner
        Map<String, Object> r = g.register(at("Drone 1", "36002900", "pilot", p[2][0], p[2][1]));
        String id = (String) r.get("id"), token = (String) r.get("token");
        g.telemetry(id, token, at("Drone 1", "36002900", "pilot", p[2][0], p[2][1]));
        sim.getFieldMission().give(Map.of("task", patrol.getId(), "vehicle", id));
        g.telemetry(id, token, at("Drone 1", "36002900", "haris", p[2][0], p[2][1]));
        g.operatorCommand(id, "resume");
        int[] order = {2, 0, 1, 2, 0, 1, 2, 0};
        int[] laps = {0, 0, 0, 0, 1, 1, 1, 2};       // the first pass of the start is not a full lap
        for (int i = 0; i < order.length; i++) {
            g.telemetry(id, token, at("Drone 1", "36002900", "haris", p[order[i]][0], p[order[i]][1]));
            for (int k = 0; k < 3; k++) patrol.step();
            assertEquals(laps[i], patrol.getLaps(), "after stop " + i);
        }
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

    // ----- Repeating a flown path -----

    static Map<String, Object> at(String control, double north, double east, double alt) {
        Map<String, Object> m = report("Drone 1", "36002900", control, "haris".equals(control) ? 1 : 0);
        m.put("position", Map.of("lat", 50.9294 + north / 111320, "lng", -1.4080 + east / (111320 * Math.cos(Math.toRadians(50.9294))), "alt", alt));
        return m;
    }

    /** A flown path: 10 m north, then 8 m east, climbing from 3 to 4 m, with a point every 0.5 m. */
    static FlownPath flown(double lowest) {
        FlownPath f = new FlownPath();
        f.id = "a";
        f.drone = "Drone 1";
        double t = 0;
        for (double d = 0; d <= 18; d += 0.5) {
            Map<?, ?> p = (Map<?, ?>) at("pilot", Math.min(10, d), Math.max(0, d - 10), 0).get("position");
            f.add(t += 0.5, (Double) p.get("lat"), (Double) p.get("lng"), lowest + d / 18);
        }
        return f;
    }

    private static Map<?, ?> path(VehicleGateway g, String id) {
        return (Map<?, ?>) listed(g, id).get("path");
    }

    @Test
    void aFlownPathIsRepeatedOnlyAfterTheHandOverAndFromItsStart(@TempDir File dir) throws Exception {
        Simulator sim = mission(dir);
        VehicleGateway g = sim.getVehicleGateway();
        Map<String, Object> r = g.register(at("pilot", 0, 0, 3));
        String id = (String) r.get("id"), token = (String) r.get("token");
        FlownPath f = flown(3);
        assertTrue(assertThrows(VehicleGateway.Refused.class, () -> g.flyPath(id, f, 1)).getMessage().contains("hand it over"));
        g.telemetry(id, token, at("haris", -6, 0, 3));
        assertTrue(g.refusePath(id, f, 1).contains("6 m to the north"), g.refusePath(id, f, 1));
        assertThrows(VehicleGateway.Refused.class, () -> g.flyPath(id, f, 1));
        assertTrue(String.valueOf(path(g, id).get("note")).startsWith("Not started: fly it to the start"));     // stays to be read
        g.telemetry(id, token, at("haris", 1, 1, 3));
        assertEquals(400, assertThrows(VehicleGateway.Refused.class, () -> g.flyPath(id, f, 9)).status);
        g.flyPath(id, f, 1);
        Map<?, ?> c = (Map<?, ?>) g.telemetry(id, token, at("haris", 1, 1, 3)).get("command");
        assertEquals("mission", c.get("type"));
        assertEquals(true, c.get("asFlown"));
        assertEquals(1.0, c.get("speed"));
        List<?> w = (List<?>) c.get("waypoints");
        assertTrue(w.size() >= 3 && w.size() <= 5, String.valueOf(w.size()));       // the corner is kept, the straights are thinned
        assertEquals(4.0, ((Map<?, ?>) w.get(w.size() - 1)).get("alt"));             // at the heights it was flown

        Map<String, Object> done = at("haris", 10, 8, 4);
        done.put("command", Map.of("id", c.get("id"), "status", "done"));
        assertEquals("hold", ((Map<?, ?>) g.telemetry(id, token, done).get("command")).get("type"));
        assertNull(path(g, id).get("flying"));
        assertEquals("a", path(g, id).get("last"));
        assertEquals(true, path(g, id).get("finished"));                            // the map goes on showing it as flown
        g.telemetry(id, token, at("pilot", 10, 8, 4));
        assertNull(listed(g, id).get("override"));                                   // the next hand-over starts clean
    }

    /** The pilot needn't match the height of the start: up on the spot, or across first and then down. */
    @Test
    void harisGoesToTheHeightOfTheStartItself(@TempDir File dir) throws Exception {
        Simulator sim = mission(dir);
        VehicleGateway g = sim.getVehicleGateway();
        Map<String, Object> r = g.register(at("pilot", 0, 0, 3));
        String id = (String) r.get("id"), token = (String) r.get("token");
        for (double height : new double[]{2, 9}) {
            g.telemetry(id, token, at("haris", 2, 0, height));
            g.flyPath(id, flown(5), 1);
            Map<?, ?> c = (Map<?, ?>) g.telemetry(id, token, at("haris", 2, 0, height)).get("command");
            Map<?, ?> first = (Map<?, ?>) ((List<?>) c.get("waypoints")).get(0), second = (Map<?, ?>) ((List<?>) c.get("waypoints")).get(1);
            assertEquals(Math.max(height, 5), ((Number) first.get("alt")).doubleValue());
            assertEquals((Double) ((Map<?, ?>) at("haris", height < 5 ? 2 : 0, 0, 0).get("position")).get("lat"), (Double) first.get("lat"), 1e-6);
            assertEquals(5.0, second.get("alt"));
            assertEquals(true, path(g, id).get("toStart"));
            for (int i = 0; i < 3; i++) g.telemetry(id, token, at("haris", 1, 0, height));       // far from the path in height, but on its way
            assertEquals("a", path(g, id).get("flying"));
            g.operatorCommand(id, "hold");
        }
    }

    @Test
    void aPathFromAnEarlierFlightIsMarked(@TempDir File dir) throws Exception {
        VehicleGateway g = mission(dir).getVehicleGateway();
        Map<String, Object> down = at("pilot", 0, 0, 0);
        down.put("flightState", "landed");
        Map<String, Object> r = g.register(down);
        String id = (String) r.get("id"), token = (String) r.get("token");
        g.record(id);
        for (int i = 0; i < 6; i++) {
            Thread.sleep(110);
            g.telemetry(id, token, at("pilot", i, 0, 3));
        }
        FlownPath f = g.stopRecording(id);
        assertFalse(g.fromEarlierFlight(id, f));
        f.write(dir);
        assertFalse(g.fromEarlierFlight(id, FlownPath.list(dir, 1).get(0)));
        g.telemetry(id, token, down);
        g.telemetry(id, token, at("pilot", 0, 0, 3));
        assertTrue(g.fromEarlierFlight(id, f));
    }

    /** A landing that drifts, as real ones do, isn't part of the path; a low flight without one keeps its ends. */
    @Test
    void theClimbAndTheLandingAreLeftOut() {
        FlownPath f = new FlownPath();
        double[][] flight = {{0, 0.6}, {0.3, 1.5}, {0.8, 3}, {2, 3}, {4, 3.2}, {6, 3}, {8, 3}, {8.7, 2.4}, {9.3, 1.6}, {9.9, 0.7}, {10, 0.2}};
        double t = 0;
        for (double[] p : flight) f.add(t += 1, 50 + p[0] / 111320, 1, p[1]);
        f.finish();
        assertTrue(f.points.stream().allMatch(p -> p.alt() >= 2.9), String.valueOf(f.points));
        assertEquals(7.2, f.length(), 0.4);
        FlownPath low = new FlownPath();
        for (int i = 0; i < 12; i++) low.add(i, 50 + i / 111320.0, 1, 0.9 + 0.2 * (i % 2));
        low.finish();
        assertEquals(11, low.length(), 1.2);
    }

    @Test
    void aRepeatThatIsBrokenOffIsNeverTakenUpAgainByItself(@TempDir File dir) throws Exception {
        Simulator sim = mission(dir);
        VehicleGateway g = sim.getVehicleGateway();
        Map<String, Object> r = g.register(at("pilot", 0, 0, 3));
        String id = (String) r.get("id"), token = (String) r.get("token");
        // the pilot takes over, then hands back
        g.telemetry(id, token, at("haris", 0, 0, 3));
        g.flyPath(id, flown(3), 1);
        g.telemetry(id, token, at("pilot", 5, 0, 3.3));
        assertTrue(String.valueOf(path(g, id).get("note")).contains("you took over"));
        assertEquals("hold", ((Map<?, ?>) g.telemetry(id, token, at("haris", 5, 0, 3.3)).get("command")).get("type"));
        // stopped from the page
        g.telemetry(id, token, at("haris", 0, 0, 3));
        g.flyPath(id, flown(3), 1);
        g.operatorCommand(id, "hold");
        assertEquals("hold", ((Map<?, ?>) g.telemetry(id, token, at("haris", 1, 0, 3)).get("command")).get("type"));
        // away from the path for two reports in a row
        g.telemetry(id, token, at("haris", 0, 0, 3));
        g.flyPath(id, flown(3), 1);
        assertEquals("mission", ((Map<?, ?>) g.telemetry(id, token, at("haris", 5, -5, 3.3)).get("command")).get("type"));
        assertEquals("hold", ((Map<?, ?>) g.telemetry(id, token, at("haris", 5, -5, 3.3)).get("command")).get("type"));
        assertTrue(String.valueOf(path(g, id).get("note")).contains("from the path"));
        // its adapter comes back afresh in the middle of one
        g.telemetry(id, token, at("haris", 0, 0, 3));
        g.flyPath(id, flown(3), 1);
        g.register(at("haris", 3, 0, 3));
        assertNull(path(g, id).get("flying"));
    }

    @Test
    void aPathWithAMissingStretchOrOutsideTheLimitsIsRefused(@TempDir File dir) throws Exception {
        VehicleGateway g = mission(dir).getVehicleGateway();
        assertNull(g.pathProblem(flown(3)));
        assertNull(g.pathProblem(flown(1.2)));                                       // lower than HARIS's own flying heights
        assertNull(g.pathProblem(flown(0.6)));
        assertEquals(1.0, flown(0.6).waypoints().get(0).alt());                       // never repeated lower than 1 m
        assertTrue(flown(0.6).warning().contains("0.6 m at its lowest"));
        assertNull(flown(3).warning());
        assertTrue(g.pathProblem(flown(500)).contains("above the altitude limit"));
        FlownPath gap = flown(3);
        for (int i = 0; i < 12; i++) gap.points.remove(10);
        assertTrue(g.pathProblem(gap).contains("missing"));
        assertEquals(1, gap.gaps()[0]);
    }

    @Test
    void whatThePilotFliesIsRecordedAndTrimmed(@TempDir File dir) throws Exception {
        VehicleGateway g = mission(dir).getVehicleGateway();
        Map<String, Object> r = g.register(at("pilot", 0, 0, 0));
        String id = (String) r.get("id"), token = (String) r.get("token");
        g.record(id);
        double[][] flight = {{0, 0, 0}, {0, 0, 1}, {0, 0, 2.5}, {0, 0.2, 3}, {0.1, 0, 3}, {2, 0, 3}, {4, 0, 3}, {6, 0, 3}, {8, 0, 3}, {8.1, 0, 3}, {8, 0, 1.5}, {8, 0, 0}};
        for (double[] p : flight) {
            Thread.sleep(110);
            g.telemetry(id, token, at("pilot", p[0], p[1], p[2]));
        }
        FlownPath f = g.stopRecording(id);
        // too low, and too short: nothing is kept, and the page goes on saying why until the next recording
        for (double height : new double[]{0.4, 1.5}) {
            g.record(id);
            assertNull(path(g, id).get("note"));
            Thread.sleep(110);
            g.telemetry(id, token, at("pilot", 0, 0, height));
            assertThrows(VehicleGateway.Refused.class, () -> g.stopRecording(id));
            assertTrue(String.valueOf(path(g, id).get("note")).contains(height < 1 ? "never read higher than 0.4 m" : "moved less than"));
        }
        assertEquals(8, f.length(), 0.5);
        assertTrue(f.points.stream().allMatch(p -> p.alt() >= 2.5));                    // no take-off or landing in it
        assertNull(g.pathProblem(f));
        f.write(dir);
        assertEquals(f.waypoints(), FlownPath.list(dir, 5).get(0).waypoints());
    }
}

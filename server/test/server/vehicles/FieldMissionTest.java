package server.vehicles;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import server.Simulator;
import server.model.Coordinate;
import server.model.task.Task;

import java.io.File;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** A mission built on the spot: nothing real joins before a person has set the fence, and it is saved on this computer. */
class FieldMissionTest {

    private static final Map<String, Object> HUB = Map.of("lat", 50.9294, "lng", -1.4080);

    @BeforeAll
    static void json() {
        tool.GsonUtils.create();     // as the server does when it starts
    }

    private static Map<String, Object> limits() {
        Map<String, Object> m = new HashMap<>();
        m.put("geofence", Map.of("centre", HUB, "radius", 25.0));
        m.put("maxAltitude", 20.0);
        m.put("cruiseAltitude", 6.0);
        m.put("maxSpeed", 2.0);
        m.put("keepOut", List.of(Map.of("label", "birch", "centre", Map.of("lat", 50.92950, "lng", -1.4080), "radius", 4.0)));
        return m;
    }

    private static String refusal(Map<String, Object> body) {
        return assertThrows(VehicleGateway.Refused.class, () -> FieldMission.cleanLimits(body)).getMessage();
    }

    @Test
    void everyLimitHasToBeChosen() throws Exception {
        for (String key : List.of("geofence", "maxAltitude", "cruiseAltitude", "maxSpeed")) {
            Map<String, Object> m = limits();
            m.remove(key);
            assertNotNull(refusal(m), key);
        }
        Map<String, Object> clean = FieldMission.cleanLimits(limits());
        assertEquals("hold", clean.get("linkLossAction"));
        assertEquals(1, ((List<?>) clean.get("keepOut")).size());
    }

    @Test
    void limitsOutOfRangeAreRefused() {
        Map<String, Object> m = limits();
        m.put("cruiseAltitude", 25.0);                         // above the greatest height
        assertTrue(refusal(m).contains("flying height"));
        m = limits();
        m.put("maxAltitude", 500.0);
        assertTrue(refusal(m).contains("greatest height"));
        m = limits();
        m.put("geofence", Map.of("centre", HUB, "radius", 2.0));
        assertTrue(refusal(m).contains("radius"));
        m = limits();
        m.put("keepOut", List.of(Map.of("label", "nothing")));
        assertTrue(refusal(m).contains("no-fly"));
    }

    @Test
    void noVehicleJoinsBeforeTheFence(@TempDir File dir) throws Exception {
        Simulator sim = new Simulator();
        FieldMission mission = sim.getFieldMission();
        mission.setFolder(dir);
        assertThrows(VehicleGateway.Refused.class, () -> mission.setHub(HUB));     // not started
        mission.start();
        assertTrue(mission.isActive());
        assertFalse(sim.getVehicleGateway().isEnabled());
        mission.setHub(HUB);
        assertFalse(sim.getVehicleGateway().isEnabled());
        assertEquals("Set the fence first.", mission.refuseTask(List.of(new Coordinate(50.9294, -1.4081))));
        mission.setLimits(limits());
        assertTrue(sim.getVehicleGateway().isEnabled());

        assertNull(mission.refuseTask(List.of(new Coordinate(50.9294, -1.4081))));
        assertTrue(mission.refuseTask(List.of(new Coordinate(50.9300, -1.4080))).contains("outside the geofence"));
        assertTrue(mission.refuseTask(List.of(new Coordinate(50.92950, -1.4080))).contains("birch"));
        assertTrue(mission.refuseTask(List.of(new Coordinate(50.92932, -1.4080), new Coordinate(50.92960, -1.4080))).contains("across a no-fly area"));
    }

    @Test
    void savedAndBroughtBack(@TempDir File dir) throws Exception {
        Simulator sim = new Simulator();
        FieldMission mission = sim.getFieldMission();
        mission.setFolder(dir);
        mission.start();
        mission.setHub(HUB);
        mission.setLimits(limits());
        sim.getTaskController().createTask(Task.TASK_WAYPOINT, 50.9294, -1.4082);
        mission.view();                                         // the page asks every second or so; that saves the tasks
        assertTrue(new File(dir, "last.json").isFile());

        mission.start();                                        // a new, empty mission, e.g. after a restart
        assertFalse(sim.getVehicleGateway().isEnabled());
        Map<?, ?> saved = (Map<?, ?>) mission.view().get("saved");
        assertEquals(1, saved.get("tasks"));
        assertEquals(0, mission.restore());
        assertTrue(sim.getVehicleGateway().isEnabled());
        assertEquals(1, sim.getState().getTasks().size());
        assertNotNull(mission.view().get("limits"));
        assertNull(mission.view().get("saved"));
    }

    @Test
    void loadingAScenarioEndsIt(@TempDir File dir) throws Exception {
        Simulator sim = new Simulator();
        FieldMission mission = sim.getFieldMission();
        mission.setFolder(dir);
        mission.start();
        mission.setHub(HUB);
        mission.setLimits(limits());
        sim.reset();
        assertFalse(mission.isActive());
        assertNull(mission.refuseTask(List.of(new Coordinate(51, 0))));   // other missions are left as they were
    }

    @Test
    void openStreetMapIsAskedForGridSquaresNotTheSpot() {
        String q = FieldMission.mappedQuery(50.9294, -1.4080, 40);
        assertTrue(q.contains("way[\"building\"](50.92,-1.41,50.93,-1.40);"), q);
        assertFalse(q.contains("50.929"));
        assertTrue(FieldMission.mappedQuery(50.9294, -1.4080, 500).contains("(50.92,-1.42,50.94,-1.40);"));
    }

    @Test
    void simulatedDronesFlyAtTheMissionsSpeedAndHeight(@TempDir File dir) throws Exception {
        Simulator sim = new Simulator();
        FieldMission mission = sim.getFieldMission();
        mission.setFolder(dir);
        mission.start();
        mission.setHub(HUB);
        server.model.agents.Agent before = sim.getAgentController().addVirtualAgent(50.9294, -1.4081, 0);
        assertEquals(12.0, before.getSpeed());                  // no limits yet
        mission.setLimits(limits());
        server.model.agents.Agent after = sim.getAgentController().addVirtualAgent(50.9294, -1.4082, 0);
        for (server.model.agents.Agent a : List.of(before, after)) {
            assertEquals(2.0, a.getSpeed());
            assertEquals(6.0, a.getAltitude());
        }
    }

    @Test
    void eachDroneGetsItsOwnFlyingHeightUnderTheGreatestHeight(@TempDir File dir) throws Exception {
        Simulator sim = new Simulator();
        FieldMission mission = sim.getFieldMission();
        mission.setFolder(dir);
        mission.start();
        mission.setHub(HUB);
        Map<String, Object> l = new HashMap<>(limits());                 // flying height 6, never above 20
        l.put("layerSpacing", 1);
        assertEquals(400, assertThrows(VehicleGateway.Refused.class, () -> mission.setLimits(l)).status);   // too close for barometers
        l.put("layerSpacing", 5);
        mission.setLimits(l);
        VehicleGateway gateway = sim.getVehicleGateway();
        String a = mission.addSimulated(), b = mission.addSimulated(), c = mission.addSimulated(), d = mission.addSimulated();
        assertEquals(6.0, gateway.flyingHeight(a));
        assertEquals(11.0, gateway.flyingHeight(b));
        assertEquals(16.0, gateway.flyingHeight(c));
        assertEquals(6.0, gateway.flyingHeight(d));                      // 21 m would be above 20 m: shared from the lowest
        assertEquals(11.0, sim.getState().getAgent(b).getAltitude());
        // a drone that goes gives its height back to the next one to join
        sim.getAgentController().deleteAgent(b, true);
        assertEquals(11.0, gateway.flyingHeight(mission.addSimulated()));
        // no spacing: everyone at the flying height, as before
        l.put("layerSpacing", 0);
        mission.setLimits(l);
        assertEquals(6.0, gateway.flyingHeight(c));
        assertEquals(6.0, sim.getState().getAgent(c).getAltitude());
    }

    @Test
    void aSimulatedDroneHoldsShortOfANoFlyAreaAsARealOneWould(@TempDir File dir) throws Exception {
        Simulator sim = new Simulator();
        FieldMission mission = sim.getFieldMission();
        mission.setFolder(dir);
        mission.start();
        mission.setHub(HUB);
        mission.setLimits(limits());                                     // the birch: 4 m round a point north of the hub
        server.model.agents.Agent a = sim.getAgentController().addVirtualAgent(50.92935, -1.4080, 0);   // south of it
        a.setRoute(List.of(new Coordinate(50.92960, -1.4080)));          // straight through the birch
        assertNotNull(mission.holds(a));
        Coordinate before = a.getCoordinate();
        a.step(false);
        assertEquals(0.0, a.getCoordinate().getDistance(before), 0.01);  // it didn't move
        assertTrue(String.valueOf(((Map<?, ?>) ((List<?>) mission.view().get("drones")).get(0)).get("message")).contains("no-fly"));
        a.setRoute(List.of(new Coordinate(50.92935, -1.4082)));          // sideways, clear of it
        assertNull(mission.holds(a));
        a.setRoute(List.of(new Coordinate(50.9300, -1.4080 + 0.001)));   // outside the 25 m fence
        assertNotNull(mission.holds(a));
    }

    @Test
    void aSimulatedDroneJoinsBesideTheHubOnlyOnceTheFenceIsSet(@TempDir File dir) throws Exception {
        Simulator sim = new Simulator();
        FieldMission mission = sim.getFieldMission();
        mission.setFolder(dir);
        mission.start();
        assertEquals(409, assertThrows(VehicleGateway.Refused.class, mission::addSimulated).status);   // no hub
        mission.setHub(HUB);
        assertEquals(409, assertThrows(VehicleGateway.Refused.class, mission::addSimulated).status);   // no fence
        mission.setLimits(limits());
        for (int i = 0; i < FieldMission.MAX_SIMULATED; i++) mission.addSimulated();
        assertEquals(409, assertThrows(VehicleGateway.Refused.class, mission::addSimulated).status);   // enough

        List<?> drones = (List<?>) mission.view().get("drones");
        assertEquals(FieldMission.MAX_SIMULATED, drones.size());                                        // the hub isn't one
        server.model.Coordinate hub = sim.getState().getHubLocation();
        for (server.model.agents.Agent a : sim.getState().getAgents()) {
            if (a instanceof server.model.agents.Hub) continue;
            assertTrue(a.isSimulated());
            assertEquals(FieldMission.SIMULATED_START, a.getCoordinate().getDistance(hub), 0.5);
            assertEquals(2.0, a.getSpeed());
        }
        for (Object d : drones) assertEquals(true, ((Map<?, ?>) d).get("simulated"));
    }
}

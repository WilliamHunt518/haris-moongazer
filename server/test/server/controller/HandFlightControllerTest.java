package server.controller;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import server.Simulator;
import server.controller.CompanionController.Refused;
import server.model.Coordinate;
import server.model.agents.Agent;
import server.model.agents.AgentVirtual;
import server.model.task.Task;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Taking a drone out of the swarm, flying it with wingmen, and handing it back. */
class HandFlightControllerTest {

    private Simulator sim;
    private HandFlightController flights;
    private long clock;
    private AgentVirtual a, b, c;
    private String token;

    @BeforeAll
    static void json() {
        tool.GsonUtils.create();     // as the server does when it starts
    }

    @BeforeEach
    void start() {
        sim = new Simulator();
        sim.getState().setInProgress(true);
        clock = 1_000_000;
        flights = new HandFlightController(sim) {
            @Override
            long now() {
                return clock;
            }
        };
        flights.configure(Map.of("maxSpeed", 10.0));
        a = drone(-1.41);
        b = drone(-1.411);
        c = drone(-1.42);
    }

    private AgentVirtual drone(double lng) {
        return (AgentVirtual) sim.getAgentController().addVirtualAgent(50.93, lng, 0);
    }

    private Task give(Agent agent, double lat) {
        Task t = sim.getTaskController().createTask(Task.TASK_MONITOR, lat, -1.41);
        agent.setAllocatedTaskId(t.getId());
        t.addAgent(agent);
        sim.getState().getAllocation().put(agent.getId(), t.getId());
        return t;
    }

    private void take(Agent agent) throws Refused {
        token = (String) flights.take(agent.getId()).get("token");
    }

    /** The page keeps sending the same sticks while the simulation runs. */
    private Map<String, Object> fly(double seconds, Map<String, Object> sticks) throws Refused {
        Map<String, Object> last = null;
        for (int i = 0; i < seconds * sim.getTickRate(); i++) {
            Map<String, Object> body = new java.util.HashMap<>(sticks);
            last = flights.stick(token, body);
            flights.tick();
            for (AgentVirtual d : List.of(a, b, c)) flights.step(d);
            clock += 1000 / sim.getTickRate();
        }
        return last;
    }

    private static int status(org.junit.jupiter.api.function.Executable e) {
        return assertThrows(Refused.class, e).status;
    }

    @Test
    void onlyWhereTheScenarioAllowsItAndOneAtATime() throws Exception {
        flights.configure(null);
        assertEquals(409, status(() -> flights.take(a.getId())));
        flights.configure(true);
        take(a);
        assertEquals(409, status(() -> flights.take(b.getId())));
        assertEquals(410, status(() -> flights.stick("wrong", Map.of())));
    }

    @Test
    void itsTaskIsFreeWhileItIsFlownAndItsOwnAgainAfterwards() throws Exception {
        Task t = give(a, 50.935);
        take(a);
        assertNull(a.getTask());
        assertTrue(t.getAgents().isEmpty());
        assertTrue(a.isManuallyControlled());
        assertEquals(t.getId(), flights.giveBack(token).get("task"));
        assertEquals(t, a.getTask());
        assertEquals(List.of(new Coordinate(50.935, -1.41)).toString(), a.getRoute().toString());
        assertEquals(1, a.getTempRoute().size());      // the page draws it
        assertFalse(a.isManuallyControlled());
        assertEquals(3.0, a.getAltitude());
    }

    @Test
    void aTaskThatAnotherDroneTookOverStaysWithIt() throws Exception {
        Task t = give(a, 50.935);
        take(a);
        t.addAgent(b);
        assertEquals("null", flights.giveBack(token).get("task"));
        assertNull(a.getTask());
    }

    /** A tap counts for as long as it was, wherever in the tick it falls. */
    @Test
    void aTapTurnsItAsFarAsItWasLong() throws Exception {
        take(a);
        flights.step(a);
        double heading = a.getHeading();
        clock += 30;
        flights.stick(token, Map.of("turn", 1.0));
        clock += 50;
        flights.stick(token, Map.of("turn", 0.0));
        clock += (long) (1000 / sim.getTickRate()) - 80;
        flights.step(a);
        assertEquals(heading + 60 * 0.05, a.getHeading(), 0.01);
        clock += (long) (1000 / sim.getTickRate());
        flights.step(a);
        assertEquals(heading + 60 * 0.05, a.getHeading(), 0.01);
    }

    @Test
    void theSticksMoveItAndLettingGoStopsIt() throws Exception {
        take(a);
        double lat = a.getCoordinate().getLatitude();
        Map<String, Object> m = fly(10, Map.of("forward", 1.0, "right", 1.0));
        assertEquals(10, (double) m.get("speed"), 0.1);      // a diagonal is no faster
        assertTrue(a.getCoordinate().getLatitude() > lat);
        // The page falls silent with the stick held: the drone hovers
        clock += HandFlightController.STICK_MS + 1;
        for (int i = 0; i < 5 * sim.getTickRate(); i++) flights.step(a);
        Coordinate held = a.getCoordinate();
        for (int i = 0; i < sim.getTickRate(); i++) flights.step(a);
        assertEquals(0, held.getDistance(a.getCoordinate()), 0.01);
        // and then goes back to the swarm
        flights.tick();
        assertTrue(flights.isFlying(a));
        clock += HandFlightController.GONE_MS;
        flights.tick();
        assertFalse(flights.isFlying(a));
    }

    @Test
    void itStaysBetweenItsHeights() throws Exception {
        flights.configure(Map.of("minHeight", 20.0, "maxHeight", 50.0));
        take(a);
        assertEquals(50.0, (double) fly(20, Map.of("climb", 1.0)).get("height"), 0.01);
        assertEquals(20.0, (double) fly(30, Map.of("climb", -1.0)).get("height"), 0.01);
    }

    @Test
    void wingmenFindTheirPlacesHoldThemInATurnAndKeepApart() throws Exception {
        Task t = give(b, 50.94);
        take(a);
        flights.wingmen(token, 1, "v");
        assertTrue(flights.isFlying(c), "the one without a task is asked first, though it is further away");
        flights.wingmen(token, 2, "v");
        assertTrue(t.getAgents().isEmpty());
        fly(150, Map.of());
        double closest = 1000, off = 0;
        for (int i = 0; i < 60; i++) {
            Map<String, Object> m = fly(0.5, Map.of("forward", 0.6, "turn", i % 20 < 5 ? 0.5 : 0.0));
            for (Object w : (List<?>) m.get("wingmen")) off = Math.max(off, (double) ((Map<?, ?>) w).get("off"));
            closest = Math.min(closest, Math.min(b.getCoordinate().getDistance(c.getCoordinate()), a.getCoordinate().getDistance(b.getCoordinate())));
        }
        assertTrue(off < 8, "furthest from its place " + off);
        assertTrue(closest > 8, "closest " + closest);
        assertEquals(6, Math.abs(b.getAltitude() - a.getAltitude()), 0.5);
        flights.wingmen(token, 0, "v");
        assertFalse(flights.isFlying(b));
        assertEquals(t, b.getTask());
        assertEquals(400, status(() -> flights.wingmen(token, 9, "v")));
    }

    /** A null task used to stop every patrol and region search for as long as the drone was flown. */
    @Test
    void takingADroneFromAPatrolLeavesTheOthersPatrolling() throws Exception {
        List<Coordinate> square = List.of(new Coordinate(50.93, -1.41), new Coordinate(50.931, -1.41), new Coordinate(50.931, -1.411), new Coordinate(50.93, -1.41));
        List<Coordinate> field = List.of(new Coordinate(50.94, -1.41), new Coordinate(50.94, -1.40), new Coordinate(50.93, -1.40), new Coordinate(50.93, -1.41));
        for (Task t : List.of(sim.getTaskController().createPatrolTask(square), sim.getTaskController().createRegionTask(field.get(0), field.get(1), field.get(2), field.get(3)))) {
            t.setStatus(Task.STATUS_DOING);
            for (AgentVirtual d : List.of(a, b)) {
                d.setAllocatedTaskId(t.getId());
                d.setRoute(new java.util.ArrayList<>(square));
                d.setWorking(true);
                t.addAgent(d);
            }
            t.step();
            take(a);
            t.step();
            assertEquals(List.of(b), t.getAgents());
            assertTrue(b.isWorking());
            flights.giveBack(token);
        }
    }
}

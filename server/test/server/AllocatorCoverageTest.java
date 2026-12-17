package server;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import server.model.Coordinate;
import server.model.agents.Agent;
import server.model.agents.AgentVirtual;
import server.model.task.DeepScanTask;
import server.model.task.Task;
import server.model.task.WaypointTask;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** The default allocation method (maxsum) gives every task a drone when there are enough, and every drone a task when not. */
class AllocatorCoverageTest {

    private static final Coordinate HUB = new Coordinate(50.9289, -1.4088);
    private Simulator simulator;

    @BeforeEach
    void setUp() {
        simulator = new Simulator();
        simulator.getState().setHubLocation(HUB);
    }

    private static Coordinate near(Coordinate c, double northM, double eastM) {
        return new Coordinate(c.getLatitude() + northM / 111320.0,
                c.getLongitude() + eastM / (111320.0 * Math.cos(Math.toRadians(c.getLatitude()))));
    }

    private Agent agent(int i, Coordinate at) {
        Agent a = new AgentVirtual("UAV-" + i, at, null);
        simulator.getState().getAgents().add(a);
        return a;
    }

    private Task task(int i, Coordinate at) {
        Task t = new WaypointTask("Task-" + i, at);
        simulator.getState().getTasks().add(t);
        return t;
    }

    private Map<String, String> allocate() {
        simulator.getAllocator().runAutoAllocation();
        return simulator.getState().getTempAllocation();
    }

    private void assertCovers(Map<String, String> allocation, int agents, int tasks, String what) {
        assertEquals(Math.min(agents, tasks), new HashSet<>(allocation.values()).size(), what + ": tasks covered, got " + allocation);
        assertEquals(Math.min(agents, tasks), allocation.size(), what + ": one drone per task, got " + allocation);
    }

    @Test
    void dronesParkedTogetherAtTheHub() {
        for (int i = 1; i <= 5; i++) agent(i, new Coordinate(HUB.getLatitude(), HUB.getLongitude()));
        for (int i = 1; i <= 5; i++) task(i, near(HUB, 100 * i, 40 * i));
        assertCovers(allocate(), 5, 5, "all at the hub");
    }

    @Test
    void manyRandomLayouts() {
        Random r = new Random(1);
        int bad = 0, runs = 300;
        double total = 0, greedy = 0;
        for (int n = 0; n < runs; n++) {
            simulator.getState().getAgents().clear();
            simulator.getState().getTasks().clear();
            int agents = 2 + r.nextInt(7), tasks = 2 + r.nextInt(9);
            boolean clustered = n % 2 == 0;
            List<Agent> as = new ArrayList<>();
            List<Task> ts = new ArrayList<>();
            for (int i = 0; i < agents; i++) as.add(agent(i, clustered ? near(HUB, r.nextInt(20), r.nextInt(20)) : near(HUB, r.nextInt(1000), r.nextInt(1000))));
            for (int i = 0; i < tasks; i++) ts.add(task(i, near(HUB, r.nextInt(1000), r.nextInt(1000))));
            Map<String, String> got;
            try { got = allocate(); } catch (RuntimeException e) { got = Map.of(); }
            if (got.size() != Math.min(agents, tasks) || new HashSet<>(got.values()).size() != got.size()) { bad++; continue; }
            for (var e : got.entrySet())
                total += simulator.getState().getAgent(e.getKey()).getCoordinate().getDistance(simulator.getState().getTask(e.getValue()).getCoordinate());
            greedy += greedy(as, ts);
        }
        System.out.printf("layouts not fully covered: %d of %d; distance on the rest %.0f m, nearest-pair greedy %.0f m%n", bad, runs, total, greedy);
        assertEquals(0, bad, "layouts with a task and a drone both left over");
        assertTrue(total < greedy * 1.1, "routes should be no worse than sending the nearest drone each time");
    }

    private static double greedy(List<Agent> agents, List<Task> tasks) {
        List<Agent> as = new ArrayList<>(agents);
        List<Task> ts = new ArrayList<>(tasks);
        double sum = 0;
        while (!as.isEmpty() && !ts.isEmpty()) {
            Agent ba = null; Task bt = null; double best = Double.MAX_VALUE;
            for (Agent a : as) for (Task t : ts) {
                double d = a.getCoordinate().getDistance(t.getCoordinate());
                if (d < best) { best = d; ba = a; bt = t; }
            }
            sum += best; as.remove(ba); ts.remove(bt);
        }
        return sum;
    }

    /** A revisit with its target in place, as TaskController.createTask makes it. */
    private Task scan(int i, Coordinate at) {
        simulator.getTargetController().addTarget(at.getLatitude(), at.getLongitude(), 1);
        Task t = new DeepScanTask("Scan-" + i, at);
        t.setPriority(100);
        simulator.getState().getTasks().add(t);
        return t;
    }

    @Test
    void aRevisitIsNotLeftWaitingForOrdinaryTasks() {
        for (int i = 0; i < 3; i++) agent(i, near(HUB, 10 * i, 0));
        for (int i = 0; i < 6; i++) task(i, near(HUB, 50 + 10 * i, 20));
        scan(1, near(HUB, 900, 900));
        Map<String, String> got = allocate();
        assertCovers(got, 3, 7, "far revisit");
        assertTrue(got.containsValue("Scan-1"), "revisit covered, got " + got);
    }

    @Test
    void anIdleDroneTakesAWaitingRevisit() {
        Agent a = agent(1, near(HUB, 10, 0));
        Task first = scan(1, near(HUB, 300, 0)), second = scan(2, near(HUB, 600, 0));
        simulator.getAllocator().coverWaitingScans();
        assertEquals(first, a.getTask());
        assertEquals(2, a.getRoute().size(), "there and back to the hub");
        assertTrue(second.getAgents().isEmpty());
        simulator.getTaskController().deleteTask("Scan-1", true);
        simulator.getAllocator().coverWaitingScans();
        assertEquals(second, a.getTask());
    }

    @Test
    void aProposalDoesNotDisturbTheDronesUntilConfirmed() {
        Agent a = agent(1, near(HUB, 10, 0));
        Task t = task(1, near(HUB, 300, 0));
        allocate();
        simulator.getAllocator().confirmAllocation(simulator.getState().getTempAllocation());
        assertEquals(t, a.getTask());
        allocate();
        assertEquals(t, a.getTask(), "still flying its task");
        assertEquals(List.of(a), t.getAgents());
    }

    @Test
    @Timeout(20)
    void aLargeSwarmFromOneSpotIsQuick() {
        for (int i = 0; i < 60; i++) agent(i, new Coordinate(HUB.getLatitude(), HUB.getLongitude()));
        for (int i = 0; i < 40; i++) task(i, near(HUB, 100 + 13 * i, 50 * (i % 7)));
        assertCovers(allocate(), 60, 40, "60 drones at one spot");
    }
}

package server;

import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** The coverage repair that runs after max-sum ({@link Allocator#repairCoverage}). */
class AllocatorCoverageTest {

    /** Agents and tasks on a line; cost is the distance between them. */
    private static final Map<String, Double> POS = Map.of(
            "A", 1.0, "B", 2.5, "C", 10.0,
            "T1", 0.0, "T2", 2.0, "T3", 3.0);

    private static double cost(String agent, String task) {
        return Math.abs(POS.get(agent) - POS.get(task));
    }

    private static Map<String, Integer> slots(Object... taskAndCount) {
        Map<String, Integer> m = new LinkedHashMap<>();
        for (int i = 0; i < taskAndCount.length; i += 2) m.put((String) taskAndCount[i], (Integer) taskAndCount[i + 1]);
        return m;
    }

    @Test
    void idleAgentTakesTheTaskMaxSumLeftUncovered() {
        // What the spanning tree produced in a real run: two tasks hang off A, so max-sum covers one, B and C sit idle
        Map<String, String> picks = Map.of("A", "T1", "B", "T2");
        Map<String, String> out = Allocator.repairCoverage(picks, List.of("A", "B", "C"), slots("T1", 1, "T2", 1, "T3", 1),
                AllocatorCoverageTest::cost);
        assertEquals(Set.of("T1", "T2", "T3"), new HashSet<>(out.values()));
        assertEquals("T1", out.get("A"));
        assertEquals("T2", out.get("B"));
        assertEquals("T3", out.get("C"));
    }

    @Test
    void extraAgentOnAOneAgentTaskIsMovedToAnUncoveredTask() {
        Map<String, String> picks = Map.of("A", "T2", "B", "T2");
        Map<String, String> out = Allocator.repairCoverage(picks, List.of("A", "B"), slots("T1", 1, "T2", 1),
                AllocatorCoverageTest::cost);
        assertEquals("T2", out.get("B"), "the nearer agent keeps the task");
        assertEquals("T1", out.get("A"));
    }

    @Test
    void goodAllocationIsLeftAlone() {
        Map<String, String> picks = Map.of("A", "T1", "B", "T3");
        Map<String, String> out = Allocator.repairCoverage(picks, List.of("A", "B"), slots("T1", 1, "T3", 1),
                AllocatorCoverageTest::cost);
        assertEquals(picks, out);
    }

    @Test
    void moreTasksThanAgentsUsesEveryAgentOnce() {
        Map<String, String> out = Allocator.repairCoverage(Map.of(), List.of("A", "B"), slots("T1", 1, "T2", 1, "T3", 1),
                AllocatorCoverageTest::cost);
        assertEquals(2, out.size());
        assertEquals(2, new HashSet<>(out.values()).size());
    }

    @Test
    void tasksNeedingSeveralAgentsAreFilledUpToTheirGroupSize() {
        Map<String, String> out = Allocator.repairCoverage(Map.of("A", "T2"), List.of("A", "B", "C"), slots("T2", 2, "T3", 0),
                AllocatorCoverageTest::cost);
        assertEquals(2, Collections.frequency(out.values(), "T2"));
        assertFalse(out.containsValue("T3"));
        assertEquals(2, out.size(), "the third agent stays free");
    }
}

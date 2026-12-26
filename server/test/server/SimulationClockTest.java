package server;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.*;

/** The mission has one clock, however many times it is started. */
@Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class SimulationClockTest {

    private final Simulator simulator = new Simulator();

    @BeforeAll
    static void json() {
        tool.GsonUtils.create();     // as the server does when it starts
    }

    @AfterEach
    void stop() {
        simulator.reset();
    }

    /** Mission seconds that pass in one real second. */
    private double rate() throws InterruptedException {
        double before = simulator.getState().getTime();
        long start = System.nanoTime();
        Thread.sleep(1500);
        return (simulator.getState().getTime() - before) / ((System.nanoTime() - start) / 1e9);
    }

    @Test
    void startingTwiceDoesNotSpeedTheMissionUp() throws Exception {
        assertTrue(simulator.loadScenarioMode("Handover_StridingEdge.json"));
        simulator.startSimulation();
        simulator.startSimulation();
        simulator.startSimulation();
        double rate = rate();
        assertTrue(rate > 0.2 * simulator.getSimSpeed() && rate < 1.3 * simulator.getSimSpeed(), "rate " + rate);
    }

    @Test
    void aResetStopsTheClockAndANewStartRunsAtOnce() throws Exception {
        assertTrue(simulator.loadScenarioMode("Handover_StridingEdge.json"));
        simulator.startSimulation();
        simulator.reset();
        assertEquals(0, rate(), 0.2);
        assertTrue(simulator.loadScenarioMode("Handover_StridingEdge.json"));
        simulator.startSimulation();
        simulator.reset();
        assertTrue(simulator.loadScenarioMode("Handover_StridingEdge.json"));
        simulator.startSimulation();
        double rate = rate();
        assertTrue(rate > 0.2 * simulator.getSimSpeed() && rate < 1.3 * simulator.getSimSpeed(), "rate " + rate);
    }

    @Test
    void resettingInTheMiddleOfATickNeverHangs() {
        for (int i = 0; i < 40; i++) {
            assertTrue(simulator.loadScenarioMode("Handover_StridingEdge.json"));
            simulator.startSimulation();
            simulator.reset();
        }
    }
}

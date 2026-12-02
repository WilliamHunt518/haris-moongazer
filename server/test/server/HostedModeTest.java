package server;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class HostedModeTest {

    @AfterEach
    void reset() {
        HostedMode.setOverrideForTest(null, null);
    }

    @Test
    void userNamesAreMadeSafeForFileNames() {
        assertEquals("P017", HostedMode.safeUserName("P017"));
        assertEquals("etcpasswd", HostedMode.safeUserName("../../etc/passwd"));
        assertEquals("ab-c_d", HostedMode.safeUserName("a b/-c\\_d"));
        assertEquals("participant", HostedMode.safeUserName("../"));
        assertEquals("participant", HostedMode.safeUserName(null));
        assertEquals(40, HostedMode.safeUserName("x".repeat(100)).length());
    }

    @Test
    void scenarioPathsCannotLeaveTheScenarioFolder() {
        HostedMode.setOverrideForTest(false, null);
        assertTrue(HostedMode.scenarioAllowed("ScoutingDemo.json"));
        assertTrue(HostedMode.scenarioAllowed("Heatmap/AllocationLens.json"));
        assertFalse(HostedMode.scenarioAllowed("../config/serverConfig.json"));
        assertFalse(HostedMode.scenarioAllowed("Heatmap/../../x.json"));
        assertFalse(HostedMode.scenarioAllowed("/etc/x.json"));
        assertFalse(HostedMode.scenarioAllowed("..\\x.json"));
        assertFalse(HostedMode.scenarioAllowed("C:/x.json"));
        assertFalse(HostedMode.scenarioAllowed("notes.txt"));
        assertFalse(HostedMode.scenarioAllowed(""));
    }

    @Test
    void offByDefaultNothingBlocked() {
        HostedMode.setOverrideForTest(false, null);
        assertFalse(HostedMode.isBlocked("/teleop"));
        assertEquals(8.0, HostedMode.maxSpeed(8.0));
        assertTrue(HostedMode.keepStudyLogs());
    }

    @Test
    void hostedModeBlocksDroneAndFileEndpoints() {
        HostedMode.setOverrideForTest(true, Set.of());
        for (String p : new String[]{"/register", "/teleop", "/ardrone_pos", "/configjson", "/provdoc", "/logger", "/teleop/"})
            assertTrue(HostedMode.isBlocked(p), p);
        for (String p : new String[]{"/state.json", "/reset", "/mode/scenario", "/agents/hubspawn", "/strattac/action", "/"})
            assertFalse(HostedMode.isBlocked(p), p);
        assertEquals(4.0, HostedMode.maxSpeed(8.0));
        assertFalse(HostedMode.keepStudyLogs());
        assertTrue(HostedMode.scenarioAllowed("Degradation_A.json"), "empty allowlist allows any scenario");
    }

    @Test
    void hostedAllowlistLimitsScenarios() {
        HostedMode.setOverrideForTest(true, Set.of("ScoutingDemo.json", "Heatmap/AllocationLens.json"));
        assertTrue(HostedMode.scenarioAllowed("ScoutingDemo.json"));
        assertTrue(HostedMode.scenarioAllowed("Heatmap/AllocationLens.json"));
        assertFalse(HostedMode.scenarioAllowed("Degradation_A.json"));
    }
}

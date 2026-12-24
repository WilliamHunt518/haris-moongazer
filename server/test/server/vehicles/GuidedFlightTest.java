package server.vehicles;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import server.Simulator;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** A flight worked from the remote's three-position switch: 1000 records, 1500 is the pilot, 2000 has HARIS fly. */
class GuidedFlightTest {

    @TempDir File dir;
    private Simulator sim;
    private VehicleGateway g;
    private FieldMission mission;
    private String id, token;
    private long now = 1_000_000;

    // What the drone reports
    private double north, alt;
    private String control = "pilot", mode = "LOITER", refused;
    private boolean armed = true, throttle = true;
    private boolean low;
    private int sd = 1500, sc = 1500, handovers, asked = -1;
    private Map<?, ?> answer = Map.of();

    @BeforeAll
    static void json() {
        tool.GsonUtils.create();     // as the server does when it starts
    }

    @BeforeEach
    void start() throws Exception {
        sim = VehicleGatewayTest.mission(dir);
        mission = sim.getFieldMission();
        g = sim.getVehicleGateway();
        g.now = () -> now;
        Map<String, Object> r = g.register(report());
        id = (String) r.get("id");
        token = (String) r.get("token");
    }

    private Map<String, Object> report() {
        Map<String, Object> m = new LinkedHashMap<>(VehicleGatewayTest.at(control, north, 0, alt));
        m.put("handovers", handovers);
        if (low) m.put("lowBattery", true);
        m.put("flightState", !armed ? "landed" : alt >= 1 ? "flying" : "on the ground");
        Map<String, Object> remote = new LinkedHashMap<>();
        remote.put("channels", List.of(1500, 1500, 1500, 1500, 1000, 1500, sc, 1999, sd));
        remote.put("age", age);
        remote.put("used", Map.of("5", "it already does something on the drone", "7", "kept for the in-air tune", "8", "the flight mode switch"));
        remote.put("throttleMiddle", throttle);
        remote.put("mode", mode);
        remote.put("ready", "LOITER".equals(mode));
        remote.put("asked", asked);
        remote.put("refused", refused);
        m.put("remote", remote);
        return m;
    }

    private double age = 0.1;

    /** Reports four times a second for a while, as the adapter does. */
    private void fly(double seconds) throws Exception {
        for (int i = 0; i < Math.round(seconds * 4); i++) {
            now += 250;
            answer = g.telemetry(id, token, report());
        }
    }

    private void sd(int value) throws Exception {
        sd = value;
        fly(1);
    }

    private String step() { return String.valueOf(g.describeGuided().get("step")); }

    private String said() {
        List<?> l = (List<?>) g.describeGuided().get("lines");
        return String.valueOf(((Map<?, ?>) l.get(l.size() - 1)).get("text"));
    }

    private boolean askedForHandover() {
        return answer.get("guide") instanceof Map<?, ?> m && m.get("handover") != null;
    }

    /** A drone at a path's start, with that path to fly, in the air and in Loiter, SD in the middle. */
    private void ready() throws Exception {
        fly(3);
        armed = false;
        mission.path("findSwitch", Map.of("vehicle", id));
        fly(3);
        for (int v : new int[]{1000, 2000, 1500}) sd(v);
        confirmSwitch();
        assertEquals("OVER", step());
        FlownPath f = VehicleGatewayTest.flown(3);
        g.startGuided(id, new File(new File(dir, "x"), "none"), true, null, null, null, 1, p -> { }, () -> { });
        g.stopGuided();
        File switches = new File(dir, "switches.json");
        g.startGuided(id, switches, false, f, null, null, 1, p -> { }, () -> { });
        armed = true;
        alt = 3;
        fly(3);
        assertEquals("READY", step());
    }

    private void takenOver() {
        control = "haris";
        mode = "GUIDED";
        handovers++;
    }

    private void yes(String position) throws VehicleGateway.Refused {
        mission.path("checkSwitch", Map.of("position", position, "right", true));
    }

    private void confirmSwitch() throws Exception {
        assertEquals("CHECK", step());
        sd(2000);
        yes("FLY");
        sd(1000);
        yes("RECORD");
        sd(1500);
        yes("MIDDLE");
    }

    @Test
    void aSwitchThatDidNotStartInTheMiddleIsNeverKept() throws Exception {
        armed = false;
        File file = new File(dir, "switches.json");
        // From each end, by whatever way the person gets round the prompts
        for (int[] moves : new int[][]{{2000, 1000, 1500, 2000}, {1000, 2000, 1500, 1000}, {2000, 1500, 1000, 2000}, {1000, 1500, 2000, 1000}}) {
            sd = moves[0];
            mission.path("findSwitch", Map.of("vehicle", id));
            fly(3);
            for (int i = 1; i < 4; i++) sd(moves[i]);
            assertEquals("LEARN", step());
            assertFalse(file.exists());
            assertTrue(((List<?>) g.describeGuided().get("lines")).toString().contains("didn't start in the middle"));
            // put in the middle it begins again, and then finds the right one
            sd(1500);
            fly(4);
            for (int v : new int[]{1000, 2000, 1500}) sd(v);
            confirmSwitch();
            assertEquals(new GuidedFlight.Switch(9, 1000, 1500, 2000), GuidedFlight.readSwitch(file, "Drone 1"));
            assertTrue(file.delete());
        }
    }

    @Test
    void movedTheWrongWayFirstItStartsAgainInsteadOfWaitingForEver() throws Exception {
        armed = false;
        mission.path("findSwitch", Map.of("vehicle", id));
        fly(3);
        sd(2000);                             // towards instead of away, so "now towards you" can't happen
        fly(16);
        assertTrue(said().contains("start again"), said());
        sd(1500);
        fly(4);
        for (int v : new int[]{1000, 2000, 1500}) sd(v);
        confirmSwitch();
        assertEquals("OVER", step());
    }

    @Test
    void nothingIsKeptUntilAllThreePositionsAreConfirmed() throws Exception {
        armed = false;
        File file = new File(dir, "switches.json");
        mission.path("findSwitch", Map.of("vehicle", id));
        fly(3);
        for (int v : new int[]{2000, 1000, 1500}) sd(v);               // the wrong way round: towards first
        assertEquals("CHECK", step());
        sd(2000);                                                      // really towards the person, but read as "record"
        assertThrows(VehicleGateway.Refused.class, () -> yes("FLY"));
        mission.path("checkSwitch", Map.of("position", "FLY", "right", false));
        assertEquals("LEARN", step());
        sd(1500);
        fly(4);
        for (int v : new int[]{1000, 2000, 1500}) sd(v);
        assertThrows(VehicleGateway.Refused.class, () -> yes("MIDDLE"));     // not asked for yet
        sd(2000);
        yes("FLY");
        sd(1000);
        yes("RECORD");
        assertFalse(file.exists());
        sd(1500);
        yes("MIDDLE");
        assertEquals("OVER", step());
        assertTrue(file.exists());
        // a file with a mixed-up switch counts as none
        java.nio.file.Files.writeString(file.toPath(), "{\"Drone 1\": {\"channel\": 9, \"record\": 1000, \"middle\": 2000, \"fly\": 1500}}");
        assertNull(GuidedFlight.readSwitch(file, "Drone 1"));
        assertThrows(VehicleGateway.Refused.class, () -> mission.path("guide", Map.of("vehicle", id)));
    }

    @Test
    void theSwitchIsFoundAndOneThatIsInUseIsRefused() throws Exception {
        armed = false;
        assertThrows(VehicleGateway.Refused.class, () -> mission.path("guide", Map.of("vehicle", id)));      // not known yet
        mission.path("findSwitch", Map.of("vehicle", id));
        fly(3);
        sc = 1000;
        fly(1);
        assertTrue(((List<?>) g.describeGuided().get("lines")).toString().contains("not that one, kept for the in-air tune"));
        sc = 1500;
        fly(1);
        // The search takes the present positions as its middle again, so SC back in the middle is noticed and refused as well
        for (int v : new int[]{1000, 2000, 1500}) sd(v);
        confirmSwitch();
        assertEquals("OVER", step());
        GuidedFlight.Switch s = GuidedFlight.readSwitch(new File(dir, "switches.json"), "Drone 1");
        assertEquals(new GuidedFlight.Switch(9, 1000, 1500, 2000), s);
    }

    @Test
    void towardsHandsOverAndFliesAndTheMiddleGivesItBack() throws Exception {
        ready();
        sd(2000);
        fly(1);
        assertEquals("HANDING_OVER", step());
        assertTrue(askedForHandover());
        takenOver();
        fly(2.5);
        assertEquals("FLYING", step());
        assertEquals("mission", ((Map<?, ?>) answer.get("command")).get("type"));
        control = "pilot";                    // the adapter gives it back as soon as the switch leaves "fly"
        mode = "LOITER";
        sd(1500);
        assertEquals("READY", step());
        assertFalse(askedForHandover());
    }

    /** After a dropout HARIS hears of the pilot's mode and of SD in the same report: that is the switch, not a take-over with SG. */
    @Test
    void theSwitchAndTheModeInOneReportIsNotATakeOver() throws Exception {
        ready();
        sd(2000);
        fly(1);
        takenOver();
        fly(3);
        assertEquals("FLYING", step());
        now += 1500;
        control = "pilot";
        mode = "LOITER";
        sd(1500);
        assertFalse(String.valueOf(g.describeGuided().get("lines")).contains("took over"), said());
        assertEquals("READY", step());
    }

    /** A task HARIS was holding for a while, or a radio dropout, doesn't use up the time the drone has to be given back in. */
    @Test
    void theSGPromptWaitsUntilGivingBackHasReallyFailed() throws Exception {
        ready();
        sd(2000);
        fly(1);
        takenOver();
        fly(3);
        g.operatorCommand(id, "hold");
        fly(10);
        assertEquals("HOLDING", step());
        sd(1500);                             // held for ten seconds, and only now asked back
        assertFalse(said().contains("S G"), said());
        for (int i = 0; i < 6; i++) {         // the radio drops out: the adapter reports on, with what it last heard
            age += 0.25;
            fly(0.25);
        }
        age = 0.1;
        now += 1500;                          // and then the adapter itself is silent
        fly(1);
        assertFalse(said().contains("S G"), said());
        fly(2);
        assertTrue(said().contains("take it back with S G"), said());
        control = "pilot";
        mode = "LOITER";
        fly(1);
        assertEquals("READY", step());
    }

    @Test
    void afterATakeOverNothingStartsUntilTheMiddle() throws Exception {
        ready();
        sd(2000);
        fly(1);
        takenOver();
        fly(3);
        assertEquals("FLYING", step());
        control = "pilot";
        mode = "LOITER";
        fly(10);
        assertEquals("MIDDLE_FIRST", step());
        assertFalse(askedForHandover());
        sd(1000);
        assertEquals("MIDDLE_FIRST", step());
        sd(1500);
        assertEquals("READY", step());
    }

    @Test
    void aFlickOrAKnockRightAcrossStartsNothing() throws Exception {
        ready();
        sd = 2000;
        fly(0.25);                            // one report
        sd = 1500;
        fly(2);
        assertEquals("READY", step());
        sd(1000);
        assertEquals("RECORDING", step());
        sd(2000);                             // the middle was never seen
        fly(5);
        assertEquals("MIDDLE_FIRST", step());
        assertFalse(askedForHandover());
    }

    @Test
    void itWaitsForTheThrottleAndTheStartButNotForEver() throws Exception {
        ready();
        throttle = false;
        sd(2000);
        fly(3);
        assertEquals("TO_START", step());
        assertTrue(said().contains("throttle stick"));
        throttle = true;
        north = -6;
        fly(8);                               // the jump counts as moving at first
        assertEquals("TO_START", step());
        assertTrue(said().startsWith("the start is 6 metres forward"), said());
        fly(45);
        assertEquals("MIDDLE_FIRST", step());
        north = 0;
        fly(5);
        assertFalse(askedForHandover());
    }

    @Test
    void aRefusedHandOverIsSaidAndASwitchLeftOverCountsForNothing() throws Exception {
        ready();
        sd(2000);
        fly(1);
        asked = ((Number) ((Map<?, ?>) answer.get("guide")).get("handover")).intValue();
        refused = "GPS not good enough (5 satellites, HDOP 2.0)";
        fly(0.5);
        assertEquals("MIDDLE_FIRST", step());
        assertTrue(said().contains("GPS not good enough"));
        // landed: it is over, and the switch does nothing on the next flight
        alt = 0;
        armed = false;
        fly(1);
        assertEquals("OVER", step());
        armed = true;
        alt = 3;
        sd(1500);
        sd(2000);
        fly(5);
        assertNull(answer.get("guide"));
    }

    @Test
    void aSwitchThatIsOnBeforeTakeOffHasToGoToTheMiddle() throws Exception {
        ready();
        g.stopGuided();
        alt = 0;
        armed = false;
        sd = 2000;
        fly(1);
        g.startGuided(id, new File(dir, "switches.json"), false, VehicleGatewayTest.flown(3), null, null, 1, p -> { }, () -> { });
        fly(1);
        armed = true;
        alt = 3;
        fly(10);
        assertEquals("MIDDLE_FIRST", step());
        assertFalse(askedForHandover());
    }

    /** Finds the switch and goes up with whatever the drone has been given, by way of the page's Start. */
    private void readyWith(Map<String, Object> start) throws Exception {
        fly(3);
        mission.path("guide", start);
        armed = true;
        alt = 3;
        fly(3);
        assertEquals("READY", step());
    }

    private void findSwitch() throws Exception {
        fly(3);
        armed = false;
        mission.path("findSwitch", Map.of("vehicle", id));
        fly(3);
        for (int v : new int[]{1000, 2000, 1500}) sd(v);
        confirmSwitch();
        assertEquals("OVER", step());
    }

    private String commandType() { return String.valueOf(((Map<?, ?>) answer.get("command")).get("type")); }

    @Test
    void towardsStartsAPatrolAndNothingElseDoes() throws Exception {
        findSwitch();
        server.model.Coordinate c = VehicleGatewayTest.flown(3).waypoints().get(0).at();
        String patrol = sim.getTaskController().createPatrolTask(List.of(c, new server.model.Coordinate(c.getLatitude() + 0.0001, c.getLongitude()),
                new server.model.Coordinate(c.getLatitude() + 0.0001, c.getLongitude() + 0.0001), c)).getId();
        assertThrows(VehicleGateway.Refused.class, () -> mission.path("guide", Map.of("vehicle", id, "task", patrol)));     // not given to it yet
        mission.give(Map.of("task", patrol, "vehicle", id));
        readyWith(Map.of("vehicle", id));
        assertEquals("ready. S D towards you to fly " + patrol, said());
        sd(1000);
        assertEquals("MIDDLE_FIRST", step());                   // nothing to record
        sd(1500);
        assertEquals("READY", step());
        sd(2000);
        fly(1);
        assertTrue(askedForHandover());
        takenOver();
        fly(1);
        assertEquals("hold", commandType());                    // it holds until HARIS has had it for a moment
        fly(2);
        assertEquals("FLYING", step());
        assertEquals("mission", commandType());
        fly(20);
        assertEquals("FLYING", step());
        // SG: the pilot has it, and SD left at "fly" starts nothing, not even with HARIS in control again
        control = "pilot";
        mode = "LOITER";
        fly(10);
        assertEquals("MIDDLE_FIRST", step());
        assertTrue(said().contains("you took over"), said());
        assertFalse(askedForHandover());
        takenOver();
        fly(5);
        assertEquals("hold", commandType());
        control = "pilot";
        mode = "LOITER";
        sd(1500);
        fly(2);
        assertEquals("READY", step());
        // taken off the drone in the meantime: nothing to fly
        mission.give(Map.of("task", patrol));
        sd(2000);
        fly(3);
        assertEquals("MIDDLE_FIRST", step());
        assertFalse(askedForHandover());
    }

    @Test
    void aPatrolTheDroneBreaksOffIsSaidAndStaysOff() throws Exception {
        findSwitch();
        server.model.Coordinate c = VehicleGatewayTest.flown(3).waypoints().get(0).at();
        String patrol = sim.getTaskController().createPatrolTask(List.of(c, new server.model.Coordinate(c.getLatitude() + 0.0001, c.getLongitude()), c)).getId();
        mission.give(Map.of("task", patrol, "vehicle", id));
        readyWith(Map.of("vehicle", id));
        sd(2000);
        fly(1);
        takenOver();
        fly(3);
        assertEquals("mission", commandType());
        Map<String, Object> m = report();
        m.put("command", Map.of("id", ((Map<?, ?>) answer.get("command")).get("id"), "status", "failed", "reason", "the GPS has no fix"));
        now += 250;
        answer = g.telemetry(id, token, m);
        assertEquals("HOLDING", step());
        assertTrue(said().contains("the GPS has no fix. Take over with S G"), said());
        fly(10);
        assertEquals("hold", commandType());
        assertTrue(said().contains("Take over with S G"), said());
        // the pilot has it: from here on as after any take-over
        control = "pilot";
        mode = "ALT_HOLD";
        sd(1500);
        fly(1);
        mode = "LOITER";
        fly(2);
        assertEquals("READY", step());
    }

    private String flyingPatrol() throws Exception {
        server.model.Coordinate c = VehicleGatewayTest.flown(3).waypoints().get(0).at();
        String patrol = sim.getTaskController().createPatrolTask(List.of(c, new server.model.Coordinate(c.getLatitude() + 0.0001, c.getLongitude()), c)).getId();
        mission.give(Map.of("task", patrol, "vehicle", id));
        readyWith(Map.of("vehicle", id));
        sd(2000);
        fly(1);
        takenOver();
        fly(3);
        assertEquals("FLYING", step());
        return patrol;
    }

    private String prompt() { return String.valueOf(g.describeGuided().get("prompt")); }

    @Test
    void aQuietLinkIsSaidInsteadOfFlying() throws Exception {
        findSwitch();
        flyingPatrol();
        now += 1500;
        g.tick();
        assertTrue(prompt().startsWith("HARIS is flying"), prompt());       // a report or two late is nothing
        now += 1000;
        g.tick();
        assertTrue(prompt().startsWith("The link has gone quiet"), prompt());
        g.tick();
        assertTrue(said().startsWith("the link has gone quiet"), said());
        assertTrue(said().contains("may fly on for a few seconds"), said());
        fly(1);
        assertEquals("the link is back", said());
        assertTrue(prompt().startsWith("HARIS is flying"), prompt());
        // the pilot has the drone: nothing to worry about
        control = "pilot";
        mode = "LOITER";
        sd(1500);
        now += 3000;
        g.tick();
        assertTrue(said().contains("You have the drone"), said());
    }

    @Test
    void theLowBatteryLandingIsNotATakeOverAndNothingIsOfferedAfterIt() throws Exception {
        findSwitch();
        flyingPatrol();
        int before = ((List<?>) g.describeGuided().get("lines")).size();
        control = "pilot";                                              // in LAND the drone isn't HARIS's any more
        mode = "LAND";
        low = true;
        fly(1);
        assertEquals("The battery is low, and the drone is landing by itself", prompt());
        assertFalse(((List<?>) g.describeGuided().get("lines")).toString().contains("you took over"));
        mode = "LOITER";
        for (int v : new int[]{1500, 2000, 1500}) {
            sd(v);
            fly(10);
            assertEquals("The battery is low. Land now", prompt());
            assertFalse(askedForHandover());
        }
        assertTrue(((List<?>) g.describeGuided().get("lines")).size() <= before + 2);          // said once each
        armed = false;
        alt = 0;
        fly(1);
        assertEquals("OVER", step());
    }

    @Test
    void aTaskThatWasTakenAwayIsNotOfferedAgain() throws Exception {
        findSwitch();
        String patrol = flyingPatrol();
        control = "pilot";
        mode = "LOITER";
        sd(1500);
        fly(2);
        assertTrue(prompt().contains("has HARIS fly " + patrol), prompt());
        mission.give(Map.of("task", patrol));
        for (int i = 0; i < 20; i++) {
            fly(1);
            assertFalse(prompt().contains("fly " + patrol), prompt());
        }
        sd(2000);                             // tried all the same
        assertTrue(said().contains("Nothing to fly"), said());
        sd(1500);
        fly(3);
        assertTrue(prompt().startsWith("It has no task now"), prompt());
        assertEquals(1, String.valueOf(g.describeGuided().get("lines")).split("it has no task now", -1).length - 1);
        mission.give(Map.of("task", patrol, "vehicle", id));
        fly(3);
        assertTrue(prompt().contains("has HARIS fly " + patrol), prompt());
    }

    @Test
    void aRecordingThatLeavesTheFenceIsSaidThenAndAtTheEnd() throws Exception {
        findSwitch();
        readyWith(Map.of("vehicle", id, "record", true));
        sd(1000);
        for (int i = 0; i < 35; i++) {                                 // the fence is at 60 m
            north += 2;
            fly(0.5);
        }
        assertEquals(1, ((List<?>) g.describeGuided().get("lines")).stream().filter(x -> x.toString().contains("this is outside the fence")).count());
        sd(1500);
        assertTrue(said().contains("but HARIS won't fly it"), said());
        assertFalse(prompt().contains("fly the path"), prompt());
    }

    @Test
    void stoppingOnTheLaptopHoldsThePatrol() throws Exception {
        findSwitch();
        server.model.Coordinate c = VehicleGatewayTest.flown(3).waypoints().get(0).at();
        String patrol = sim.getTaskController().createPatrolTask(List.of(c, new server.model.Coordinate(c.getLatitude() + 0.0001, c.getLongitude()), c)).getId();
        mission.give(Map.of("task", patrol, "vehicle", id));
        readyWith(Map.of("vehicle", id));
        sd(2000);
        fly(1);
        takenOver();
        fly(3);
        assertEquals("mission", commandType());
        g.stopGuided();
        fly(1);
        assertEquals("hold", commandType());
    }

    @Test
    void aPlottedPathStartsFromWhereTheDroneIs() throws Exception {
        findSwitch();
        server.model.Coordinate c = VehicleGatewayTest.flown(3).waypoints().get(0).at();
        mission.path("plot", Map.of("points", List.of(List.of(c.getLatitude() + 0.0001, c.getLongitude()), List.of(c.getLatitude() + 0.0001, c.getLongitude() + 0.0001))));
        String path = FlownPath.list(new File(dir, "paths"), 1).get(0).id;
        mission.path("task", Map.of("path", path));
        String task = String.valueOf(((Map<?, ?>) ((List<?>) mission.view().get("pathTasks")).get(0)).get("id"));
        mission.give(Map.of("task", task, "vehicle", id));
        readyWith(Map.of("vehicle", id));
        north = -6;                                             // 17 m from the first corner, and that is fine
        fly(8);
        sd(2000);
        fly(3);
        assertTrue(askedForHandover(), said());
        takenOver();
        fly(2);
        assertEquals("FLYING", step());
        assertEquals("path started", said());
        List<?> w = (List<?>) ((Map<?, ?>) answer.get("command")).get("waypoints");
        double from = ((Number) ((Map<?, ?>) w.get(0)).get("lat")).doubleValue(), to = ((Number) ((Map<?, ?>) w.get(w.size() - 1)).get("lat")).doubleValue();
        assertEquals(from, to, 1e-6);                           // round and back to where it set out
        assertEquals(sim.getState().getAgent(id).getCoordinate().getLatitude(), to, 1e-6);
    }

    @Test
    void beingGivenAPathNeverMovesADrone() throws Exception {
        VehicleGatewayTest.flown(3).write(new File(dir, "paths"));
        String path = FlownPath.list(new File(dir, "paths"), 1).get(0).id;
        mission.path("task", Map.of("path", path));
        String task = String.valueOf(((Map<?, ?>) ((List<?>) mission.view().get("pathTasks")).get(0)).get("id"));
        alt = 3;
        control = "haris";
        handovers = 1;
        fly(1);
        server.Allocator a = sim.getAllocator();
        a.putInTempAllocation(id, task, true);
        a.confirmAllocation(sim.getState().getTempAllocation());
        fly(2);
        assertEquals(task, sim.getState().getAgent(id).getAllocatedTaskId());
        assertEquals("hold", ((Map<?, ?>) answer.get("command")).get("type"));
        a.runAutoAllocation();                // which leaves it with its path
        assertEquals(task, sim.getState().getTempAllocation().get(id));
        mission.path("fly", Map.of("vehicle", id, "path", path));
        fly(0.5);
        assertEquals("mission", ((Map<?, ?>) answer.get("command")).get("type"));
    }

    /** The page asks the mission, which asks the gateway; a report asks the gateway, which asks for the pack. */
    @Test
    void thePageAndTheDroneNeverWaitForEachOther() throws Exception {
        ready();
        throttle = false;
        sd(2000);
        List<Thread> threads = new ArrayList<>();
        Thread page = new Thread(() -> { for (int i = 0; i < 1500; i++) mission.view(); });
        Thread drone = new Thread(() -> { for (int i = 0; i < 1500; i++) try { g.telemetry(id, token, report()); g.refusePath(id, VehicleGatewayTest.flown(3), 1); } catch (Exception e) { throw new RuntimeException(e); } });
        threads.add(page);
        threads.add(drone);
        for (Thread t : threads) { t.setDaemon(true); t.start(); }
        for (Thread t : threads) { t.join(30000); assertFalse(t.isAlive(), "HARIS stopped answering"); }
    }
}

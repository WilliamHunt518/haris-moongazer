package server.controller;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import server.Simulator;
import server.controller.CompanionController.Look;
import server.controller.CompanionController.Refused;
import server.model.agents.Agent;
import server.model.target.Target;

import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** A companion that connects, takes the scans, goes quiet, or was never there. */
class CompanionControllerTest {

    private static final String PNG = Base64.getEncoder().encodeToString(new byte[]{(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0, 0});
    private static final Map<String, Object> HELLO = Map.of("protocol", 1, "name", "Test");

    private Simulator sim;
    private CompanionController companion;
    private long clock;

    @BeforeAll
    static void json() {
        tool.GsonUtils.create();     // as the server does when it starts
    }

    @BeforeEach
    void start() {
        sim = new Simulator();
        clock = 1_000_000;
        companion = new CompanionController(sim) {
            @Override
            long now() {
                return clock;
            }
        };
    }

    private Agent drone() {
        return sim.getAgentController().addVirtualAgent(50.93, -1.41, -90);
    }

    private Target target() {
        return sim.getTargetController().addTarget(50.93, -1.41, 0);
    }

    private static int status(org.junit.jupiter.api.function.Executable e) {
        return assertThrows(Refused.class, e).status;
    }

    private static List<?> list(Object o) {
        return (List<?>) o;
    }

    @Test
    void withoutACompanionNothingIsAskedForAndNothingWaits() {
        Target t = target();
        companion.drone(drone(), t, false);
        assertFalse(companion.isWaitingFor(t.getId(), false));
        assertNull(companion.pictureFor(t.getId(), false));
    }

    @Test
    void aScanIsAskedForOnceAndItsPictureIsShown() throws Exception {
        String token = (String) companion.connect(HELLO).get("token");
        Agent a = drone();
        Target t = target();
        companion.drone(a, t, true);
        companion.drone(a, t, true);
        List<?> scans = list(companion.update(token).get("scans"));
        assertEquals(1, scans.size());
        Map<?, ?> scan = (Map<?, ?>) scans.get(0);
        assertEquals(a.getId(), scan.get("agent"));
        assertEquals("high", scan.get("detail"));
        assertEquals(CompanionController.DEFAULT_HEIGHT, scan.get("height"));
        assertEquals(270.0, scan.get("heading"));
        assertTrue(companion.isWaitingFor(t.getId(), true));
        assertFalse(companion.isWaitingFor(t.getId(), false));

        String id = (String) scan.get("id");
        assertNull(companion.about(id));
        companion.deliver(token, id, Map.of("picture", PNG, "visible", 0.4, "detections", List.of(
                Map.of("label", "person", "score", 0.9, "box", List.of(0.1, 0.2, 0.3, 0.4)),
                Map.of("label", "outside", "box", List.of(0.1, 0.2, 3, 0.4)))));
        assertEquals("companion/pictures/" + id, companion.pictureFor(t.getId(), true));
        assertEquals("image/png", companion.pictureType(id));
        assertEquals(1, list(companion.about(id).get("detections")).size());
        assertFalse(companion.about(id).containsKey("visible"));
        assertTrue(list(companion.update(token).get("scans")).isEmpty());
        assertEquals(409, status(() -> companion.deliver(token, id, Map.of("picture", PNG))));
    }

    @Test
    void aPictureThatDoesntComeStopsHoldingUpTheScan() throws Exception {
        String token = (String) companion.connect(HELLO).get("token");
        Target t = target();
        companion.drone(drone(), t, false);
        for (int i = 0; i < 4; i++) {
            clock += CompanionController.PICTURE_WAIT_MS / 4 - 1;
            companion.update(token);
        }
        assertTrue(companion.isWaitingFor(t.getId(), false));
        clock += 10;
        assertFalse(companion.isWaitingFor(t.getId(), false));
        assertNull(companion.pictureFor(t.getId(), false));
    }

    @Test
    void aCompanionThatGoesQuietHoldsNothingUpAndCanBeReplaced() throws Exception {
        String first = (String) companion.connect(HELLO).get("token");
        Target t = target();
        companion.drone(drone(), t, false);
        assertEquals(409, status(() -> companion.connect(HELLO)));
        clock += CompanionController.GONE_MS;
        assertFalse(companion.isWaitingFor(t.getId(), false));
        String second = (String) companion.connect(HELLO).get("token");
        assertEquals(401, status(() -> companion.update(first)));
        assertTrue(list(companion.update(second).get("scans")).isEmpty());
    }

    @Test
    void aNewMissionDropsTheOldPicturesAndNeverReusesTheirNames() throws Exception {
        String token = (String) companion.connect(HELLO).get("token");
        Target t = target();
        companion.drone(drone(), t, false);
        Object mission = companion.update(token).get("mission");
        companion.reset();
        assertNotEquals(mission, companion.update(token).get("mission"));
        assertEquals(404, status(() -> companion.deliver(token, "S1", Map.of("picture", PNG))));
        companion.drone(drone(), t, false);
        assertEquals("S2", ((Map<?, ?>) list(companion.update(token).get("scans")).get(0)).get("id"));
    }

    @Test
    void whatIsNoPictureIsRefused() throws Exception {
        assertEquals(400, status(() -> companion.connect(Map.of("protocol", 2))));
        String token = (String) companion.connect(HELLO).get("token");
        companion.drone(drone(), target(), false);
        assertEquals(400, status(() -> companion.deliver(token, "S1", Map.of())));
        assertEquals(400, status(() -> companion.deliver(token, "S1", Map.of("picture", "PHN2Zz4="))));     // an SVG could carry a script
        assertEquals(401, status(() -> companion.deliver("wrong", "S1", Map.of("picture", PNG))));
    }

    @Test
    void theScenariosFlyingHeightGoesToSimulatedDrones() {
        assertEquals(3.0, drone().getAltitude());
        assertEquals(30, CompanionController.height(drone()));
        sim.getState().setFlyingHeight(45.0);
        Agent a = drone();
        assertEquals(45.0, a.getAltitude());
        assertEquals(45.0, CompanionController.height(a));
    }

    @Test
    void aLiveViewIsAskedForOnlyWhileSomebodyLooks() throws Exception {
        assertEquals(0, companion.watch("UAV-1", new Look(30)), "no companion, no camera");
        String token = (String) companion.connect(HELLO).get("token");
        assertTrue(list(companion.update(token).get("cameras")).isEmpty());
        assertEquals(404, status(() -> companion.frame(token, "UAV-1", Map.of("picture", PNG))));

        assertEquals(0, companion.watch("UAV-1", new Look(30)));
        Map<?, ?> view = (Map<?, ?>) list(companion.update(token).get("cameras")).get(0);
        assertEquals("UAV-1", view.get("agent"));
        assertEquals(30.0, view.get("tilt"));
        assertNull(companion.newestFrame("UAV-1"));
        assertEquals(400, status(() -> companion.frame(token, "UAV-1", Map.of("picture", "AAAA"))));
        companion.frame(token, "UAV-1", Map.of("picture", PNG));
        companion.frame(token, "UAV-1", Map.of("picture", PNG));
        assertEquals(1, companion.watch("UAV-1", new Look(30)));
        assertEquals("image/png", companion.newestFrame("UAV-1")[0]);
        assertNull(companion.newestFrame("UAV-1")[2]);
        companion.frame(token, "UAV-1", Map.of("picture", PNG, "lat", 50.93, "lng", -1.41, "height", 40.0, "heading", 90.0, "tilt", 25.0));
        assertEquals("50.93,-1.41,40.0,90.0,25.0", companion.newestFrame("UAV-1")[2]);
        companion.frame(token, "UAV-1", Map.of("picture", PNG, "lat", 50.93, "lng", -1.41, "height", 40.0, "heading", 90.0, "tilt", 25.0, "fov", 90.0, "roll", -4.5));
        assertEquals("50.93,-1.41,40.0,90.0,25.0,90.0,-4.5", companion.newestFrame("UAV-1")[2]);
        companion.frame(token, "UAV-1", Map.of("picture", PNG, "lat", 50.93, "lng", -1.41, "height", 40.0, "heading", 90.0, "tilt", 25.0, "roll", 3.0));
        assertEquals("50.93,-1.41,40.0,90.0,25.0,70,3.0", companion.newestFrame("UAV-1")[2]);
        assertNull(companion.newestFrame("UAV-1")[3]);
        companion.frame(token, "UAV-1", Map.of("picture", PNG, "seen", List.of(Map.of("id", "UAV 2;x", "lat", 50.9, "lng", -1.4, "height", 30.0), Map.of("id", "no place"),
                Map.of("id", "UAV-3", "lat", 50.8, "lng", -1.3, "height", 20.0))));
        assertEquals("UAV+2%3Bx,50.9,-1.4,30.0;UAV-3,50.8,-1.3,20.0", companion.newestFrame("UAV-1")[3]);

        assertFalse(view.containsKey("mode"));
        companion.watch("UAV-1", new Look(30, "thermal", "sideways", false, false));
        assertEquals("thermal", ((Map<?, ?>) list(companion.update(token).get("cameras")).get(0)).get("mode"));

        assertEquals(960, ((Map<?, ?>) list(companion.update(token).get("cameras")).get(0)).get("width"));
        companion.watch("UAV-2", new Look(30).smaller());
        assertEquals(480, ((Map<?, ?>) list(companion.update(token).get("cameras")).get(1)).get("width"));

        // The page stops asking: the frame goes stale, and the companion is told to stop
        clock += CompanionController.CAMERA_MS;
        assertNull(companion.newestFrame("UAV-1"));
        assertTrue(list(companion.update(token).get("cameras")).isEmpty());
        assertEquals(404, status(() -> companion.frame(token, "UAV-1", Map.of("picture", PNG))));
    }

    @Test
    void aPageThatOnlyWatchesDoesNotChangeACameraThePilotChose() throws Exception {
        Agent wingman = drone();
        String token = (String) companion.connect(HELLO).get("token");
        // The pilot's page asks for its wingman's camera in thermal; the wall asks for the same vehicle as an ordinary picture
        companion.watchAsPilot(wingman.getId(), new Look(30, "thermal", "chase", true, false));
        companion.look(Map.of("agent", wingman.getId(), "mode", "ordinary", "view", "down"));
        Map<?, ?> view = (Map<?, ?>) list(companion.update(token).get("cameras")).get(0);
        assertEquals("thermal", view.get("mode"), "or the companion would draw the two by turns, and each page see the other's flash by");
        assertEquals("chase", view.get("view"));
        // Once the pilot stops asking, the wall has the camera to itself
        clock += CompanionController.CAMERA_MS;
        companion.look(Map.of("agent", wingman.getId(), "mode", "ordinary", "view", "down"));
        assertEquals("down", ((Map<?, ?>) list(companion.update(token).get("cameras")).get(0)).get("view"));
    }

    @Test
    void aPoorLinkHoldsFramesBackAndLetsFewerThrough() throws Exception {
        String token = (String) companion.connect(HELLO).get("token");
        companion.setLink(0.5, 2, 0);
        companion.watch("UAV-1", new Look(30));
        companion.frame(token, "UAV-1", Map.of("picture", PNG, "lat", 1.0, "lng", 2.0, "height", 3.0, "heading", 4.0, "tilt", 5.0));
        assertNull(companion.newestFrame("UAV-1"), "still on its way");
        clock += 100;
        companion.frame(token, "UAV-1", Map.of("picture", PNG, "lat", 9.0, "lng", 2.0, "height", 3.0, "heading", 4.0, "tilt", 5.0));     // too soon after the first: lost
        clock += 400;
        companion.watch("UAV-1", new Look(30));
        assertEquals("1.0,2.0,3.0,4.0,5.0", companion.newestFrame("UAV-1")[2]);
        companion.frame(token, "UAV-1", Map.of("picture", PNG, "lat", 7.0, "lng", 2.0, "height", 3.0, "heading", 4.0, "tilt", 5.0));
        clock += 499;
        companion.watch("UAV-1", new Look(30));
        assertEquals("1.0,2.0,3.0,4.0,5.0", companion.newestFrame("UAV-1")[2]);
        clock += 1;
        assertEquals("7.0,2.0,3.0,4.0,5.0", companion.newestFrame("UAV-1")[2]);

        companion.setLink(0, 0, 0);
        companion.watch("UAV-1", new Look(30, null, "cockpit", false, true));
        assertEquals(true, ((Map<?, ?>) list(companion.update(token).get("cameras")).get(0)).get("light"));
        assertEquals("cockpit", ((Map<?, ?>) list(companion.update(token).get("cameras")).get(0)).get("view"));
        assertFalse(((Map<?, ?>) list(companion.update(token).get("cameras")).get(0)).containsKey("pan"));
        companion.watch("UAV-1", new Look(30).turned(-400, 3));
        assertEquals(-180.0, ((Map<?, ?>) list(companion.update(token).get("cameras")).get(0)).get("pan"));
        assertEquals(3.0, ((Map<?, ?>) list(companion.update(token).get("cameras")).get(0)).get("zoom"));
        companion.frame(token, "UAV-1", Map.of("picture", PNG));
        assertNotNull(companion.newestFrame("UAV-1"));
    }
}

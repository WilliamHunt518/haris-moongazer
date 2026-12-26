package server.handover;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import server.handover.HandoverEngine.Drone;
import tool.GsonUtils;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** The handover mission that comes with HARIS, played without a server. */
class HandoverEngineTest {
    private static Object scenario;
    private static Ground ground;

    @BeforeAll
    static void read() throws Exception {
        GsonUtils.create();
        scenario = GsonUtils.fromJson(GsonUtils.readFile("web/scenarios/Handover_StridingEdge.json"));
        ground = Ground.read(GsonUtils.fromJson(GsonUtils.readFile("web/terrain/Helvellyn.heights.json")));
    }

    private static HandoverEngine engine(Map<String, Object> changes) {
        Map<Object, Object> config = new LinkedHashMap<>((Map<?, ?>) ((Map<?, ?>) scenario).get("handover"));
        config.putAll(changes);
        return new HandoverEngine(config, ground, List.of("1", "2", "3", "4", "5", "6", "H"));
    }

    private static void run(HandoverEngine e, double seconds) {
        for (double t = 0; t < seconds; t += 0.2) e.step(0.2);
    }

    private static Drone drone(HandoverEngine e, String id) {
        return e.drones().stream().filter(d -> d.id.equals(id)).findFirst().orElseThrow();
    }

    private static List<Map<?, ?>> calls(HandoverEngine e) {
        return ((List<?>) e.state().get("calls")).stream().<Map<?, ?>>map(c -> (Map<?, ?>) c).toList();
    }

    /** Three searches along the foot of the ridge, with drone 4 as the relay. */
    private static void plan(HandoverEngine e) {
        e.take("south", null);
        e.relay("4", 130, -150);
        e.search("5", "G1", false);
        e.search("6", "G2", false);
        e.search("6", "H1", true);
    }

    @Test
    void theAgentsRunTheSearchUntilASeatIsTaken() {
        HandoverEngine e = engine(Map.of("hidden", List.of()));
        run(e, 300);
        assertTrue(e.areas().stream().anyMatch(a -> a.sector.equals("north") && a.coverage() > 0.9));
        assertTrue(e.areas().stream().anyMatch(a -> a.sector.equals("south") && a.coverage() > 0.9), "a relay lets the far side of the ridge be searched");
        assertEquals("agent", e.seatOf("south").holder);
        assertThrows(HandoverEngine.Refused.class, () -> e.search("5", "G1", false), "orders need the seat");
    }

    @Test
    void theAgentGoesOnRunningTheSeatDuringTheBriefing() {
        HandoverEngine e = engine(Map.of());
        run(e, 30);
        e.brief("south", null);
        double before = drone(e, "5").x;
        run(e, 5);
        assertNotEquals(before, drone(e, "5").x);
        assertEquals("briefing", e.seatOf("south").holder);
        e.take("south", null);
        assertThrows(HandoverEngine.Refused.class, () -> e.brief("north", null), "one seat at a time");
    }

    @Test
    void theAgentFinishesTheOrdersAndThenCarriesThePatternOn() {
        HandoverEngine e = engine(Map.of("hidden", List.of()));
        run(e, 30);
        plan(e);
        e.back("south", null, null);
        assertEquals("edge", e.seatOf("south").plan.intent.best());
        run(e, 240);
        assertTrue(e.areas().stream().filter(a -> List.of("G1", "G2", "H1").contains(a.id)).allMatch(a -> a.coverage() > 0.85));
        assertEquals("H2", e.choices().stream().filter(c -> c.by().equals("plan")).findFirst().orElseThrow().area().id, "the last area at the foot of the ridge");
    }

    @Test
    void goingBackToItsOwnWayDropsTheOrders() {
        HandoverEngine e = engine(Map.of("hidden", List.of(), "keepUp", "resume"));
        plan(e);
        e.back("south", null, null);
        assertTrue(e.seatOf("south").plan.orders.stream().noneMatch(o -> o.kind.equals("search") && o.open()));
    }

    @Test
    void whatIsSaidAtTheHandbackSettlesThePattern() {
        HandoverEngine e = engine(Map.of("hidden", List.of()));
        plan(e);
        e.back("south", "low", null);
        assertEquals("low", e.seatOf("south").plan.intent.best());
        assertEquals(1, e.seatOf("south").plan.intent.sure());
    }

    @Test
    void itCallsBeforeTheRelayTheyPlacedHasToLeaveAndTheDronesHoldMeanwhile() {
        HandoverEngine e = engine(Map.of("hidden", List.of()));
        plan(e);
        e.back("south", null, null);
        for (int i = 0; i < 900 && e.openCalls() == 0; i++) run(e, 1);
        Map<?, ?> call = calls(e).get(0);
        assertEquals("failed", call.get("kind"));
        assertTrue(drone(e, "4").relaying(), "it calls while there is still time");
        // Nobody answers: the relay leaves, and nothing behind the ridge is searched without it
        run(e, 200);
        double seen = e.areas().stream().filter(a -> a.sector.equals("south")).mapToDouble(HandoverEngine.Area::coverage).sum();
        run(e, 20);
        assertEquals(seen, e.areas().stream().filter(a -> a.sector.equals("south")).mapToDouble(HandoverEngine.Area::coverage).sum(), 1e-9);
    }

    @Test
    void aDroneLentForTheRelayKeepsThePlanWhole() {
        HandoverEngine e = engine(Map.of("hidden", List.of()));
        plan(e);
        e.back("south", null, null);
        for (int i = 0; i < 900 && e.openCalls() == 0; i++) run(e, 1);
        e.answer((Integer) calls(e).get(0).get("id"), 0);
        assertEquals(4, e.drones().stream().filter(d -> d.sector.equals("south")).count());
        run(e, 90);
        assertTrue(e.drones().stream().anyMatch(d -> d.relaying() && Integer.parseInt(d.id) < 4));
        assertEquals(0, e.openCalls());
    }

    @Test
    void withoutCallingItSwapsTheRelayItself() {
        HandoverEngine e = engine(Map.of("hidden", List.of(), "calling", "never"));
        plan(e);
        e.back("south", null, null);
        run(e, 700);
        assertEquals(0, e.openCalls());
        assertEquals(1, e.drones().stream().filter(d -> d.sector.equals("south") && d.relaying()).count());
        assertTrue(e.areas().stream().filter(a -> a.sector.equals("south")).mapToDouble(HandoverEngine.Area::coverage).average().orElse(0) > 0.6);
    }

    @Test
    void onlyTheOperatorSendsTheHelicopterAndThenTheWalkerIsReached() {
        HandoverEngine e = engine(Map.of());
        for (int i = 0; i < 1500 && !(calls(e).stream().anyMatch(c -> c.get("kind").equals("decide"))); i++) run(e, 1);
        Map<?, ?> find = calls(e).stream().filter(c -> c.get("kind").equals("decide")).findFirst().orElseThrow();
        run(e, 60);
        assertEquals(0, e.helicopter().h, "it waits for the answer");
        e.answer((Integer) find.get("id"), 0);
        run(e, 90);
        assertEquals(1L, ((Map<?, ?>) e.state().get("walkers")).get("reached"));
    }

    /** Flies a drone by hand along the points, at 10 m/s. */
    private static void fly(HandoverEngine e, String id, double[]... points) {
        double x = points[0][0], y = points[0][1];
        for (double[] p : points) {
            double far = Math.hypot(p[0] - x, p[1] - y), fromX = x, fromY = y;
            for (double go = 0; go < far; go += 2) {
                x = fromX + (p[0] - fromX) * go / far;
                y = fromY + (p[1] - fromY) * go / far;
                e.flown(id, x, y, 25, 0);
                e.step(0.2);
            }
            x = p[0];
            y = p[1];
        }
    }

    @Test
    void aCloseSearchByHandIsFinished() {
        HandoverEngine e = engine(Map.of("hidden", List.of()));
        run(e, 40);
        e.take("pilot", "1");
        fly(e, "1", new double[]{0, -20}, new double[]{160, -20}, new double[]{160, 20}, new double[]{0, 20}, new double[]{0, 60}, new double[]{40, 60});
        e.back("pilot", null, null);
        assertEquals("box", drone(e, "1").doing.kind);
        run(e, 3);
        assertFalse(e.byHand("1"));
        run(e, 60);
        assertTrue(e.seatOf("pilot").plan.finished);
    }

    @Test
    void followingTheRidgeByHandIsCarriedOn() {
        HandoverEngine e = engine(Map.of("hidden", List.of()));
        run(e, 40);
        e.take("pilot", "6");
        fly(e, "6", new double[]{-250, -200}, new double[]{50, -220});
        e.back("pilot", null, null);
        assertEquals("line", drone(e, "6").doing.kind);
        run(e, 15);
        assertTrue(drone(e, "6").x > 100, "eastwards, as before");
    }

    @Test
    void thePatternIsReadFromWhatIsPickedAmongWhatWasOpen() {
        HandoverEngine e = engine(new HashMap<>());
        Intent intent = new Intent();
        List<HandoverEngine.Area> open = new java.util.ArrayList<>(e.openAreas("south"));
        for (int i = 0; i < 3; i++) {
            HandoverEngine.Area a = Intent.next("low", open, null, e);
            intent.picked(a, open, e);
            open.remove(a);
        }
        assertEquals("low", intent.best());
        assertEquals(1, intent.belief().values().stream().mapToDouble(Double::doubleValue).sum(), 1e-9);
    }
}

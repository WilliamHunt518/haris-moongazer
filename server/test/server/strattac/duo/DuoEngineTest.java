package server.strattac.duo;

import org.junit.jupiter.api.Test;
import server.strattac.duo.DuoModel.Drone;
import server.strattac.duo.DuoModel.Mission;
import server.strattac.duo.DuoModel.Task;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class DuoEngineTest {

    @Test
    void everyMissionUsesExactlyThreeTypes() {
        for (long seed = 1; seed <= 200; seed++) {
            DuoGen.Plan plan = DuoGen.generate(seed, new DuoRules());
            assertFalse(plan.missions.isEmpty());
            for (DuoGen.Blueprint b : plan.missions) {
                Set<String> used = new HashSet<>();
                for (int id : b.taskTypes) for (Map.Entry<String, Integer> n : DuoRules.task(id).need.entrySet()) if (n.getValue() > 0) used.add(n.getKey());
                assertEquals(3, used.size(), "seed " + seed + " " + b.id);
                assertFalse(used.contains(b.missingType));
                int[] range = new DuoRules().sizeTasks.get(b.size);
                assertTrue(b.taskTypes.size() >= range[0] && b.taskTypes.size() <= range[1]);
            }
        }
    }

    @Test
    void sameSeedSameGame() {
        DuoEngine a = Scripted.play(7, new DuoRules()), b = Scripted.play(7, new DuoRules());
        com.google.gson.Gson g = new com.google.gson.Gson();
        assertEquals(g.toJson(a.events()), g.toJson(b.events()));
        assertNotEquals(g.toJson(a.events()), g.toJson(Scripted.play(8, new DuoRules()).events()));
    }

    @Test
    void scriptedPairPlaysWholeGames() {
        int missions = 0, discoveredMissions = 0, needingMissing = 0, discoveries = 0, completed = 0, failed = 0;
        for (long seed = 1; seed <= 40; seed++) {
            DuoEngine e = Scripted.play(seed, new DuoRules());
            assertEquals("ended", e.phase());
            for (Mission m : e.missions()) {
                missions++;
                boolean found = false;
                for (Task t : m.tasks) {
                    // The first task a discovery adds is the one that usually needs the missing type; any more are of the team's types
                    if (t.discovered && !found) { discoveries++; if (t.need.getOrDefault(m.missingType, 0) > 0) needingMissing++; }
                    if (t.discovered) found = true;
                    if ("completed".equals(t.status)) completed++; else failed++;
                }
                if (found) discoveredMissions++;
            }
        }
        double share = (double) discoveredMissions / missions;
        System.out.printf("missions %d, with a discovered task %.0f%%, needing the missing type %.0f%%, tasks done %.0f%%%n",
                missions, 100 * share, 100.0 * needingMissing / discoveries, 100.0 * completed / (completed + failed));
        assertTrue(share > 0.2 && share < 0.8, "discovery share " + share);
        assertTrue(completed > failed, "a plain scripted pair should finish most tasks");
        assertTrue(needingMissing > discoveries / 2);
    }

    @Test
    void requestsAreAnsweredByDispatch() {
        DuoEngine e = new DuoEngine(new DuoRules(), 3, null);
        e.start();
        e.step(6);
        Mission m = e.missions().get(0);
        assertTrue(ok(Scripted.act(e, "strategic", "type", "DUO_DISPATCH", "missionId", m.id, "counts", DuoRules.counts(0, 0, 0, 0))) == false);
        String send = m.types.get(0);
        assertTrue(ok(Scripted.act(e, "strategic", "type", "DUO_DISPATCH", "missionId", m.id, "counts", one(send))));
        assertEquals("active", m.status);
        Map<String, Object> r = Scripted.act(e, "tactical", "type", "DUO_REQUEST", "missionId", m.id, "droneType", m.missingType, "count", 1);
        assertTrue(ok(r));
        // Only the tactical player may request; only the strategic player may dispatch
        assertFalse(ok(Scripted.act(e, "strategic", "type", "DUO_REQUEST", "missionId", m.id, "droneType", "Fast", "count", 1)));
        assertFalse(ok(Scripted.act(e, "tactical", "type", "DUO_DISPATCH", "missionId", m.id, "counts", one("Fast"))));
        String hubDrone = null;
        for (Drone d : e.drones().values()) if (d.type.equals(m.missingType) && "hub".equals(d.state)) { hubDrone = d.id; break; }
        assertTrue(ok(Scripted.act(e, "strategic", "type", "DUO_DISPATCH", "missionId", m.id, "droneIds", List.of(hubDrone))));
        assertEquals("answered", e.requests().get(0).status);
        assertEquals("tactical", e.drones().get(hubDrone).owner);
    }

    @Test
    void plansRefuseTooManyDronesAndWrongTypes() {
        DuoEngine e = new DuoEngine(new DuoRules(), 5, null);
        e.start();
        e.step(6);
        Mission m = e.missions().get(0);
        Map<String, Integer> all = DuoRules.counts(3, 3, 3, 3);
        for (String t : DuoRules.TYPES) if (t.equals(m.missingType)) all.put(t, 0);
        assertTrue(ok(Scripted.act(e, "strategic", "type", "DUO_DISPATCH", "missionId", m.id, "counts", all)));
        Task task = m.tasks.get(0);
        String type = null;
        for (Map.Entry<String, Integer> n : task.need.entrySet()) if (n.getValue() > 0) type = n.getKey();
        List<String> sameType = new ArrayList<>();
        String wrong = null;
        for (Drone d : e.drones().values()) {
            if (!m.id.equals(d.missionId)) continue;
            if (d.type.equals(type)) sameType.add(d.id);
            else if (task.need.getOrDefault(d.type, 0) == 0) wrong = d.id;
        }
        Map<String, Object> chains = new LinkedHashMap<>();
        for (int i = 0; i <= task.need.get(type); i++) chains.put(sameType.get(i), List.of(task.id));
        assertFalse(ok(Scripted.act(e, "tactical", "type", "DUO_PLAN", "missionId", m.id, "chains", chains)));
        if (wrong != null)
            assertFalse(ok(Scripted.act(e, "tactical", "type", "DUO_PLAN", "missionId", m.id, "chains", Map.of(wrong, List.of(task.id)))));
    }

    @Test
    void chainOrderChangesFinishTimeAndConflictsAreFound() {
        // Two Lifters chained through two supply drops in opposite orders can never start either task
        DuoRules rules = new DuoRules();
        DuoEngine e = new DuoEngine(rules, 11, null);
        e.start();
        e.step(6);
        Mission m = e.missions().get(0);
        Task a = new Task(), b = new Task();
        a.id = "A"; b.id = "B";
        for (Task t : new Task[]{a, b}) {
            t.missionId = m.id; t.type = 4; t.need = new LinkedHashMap<>(DuoRules.task(4).need); t.workTime = 25; t.points = 50;
        }
        a.waypoint = new server.strattac.Model.Pt(m.center.x - 40, m.center.y);
        b.waypoint = new server.strattac.Model.Pt(m.center.x + 40, m.center.y);
        Mission test = new Mission();
        test.id = m.id; test.tasks.add(a); test.tasks.add(b);
        Map<String, Drone> ds = new LinkedHashMap<>();
        for (String id : new String[]{"L1", "L2"}) {
            Drone d = new Drone();
            d.id = id; d.type = "Lifter"; d.state = "idle"; d.owner = "tactical"; d.missionId = m.id;
            d.pos = new server.strattac.Model.Pt(m.center.x - 40, m.center.y);
            ds.put(id, d);
        }
        DuoPlanner.Projection good = DuoPlanner.project(test, ds, Map.of("L1", List.of("A", "B"), "L2", List.of("A", "B")), 0, rules);
        DuoPlanner.Projection bad = DuoPlanner.project(test, ds, Map.of("L1", List.of("A", "B"), "L2", List.of("B", "A")), 0, rules);
        DuoPlanner.Projection far = DuoPlanner.project(test, ds, Map.of("L1", List.of("B", "A"), "L2", List.of("B", "A")), 0, rules);
        assertNotNull(good.finish);
        assertNull(bad.finish);
        assertTrue(bad.problems.stream().anyMatch(p -> p.startsWith("blocked:")));
        assertTrue(far.finish > good.finish, "starting with the far task should finish later");
    }

    @Test
    void forecastFollowsThePhases() {
        DuoRules rules = new DuoRules();
        DuoGen.Plan plan = DuoGen.generate(21, rules);
        Map<String, Object> f = DuoGen.forecast(plan.phases, 0, rules);
        assertTrue((Double) f.get("expectedMissions") > 0);
        @SuppressWarnings("unchecked") Map<String, Double> size = (Map<String, Double>) f.get("size");
        assertEquals(1.0, size.values().stream().mapToDouble(Double::doubleValue).sum(), 0.03);
        Map<String, Object> late = DuoGen.forecast(plan.phases, rules.arrivalsStopAt + 1, rules);
        assertEquals(0.0, (Double) late.get("expectedMissions"));
    }

    @Test
    void roomsGiveEachTokenOneRole() {
        DuoRooms rooms = new DuoRooms(null, null, java.util.logging.Logger.getAnonymousLogger());
        Map<String, Object> made = rooms.create(Map.of("strategic", "human", "tactical", "human"), 4L, null);
        String id = (String) made.get("roomId");
        @SuppressWarnings("unchecked") Map<String, String> tokens = (Map<String, String>) made.get("tokens");
        assertEquals(2, tokens.size());
        assertFalse(ok(rooms.action(id, "nope", Map.of("type", "DUO_START"))));
        assertTrue(ok(rooms.action(id, tokens.get("tactical"), Map.of("type", "DUO_START"))));
        assertEquals("setup", rooms.room(id).engine.phase(), "with two players the game waits for both to press Start");
        assertTrue(ok(rooms.action(id, tokens.get("strategic"), Map.of("type", "DUO_START"))));
        rooms.step(6);
        String mission = rooms.room(id).engine.missions().get(0).id;
        // The tactical player's token cannot dispatch, even if the action claims the strategic role
        Map<String, Object> claim = new LinkedHashMap<>(Map.of("type", "DUO_DISPATCH", "role", "strategic", "missionId", mission,
                "counts", Map.of("Fast", 1)));
        assertFalse(ok(rooms.action(id, tokens.get("tactical"), claim)));
        String json = rooms.stateJson(id, tokens.get("strategic"));
        assertTrue(json.startsWith("{\"room\":\"" + id + "\",\"you\":\"strategic\""));
        assertTrue(json.contains("\"mode\":\"duo\""));
    }

    private static Map<String, Integer> one(String type) {
        Map<String, Integer> c = DuoRules.zero();
        c.put(type, 1);
        return c;
    }

    private static boolean ok(Map<String, Object> r) { return Boolean.TRUE.equals(r.get("ok")); }
}

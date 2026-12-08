package server.strattac.duo;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/** End-of-game answers, saved results and the comparison players see. */
class DuoResultsTest {
    private static final Logger LOG = Logger.getAnonymousLogger();

    /** Plays a short game as a human strategic player with an AI tactical partner; returns {roomId, token}. */
    @SuppressWarnings("unchecked")
    private static String[] play(DuoRooms rooms, long seed, boolean act) {
        Map<String, Object> made = rooms.create(Map.of("strategic", "human", "tactical", "ai"), seed, null);
        String id = (String) made.get("roomId");
        String token = ((Map<String, String>) made.get("tokens")).get("strategic");
        rooms.action(id, token, Map.of("type", "DUO_START"));
        DuoEngine e = rooms.room(id).engine;
        while (!"ended".equals(e.phase())) {
            rooms.step(DuoEngine.TICK);
            if (act) for (DuoModel.Mission m : e.missions())
                if ("waiting".equals(m.status)) rooms.action(id, token, Map.of("type", "DUO_DISPATCH", "missionId", m.id,
                        "counts", Map.of("Fast", 2.0, "Camera", 2.0, "Lifter", 2.0, "Medic", 2.0)));
        }
        rooms.step(DuoEngine.TICK);
        return new String[]{id, token};
    }

    private static Map<String, Object> shortGame() {
        return Map.of("duration", 60.0, "arrivalsStopAt", 45.0);
    }

    @Test
    void answersAreCheckedAndSavedAndTheComparisonSurvivesARestart(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("results.jsonl");
        DuoRooms rooms = new DuoRooms(shortGame(), null, file, LOG);
        String[] a = play(rooms, 3, true);
        String[] idle = play(rooms, 4, false);

        // Answers only after the game, each a whole number 1..7
        assertFalse((Boolean) rooms.action(a[0], a[1], Map.of("type", "DUO_ANSWERS", "trust", 9, "understanding", 4, "demand", 4)).get("ok"));
        Map<String, Object> out = rooms.action(a[0], a[1], Map.of("type", "DUO_ANSWERS", "trust", 6, "understanding", 5, "demand", 3));
        assertTrue((Boolean) out.get("ok"), String.valueOf(out));
        @SuppressWarnings("unchecked") Map<String, Object> cmp = (Map<String, Object>) out.get("compare");
        assertEquals(rooms.room(a[0]).name, cmp.get("name"));
        assertEquals(1, cmp.get("rank"), "the only counted game is first");
        assertTrue(rooms.stateJson(a[0], a[1]).contains("\"answered\":true"));

        List<String> lines = Files.readAllLines(file);
        assertTrue(lines.stream().anyMatch(l -> l.contains("\"type\":\"answers\"") && l.contains("\"trust\":6") && l.contains("\"partner\":\"ai\"")));
        assertTrue(lines.stream().anyMatch(l -> l.contains("\"type\":\"game\"") && l.contains("\"counted\":false")), "a game where the player did nothing is kept but not counted");
        assertTrue(lines.stream().noneMatch(l -> l.contains(a[1])), "no tokens in the results");
        assertTrue((Boolean) rooms.action(idle[0], idle[1], Map.of("type", "DUO_ANSWERS", "skip", true)).get("ok"));

        // A new server reads the file back: the next game is compared with the first
        DuoRooms again = new DuoRooms(shortGame(), null, file, LOG);
        assertEquals(1, again.results().counted());
        String[] b = play(again, 5, true);
        @SuppressWarnings("unchecked") Map<String, Object> c2 = (Map<String, Object>) again.action(b[0], b[1], Map.of("type", "DUO_ANSWERS", "skip", true)).get("compare");
        assertEquals(1, c2.get("games"));
        assertNotNull(c2.get("percentile"));
        assertEquals(2, ((List<?>) c2.get("top")).size());
    }

    @Test
    void percentileCountsTiesAsHalf() {
        DuoResults r = new DuoResults(null, LOG);
        Map<String, String> kinds = Map.of("strategic", "human", "tactical", "ai");
        Map<String, Integer> acted = Map.of("strategic", 3, "tactical", 0);
        for (int i = 0; i < 4; i++) r.recordGame("g" + i, "T" + i, i, Map.of("score", 100L * i), kinds, acted, Map.of());
        Map<String, Object> c = r.compare("new", 200);
        assertEquals(4, c.get("games"));
        assertEquals(63, c.get("percentile"));   // 0 and 100 below, 200 ties: 2.5 / 4
    }

    @Test
    void humanPlansAreComparedWithTheAiPlan() {
        DuoRooms rooms = new DuoRooms(shortGame(), null, null, LOG);
        Map<String, Object> made = rooms.create(Map.of("strategic", "ai", "tactical", "human"), 8L, null);
        DuoRooms.Room room = rooms.room((String) made.get("roomId"));
        @SuppressWarnings("unchecked") String token = ((Map<String, String>) made.get("tokens")).get("tactical");
        rooms.action(room.id, token, Map.of("type", "DUO_START"));
        boolean planned = false;
        for (int i = 0; i < 400 && !planned; i++) {
            rooms.step(DuoEngine.TICK);
            for (DuoModel.Mission m : room.engine.missions()) {
                List<DuoModel.Drone> team = DuoAI.Tactical.team(room.engine, m);
                if (!"active".equals(m.status) || team.isEmpty()) continue;
                // The player deploys exactly the AI's plan, so the two projections agree
                Map<String, Object> out = rooms.action(room.id, token, Map.of("type", "DUO_PLAN", "missionId", m.id, "chains",
                        DuoAI.Tactical.plan(room.engine, m, team, room.engine.time()).chains));
                planned = Boolean.TRUE.equals(out.get("ok"));
                break;
            }
        }
        assertTrue(planned);
        assertEquals(1, room.planCompares);
        assertEquals(0, room.humanOnlyIncomplete + room.aiOnlyIncomplete);
        if (room.bothComplete == 1) assertEquals(0.0, room.finishDiffSum, 1e-6);
        assertEquals(1, rooms.room(room.id).seatForToken(token).actions);
    }
}

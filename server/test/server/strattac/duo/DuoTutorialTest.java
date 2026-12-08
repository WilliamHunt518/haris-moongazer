package server.strattac.duo;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/** The practice round: one scripted mission whose Recce uncovers an Evacuate needing the Lifter the team lacks. */
class DuoTutorialTest {
    @SuppressWarnings("unchecked")
    private static String token(Map<String, Object> made, String role) { return ((Map<String, String>) made.get("tokens")).get(role); }

    @Test
    void thePracticeMissionAlwaysUncoversATaskNeedingTheMissingType() {
        DuoRooms rooms = new DuoRooms(null, null, null, Logger.getAnonymousLogger());
        Map<String, Object> made = rooms.create(Map.of("strategic", "ai", "tactical", "human"), 5L, null, true);
        String id = (String) made.get("roomId"), tok = token(made, "tactical");
        DuoRooms.Room r = rooms.room(id);
        assertTrue(rooms.stateJson(id, tok).contains("\"tutorial\":true"));
        assertTrue(Boolean.TRUE.equals(rooms.action(id, tok, Map.of("type", "DUO_START")).get("ok")));
        DuoEngine e = r.engine;
        boolean planned = false;
        for (int i = 0; i < 2000 && e.missions().stream().allMatch(m -> m.tasks.stream().noneMatch(t -> t.discovered)); i++) {
            rooms.stateJson(id, tok);
            rooms.step(DuoEngine.TICK);
            DuoModel.Mission m = e.missions().isEmpty() ? null : e.missions().get(0);
            if (!planned && m != null && "active".equals(m.status)) {
                DuoAI.Tactical.Plan p = DuoAI.Tactical.plan(e, m, DuoAI.Tactical.team(e, m), e.time());
                planned = Boolean.TRUE.equals(rooms.action(id, tok, Map.of("type", "DUO_PLAN", "missionId", m.id, "chains", p.chains)).get("ok"));
            }
        }
        assertEquals(1, e.missions().size(), "only the one scripted mission");
        DuoModel.Mission m = e.missions().get(0);
        assertEquals("Lifter", m.missingType);
        DuoModel.Task found = m.tasks.stream().filter(t -> t.discovered).findFirst().orElseThrow();
        assertEquals("Evacuate", found.name);
        assertTrue(found.need.get("Lifter") > 0);
        assertTrue(e.time() < 120, "it happens within the first couple of minutes: " + e.time());
    }
}

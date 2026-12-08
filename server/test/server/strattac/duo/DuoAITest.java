package server.strattac.duo;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class DuoAITest {

    @Test
    void aiGamesReplayExactly() {
        com.google.gson.Gson g = new com.google.gson.Gson();
        assertEquals(g.toJson(DuoBalance.playAi(9, new DuoRules()).events()), g.toJson(DuoBalance.playAi(9, new DuoRules()).events()));
    }

    @Test
    void aiPairIsBalancedAsTuned() {
        DuoBalance.Result r = DuoBalance.run(60, Map.of());
        System.out.println(r);
        assertTrue(r.discoveryShare() > 0.35 && r.discoveryShare() < 0.7, "discovery share " + r.discoveryShare());
        assertTrue(r.completion() > 0.6 && r.completion() < 0.9, "completion " + r.completion());
        assertTrue(r.requestsAnswered > 0.9 * r.requests, "requests are answered");
    }

    @Test
    void aiActsAtAHumanPace() {
        DuoEngine e = DuoBalance.playAi(4, new DuoRules());
        Double arrived = null, sent = null;
        for (Map<String, Object> ev : e.events()) {
            if (arrived == null && "mission_arrived".equals(ev.get("type"))) arrived = (Double) ev.get("t");
            if (sent == null && "drones_dispatched".equals(ev.get("type"))) sent = (Double) ev.get("t");
        }
        assertNotNull(sent);
        double k = DuoAI.Strategic.PACE;
        assertTrue(sent - arrived >= 3 * k - 1e-9 && sent - arrived <= 6 * k + 0.1, "first team sent after " + (sent - arrived) + " s");
    }

    @Test
    void roomsSeatTheAi() {
        DuoRooms rooms = new DuoRooms(null, null, java.util.logging.Logger.getAnonymousLogger());
        Map<String, Object> made = rooms.create(Map.of("strategic", "human", "tactical", "ai"), 12L, null);
        String id = (String) made.get("roomId");
        @SuppressWarnings("unchecked") Map<String, String> tokens = (Map<String, String>) made.get("tokens");
        assertEquals(1, tokens.size());
        rooms.action(id, tokens.get("strategic"), Map.of("type", "DUO_START"));
        DuoEngine e = rooms.room(id).engine;
        for (int i = 0; i < 600; i++) {
            rooms.step(DuoEngine.TICK);
            for (DuoModel.Mission m : e.missions())
                if ("waiting".equals(m.status)) rooms.action(id, tokens.get("strategic"), Map.of("type", "DUO_DISPATCH", "missionId", m.id,
                        "counts", Map.of("Fast", 2.0, "Camera", 2.0, "Lifter", 2.0, "Medic", 2.0)));
        }
        boolean aiPlanned = e.events().stream().anyMatch(ev -> "plan_deployed".equals(ev.get("type")) && "tactical".equals(ev.get("role")));
        assertTrue(aiPlanned, "the AI tactical partner plans the teams the player sends");
        assertTrue(rooms.stateJson(id, tokens.get("strategic")).contains("\"tactical\":{\"kind\":\"ai\""));
    }
}

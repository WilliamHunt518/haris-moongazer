package server.strattac.duo;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/** Two players: matchmaking, starting together, and the AI filling a seat nobody took or a player left. */
class DuoPairsTest {
    private final AtomicLong now = new AtomicLong(1_000_000);

    private DuoRooms rooms() {
        DuoRooms r = new DuoRooms(Map.of("duration", 60.0, "arrivalsStopAt", 45.0), null, null, Logger.getAnonymousLogger());
        r.clock = now::get;
        return r;
    }

    @SuppressWarnings("unchecked")
    private static String token(Map<String, Object> made, String role) { return ((Map<String, String>) made.get("tokens")).get(role); }

    private static boolean ok(Map<String, Object> m) { return Boolean.TRUE.equals(m.get("ok")); }

    private void tick(DuoRooms rooms, long ms) { now.addAndGet(ms); rooms.step(DuoEngine.TICK); }

    @Test
    void twoStrangersAreMatchedIntoOneGameAndStartTogether() {
        DuoRooms rooms = rooms();
        Map<String, Object> a = rooms.match("tactical");
        assertEquals(false, a.get("matched"));
        Map<String, Object> wrong = rooms.match("tactical");
        assertNotEquals(a.get("roomId"), wrong.get("roomId"), "two players wanting the same role are not paired");
        Map<String, Object> b = rooms.match("either");
        assertEquals(true, b.get("matched"));
        String id = (String) a.get("roomId");
        assertEquals(id, b.get("roomId"));
        String ta = token(a, "tactical"), tb = token(b, "strategic");
        assertNotNull(tb);
        rooms.stateJson(id, ta);
        rooms.stateJson(id, tb);
        assertTrue(ok(rooms.action(id, ta, Map.of("type", "DUO_START"))));
        tick(rooms, 1000);
        assertEquals("setup", rooms.room(id).engine.phase());
        assertTrue(ok(rooms.action(id, tb, Map.of("type", "DUO_START"))));
        assertEquals("playing", rooms.room(id).engine.phase());
        assertTrue(rooms.stateJson(id, ta).contains("\"strategic\":{\"kind\":\"human\",\"takenOver\":false"));
    }

    @Test
    void theAiTakesASeatNobodyFillsAndTellsTheTruth() {
        DuoRooms rooms = rooms();
        Map<String, Object> a = rooms.match("strategic");
        String id = (String) a.get("roomId"), ta = token(a, "strategic");
        rooms.stateJson(id, ta);
        rooms.action(id, ta, Map.of("type", "DUO_START"));
        for (int i = 0; i < 50; i++) { tick(rooms, 1000); rooms.stateJson(id, ta); }
        assertEquals("setup", rooms.room(id).engine.phase(), "still waiting for a partner after 50 s");
        for (int i = 0; i < 12; i++) { tick(rooms, 1000); rooms.stateJson(id, ta); }
        DuoRooms.Seat partner = rooms.room(id).seats.get("tactical");
        assertNotNull(partner.agent);
        assertEquals("no_partner", partner.handoverReason);
        assertEquals("playing", rooms.room(id).engine.phase(), "the game starts once the AI has the seat");
        assertTrue(rooms.stateJson(id, ta).contains("\"tactical\":{\"kind\":\"ai\",\"takenOver\":true,\"reason\":\"no_partner\""));
        assertNotEquals(id, rooms.match("tactical").get("roomId"), "a game that started is not offered to newcomers");
    }

    @Test
    void aPlayerWhoGoesQuietIsReplacedAndCannotActAgain() {
        DuoRooms rooms = rooms();
        Map<String, Object> made = rooms.create(Map.of("strategic", "human", "tactical", "human"), 9L, null);
        String id = (String) made.get("roomId"), ts = token(made, "strategic"), tt = token(made, "tactical");
        rooms.action(id, ts, Map.of("type", "DUO_START"));
        rooms.action(id, tt, Map.of("type", "DUO_START"));
        assertEquals("playing", rooms.room(id).engine.phase());
        for (int i = 0; i < 25; i++) { tick(rooms, 1000); rooms.stateJson(id, ts); }   // only the strategic page keeps polling
        DuoRooms.Seat t = rooms.room(id).seats.get("tactical");
        assertEquals("left", t.handoverReason);
        assertNull(rooms.room(id).seats.get("strategic").agent);
        assertFalse(ok(rooms.action(id, tt, Map.of("type", "DUO_PING", "text", "Thanks"))));
        assertTrue(rooms.stateJson(id, tt).contains("\"you\":\"tactical\""), "the player who left is told what happened");
    }

    @Test
    void anInvitationNobodyOpensFallsBackToTheAi() {
        DuoRooms rooms = rooms();
        Map<String, Object> made = rooms.create(Map.of("strategic", "human", "tactical", "human"), 10L, null);
        String id = (String) made.get("roomId"), ts = token(made, "strategic");
        rooms.stateJson(id, ts);
        rooms.action(id, ts, Map.of("type", "DUO_START"));
        for (int i = 0; i < 61; i++) { tick(rooms, 1000); rooms.stateJson(id, ts); }
        assertEquals("no_partner", rooms.room(id).seats.get("tactical").handoverReason);
        assertEquals("playing", rooms.room(id).engine.phase());
    }
}

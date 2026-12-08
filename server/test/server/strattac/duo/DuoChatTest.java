package server.strattac.duo;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/** The chatting AI partner: same moves as the simple AI, explanations, tools, limits, and no chat without a model. */
class DuoChatTest {
    /** A stand-in for Claude: records what it was asked and runs whatever tool calls the test sets up. */
    static final class FakeModel implements DuoChat.Model {
        final List<String> prompts = new ArrayList<>();
        final List<String> results = new ArrayList<>();
        DuoChat.ToolCall call;
        boolean fail;

        @Override public String answer(String system, String prompt, List<DuoChat.ToolSpec> tools, Function<DuoChat.ToolCall, String> run) throws Exception {
            if (fail) throw new java.io.IOException("down");
            prompts.add(prompt);
            if (call != null) results.add(run.apply(call));
            return "On it.";
        }

        @Override public String name() { return "fake"; }
    }

    private final FakeModel model = new FakeModel();

    @BeforeEach void reset() { DuoChat.resetDailyBudget(); }

    @AfterEach void limits() { DuoChat.gameLimit = 20; DuoChat.dailyLimit = 400; }

    private DuoRooms rooms(DuoChat.Model m) {
        DuoRooms r = new DuoRooms(Map.of("duration", 120.0, "arrivalsStopAt", 100.0), null, null, Logger.getAnonymousLogger());
        r.chatModel = m;
        return r;
    }

    @SuppressWarnings("unchecked")
    private static String token(Map<String, Object> made, String role) { return ((Map<String, String>) made.get("tokens")).get(role); }

    private static boolean ok(Map<String, Object> m) { return Boolean.TRUE.equals(m.get("ok")); }

    /** A game with the player tactical and the chatting AI strategic, run until the AI has sent its first team. */
    private Object[] started(DuoRooms rooms) {
        Map<String, Object> made = rooms.create(Map.of("strategic", "chat", "tactical", "human"), 7L, null);
        String id = (String) made.get("roomId"), tok = token(made, "tactical");
        DuoChat chat = (DuoChat) rooms.room(id).seats.get("strategic").agent;
        chat.runner = Runnable::run;   // answer at once, not on another thread
        assertTrue(ok(rooms.action(id, tok, Map.of("type", "DUO_START"))));
        for (int i = 0; i < 600 && chat.transcript().isEmpty(); i++) { rooms.stateJson(id, tok); rooms.step(DuoEngine.TICK); }
        return new Object[]{id, tok, chat};
    }

    @Test
    void withoutAModelThePartnerIsThePlainAi() {
        DuoRooms rooms = rooms(null);
        Map<String, Object> made = rooms.create(Map.of("strategic", "human", "tactical", "chat"), 1L, null);
        DuoRooms.Seat seat = rooms.room((String) made.get("roomId")).seats.get("tactical");
        assertEquals("ai", seat.kind);
        assertFalse(seat.agent instanceof DuoChat);
        assertEquals(false, rooms.rulesJson().get("chat"));
    }

    @Test
    void itExplainsItsMovesFromTheRulesAndTheStateSaysWhoItIs() {
        DuoRooms rooms = rooms(model);
        Object[] g = started(rooms);
        String id = (String) g[0], tok = (String) g[1];
        DuoChat chat = (DuoChat) g[2];
        DuoChat.Line first = chat.transcript().get(0);
        assertEquals("note", first.who());
        assertTrue(first.text().startsWith("Sent "), first.text());
        String state = rooms.stateJson(id, tok);
        assertTrue(state.contains("\"kind\":\"chat\""));
        assertTrue(state.contains("\"chat\":{\"lines\""));
        assertTrue(model.prompts.isEmpty(), "explaining a move costs no model call");
    }

    @Test
    void aPlainRequestBecomesAGameActionAndTheReplyArrives() {
        DuoRooms rooms = rooms(model);
        Object[] g = started(rooms);
        String id = (String) g[0], tok = (String) g[1];
        DuoChat chat = (DuoChat) g[2];
        DuoEngine e = rooms.room(id).engine;
        DuoModel.Mission m = e.missions().stream().filter(x -> "active".equals(x.status)).findFirst().orElseThrow();
        String type = DuoRules.TYPES[0];
        for (String t : DuoRules.TYPES) if (DuoAI.Strategic.hub(e).get(t) > 0) { type = t; break; }
        long before = e.drones().values().stream().filter(d -> m.id.equals(d.missionId)).count();
        model.call = new DuoChat.ToolCall("send_drones", Map.of("missionId", m.id, "droneType", type, "count", 1));
        assertTrue(ok(rooms.action(id, tok, Map.of("type", "DUO_CHAT", "text", "Please send me one more " + type + " for " + m.id))));
        assertEquals("Done.", model.results.get(0));
        assertEquals(before + 1, e.drones().values().stream().filter(d -> m.id.equals(d.missionId)).count());
        assertTrue(model.prompts.get(0).contains(m.id), "the model sees the live game");
        List<DuoChat.Line> lines = chat.transcript();
        assertEquals("partner", lines.get(lines.size() - 1).who());
        assertEquals("On it.", lines.get(lines.size() - 1).text());
        assertTrue(lines.stream().anyMatch(l -> l.who().equals("you")));
        // A tool it does not have for this role is refused
        model.call = new DuoChat.ToolCall("release_drones", Map.of("missionId", m.id, "droneType", type, "count", 1));
        assertTrue(ok(rooms.action(id, tok, Map.of("type", "DUO_CHAT", "text", "release one"))));
        assertEquals("Not your role.", model.results.get(1));
    }

    @Test
    void messagesAreLimitedPerGameAndPerDay() {
        DuoChat.gameLimit = 2;
        DuoRooms rooms = rooms(model);
        Object[] g = started(rooms);
        String id = (String) g[0], tok = (String) g[1];
        assertTrue(ok(rooms.action(id, tok, Map.of("type", "DUO_CHAT", "text", "hi"))));
        assertTrue(ok(rooms.action(id, tok, Map.of("type", "DUO_CHAT", "text", "hi again"))));
        assertFalse(ok(rooms.action(id, tok, Map.of("type", "DUO_CHAT", "text", "and again"))));
        assertEquals(2, model.prompts.size());

        DuoChat.gameLimit = 20;
        DuoChat.dailyLimit = 0;
        Object[] g2 = started(rooms);
        assertTrue(ok(rooms.action((String) g2[0], (String) g2[1], Map.of("type", "DUO_CHAT", "text", "hello"))));
        assertEquals(2, model.prompts.size(), "over the daily limit the model is not called");
        List<DuoChat.Line> lines = ((DuoChat) g2[2]).transcript();
        assertTrue(lines.get(lines.size() - 1).text().contains("daily limit"));
    }

    @Test
    void whenTheModelFailsItSaysSoOnceAndKeepsPlaying() {
        model.fail = true;
        DuoRooms rooms = rooms(model);
        Object[] g = started(rooms);
        String id = (String) g[0], tok = (String) g[1];
        DuoChat chat = (DuoChat) g[2];
        rooms.action(id, tok, Map.of("type", "DUO_CHAT", "text", "hello?"));
        rooms.action(id, tok, Map.of("type", "DUO_CHAT", "text", "anyone?"));
        long sorry = chat.transcript().stream().filter(l -> l.text().startsWith("Sorry")).count();
        assertEquals(1, sorry);
        assertFalse(rooms.stateJson(id, tok).contains("down"), "error details stay out of the player's state");
        for (int i = 0; i < 50; i++) rooms.step(DuoEngine.TICK);
        assertEquals("playing", rooms.room(id).engine.phase());
    }

    @Test
    void onlyAPlayerWithAChattingPartnerCanChat() {
        DuoRooms rooms = rooms(model);
        Map<String, Object> made = rooms.create(Map.of("strategic", "ai", "tactical", "human"), 3L, null);
        String id = (String) made.get("roomId");
        assertFalse(ok(rooms.action(id, token(made, "tactical"), Map.of("type", "DUO_CHAT", "text", "hi"))));
    }
}

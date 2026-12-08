package server.controller.handler;

import server.Simulator;
import server.strattac.StratTacEngine;
import server.strattac.duo.DuoRooms;
import tool.GsonUtils;
import tool.HttpServer.Request;
import tool.HttpServer.Response;

import java.io.IOException;
import java.util.Map;

/**
 * REST API for the strategic/tactical study:
 *   GET  /strattac/config  the scenario's strattac and interface blocks
 *   GET  /strattac/state   a snapshot of the engine state (polled by every view)
 *   GET  /strattac/results  the participant file so far (study_<participant>_<condition>_<seed>.json), as a download
 *   GET  /strattac/snapshot a mid-session snapshot with the live state and all events so far, as a download
 *   POST /strattac/match   {"role": "strategic"|"tactical"|"either"}: join a waiting game whose open seat fits, or
 *                          open one for the next player; answers like /room, with "matched"
 *   POST /strattac/action  one operator action, as a JSON object with a "type" field
 *
 * In duo mode (a scenario with "strattac": {"mode": "duo"}) many games run at once, each in a room:
 *   POST /strattac/room    open a room: {"seats": {"strategic": "human"|"ai"|"chat", "tactical": ...}, "tutorial"?: true}, "seed"?}
 *                          answers {"roomId", "seed", "tokens": {role: token}}
 *   GET  /strattac/state?room=<id>&token=<token>   the room's state, with the caller's role as "you"
 *   POST /strattac/match   {"role": "strategic"|"tactical"|"either"}: join a waiting game whose open seat fits, or
 *                          open one for the next player; answers like /room, with "matched"
 *   POST /strattac/action  {"room", "token", "type", ...}; the token decides the role. DUO_START starts the game.
 */
public class StratTacHandler extends RestHandler {

    public StratTacHandler(String handlerName, Simulator simulator) {
        super(handlerName, simulator);
    }

    @Override
    public void handleGet(Request req, Response resp) throws IOException, UnregisteredPathException {
        String rPath = parseRemainingPath(req.getPath());
        if (rPath == null) rPath = "";
        switch (rPath) {
            case "/config":
                sendJson(resp, simulator.getStratTacController().configJson());
                break;
            case "/state": {
                DuoRooms rooms = simulator.getStratTacController().getDuoRooms();
                if (rooms != null) {
                    Map<String, String> q = req.getParams();
                    String json = rooms.stateJson(q.get("room"), q.get("token"));
                    if (json == null) resp.send(404, "No such game");
                    else sendJson(resp, json);
                    break;
                }
                StratTacEngine engine = simulator.getStratTacController().getEngine();
                if (engine == null) resp.send(404, "No strategic/tactical study is loaded");
                else sendJson(resp, engine.snapshotJson());
                break;
            }
            case "/results":
            case "/snapshot": {
                StratTacEngine engine = simulator.getStratTacController().getEngine();
                if (engine == null) { resp.send(404, "No strategic/tactical study is loaded"); break; }
                StratTacEngine.StudyConfig c = engine.studyConfig();
                String name = safe(c.participantId) + (rPath.equals("/results") ? "_" + safe(c.condition) + "_" + c.seed : "");
                String file = rPath.equals("/results") ? "study_" + name + ".json"
                        : "sar_snapshot_" + name + "_s" + engine.sessionNumber() + "_" + System.currentTimeMillis() + ".json";
                resp.getHeaders().add("Content-Disposition", "attachment; filename=\"" + file + "\"");
                sendJson(resp, rPath.equals("/results") ? engine.studyPayloadJson() : engine.snapshotPayloadJson());
                break;
            }
            default:
                throw new UnregisteredPathException("No method for handling GET request on " + req.getPath());
        }
    }

    @Override
    public void handlePost(Request req, Response resp) throws IOException, UnregisteredPathException {
        String rPath = parseRemainingPath(req.getPath());
        DuoRooms rooms = simulator.getStratTacController().getDuoRooms();
        if (rooms != null && ("/room".equals(rPath) || "/match".equals(rPath) || "/action".equals(rPath))) {
            handleDuoPost(rooms, rPath, req, resp);
            return;
        }
        if (!"/action".equals(rPath))
            throw new UnregisteredPathException("No method for handling POST request on " + req.getPath());
        StratTacEngine engine = simulator.getStratTacController().getEngine();
        if (engine == null) {
            resp.send(404, "No strategic/tactical study is loaded");
            return;
        }
        Object body;
        try {
            body = GsonUtils.fromJson(req.getBodyContent());
        } catch (RuntimeException e) {
            resp.send(400, "Expected a JSON object");
            return;
        }
        if (!(body instanceof Map<?, ?> action) || !(action.get("type") instanceof String)) {
            resp.send(400, "Expected a JSON object with a \"type\" field");
            return;
        }
        @SuppressWarnings("unchecked")
        String result = engine.dispatch((Map<String, Object>) action);
        sendJson(resp, result);
    }

    @SuppressWarnings("unchecked")
    private void handleDuoPost(DuoRooms rooms, String rPath, Request req, Response resp) throws IOException {
        Map<String, Object> body;
        try {
            Object o = GsonUtils.fromJson(req.getBodyContent());
            body = o instanceof Map<?, ?> m ? (Map<String, Object>) m : null;
        } catch (RuntimeException e) {
            body = null;
        }
        if (body == null) {
            resp.send(400, "Expected a JSON object");
            return;
        }
        if ("/room".equals(rPath)) {
            Map<String, String> seats = new java.util.LinkedHashMap<>();
            if (body.get("seats") instanceof Map<?, ?> m)
                for (Map.Entry<?, ?> e : m.entrySet()) {
                    String kind = String.valueOf(e.getValue());
                    if (!kind.equals("human") && !kind.equals("ai") && !kind.equals("chat")) kind = "open";
                    seats.put(String.valueOf(e.getKey()), kind);
                }
            Long seed = body.get("seed") instanceof Number n ? n.longValue() : null;
            try {
                sendJson(resp, GsonUtils.toJson(rooms.create(seats, seed, null, Boolean.TRUE.equals(body.get("tutorial")))));
            } catch (IllegalStateException e) {
                resp.send(503, e.getMessage());
            }
            return;
        }
        if ("/match".equals(rPath)) {
            String role = body.get("role") instanceof String r && (r.equals("strategic") || r.equals("tactical")) ? r : "either";
            try {
                sendJson(resp, GsonUtils.toJson(rooms.match(role)));
            } catch (IllegalStateException e) {
                resp.send(503, e.getMessage());
            }
            return;
        }
        if (!(body.get("type") instanceof String)) {
            resp.send(400, "Expected a JSON object with a \"type\" field");
            return;
        }
        String room = body.get("room") instanceof String r ? r : null;
        String token = body.get("token") instanceof String t ? t : null;
        sendJson(resp, GsonUtils.toJson(rooms.action(room, token, body)));
    }

    private static String safe(String s) {
        String out = s == null ? "" : s.replaceAll("[^A-Za-z0-9._-]", "-");
        return out.isEmpty() ? "anon" : out;
    }

    private static void sendJson(Response resp, String json) throws IOException {
        resp.getHeaders().add("Content-type", "application/json; charset=utf-8");
        resp.send(200, json);
    }
}

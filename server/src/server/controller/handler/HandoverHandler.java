package server.controller.handler;

import server.Simulator;
import server.controller.CompanionController.Refused;
import server.controller.HandoverController;
import tool.HttpServer.Request;
import tool.HttpServer.Response;

import java.io.IOException;
import java.util.Map;

/**
 * The handover page's requests (see {@link server.handover.HandoverEngine} and docs/handover.md).
 * {@code GET /handover/state} is everything the page shows. The rest are POSTs with a JSON object:
 * brief and take {seat, drone}, leave {}, back {seat, pattern, note}, search {drone, area, after}, relay {drone, x, y},
 * judge {picture, verdict}, answer {call, option}, settings {keepUp, calling}.
 */
public class HandoverHandler extends RestHandler {

    public HandoverHandler(String handlerName, Simulator simulator) {
        super(handlerName, simulator);
    }

    @Override
    public void handleGet(Request req, Response resp) throws IOException, UnregisteredPathException {
        if (!"/state".equals(parseRemainingPath(req.getPath()))) throw new UnregisteredPathException("No method for handling GET request on " + req.getPath());
        try {
            CompanionHandler.sendJson(resp, 200, simulator.getHandoverController().state());
        } catch (Refused e) {
            CompanionHandler.sendJson(resp, e.status, Map.of("error", e.getMessage()));
        }
    }

    @Override
    public void handlePost(Request req, Response resp) throws IOException, UnregisteredPathException {
        HandoverController h = simulator.getHandoverController();
        String path = String.valueOf(parseRemainingPath(req.getPath()));
        try {
            Map<?, ?> b = CompanionHandler.body(req);
            Object answer = switch (path) {
                case "/brief" -> h.act(e -> e.brief(text(b, "seat"), text(b, "drone")));
                case "/leave" -> h.act(e -> e.leaveBrief());
                case "/take" -> h.take(text(b, "seat"), text(b, "drone"));
                case "/back" -> h.back(text(b, "seat"), text(b, "pattern"), text(b, "note"));
                case "/search" -> h.act(e -> e.search(text(b, "drone"), text(b, "area"), Boolean.TRUE.equals(b.get("after"))));
                case "/relay" -> h.act(e -> e.relay(text(b, "drone"), number(b, "x"), number(b, "y")));
                case "/judge" -> h.act(e -> e.judge((int) number(b, "picture"), text(b, "verdict")));
                case "/answer" -> h.act(e -> e.answer((int) number(b, "call"), (int) number(b, "option")));
                case "/settings" -> h.act(e -> e.settings(b.get("keepUp"), b.get("calling")));
                default -> throw new UnregisteredPathException("No method for handling POST request on " + req.getPath());
            };
            CompanionHandler.sendJson(resp, 200, answer);
        } catch (Refused e) {
            CompanionHandler.sendJson(resp, e.status, Map.of("error", e.getMessage()));
        }
    }

    private static String text(Map<?, ?> body, String key) {
        return body.get(key) == null ? null : String.valueOf(body.get(key));
    }

    private static double number(Map<?, ?> body, String key) {
        return body.get(key) instanceof Number n ? n.doubleValue() : -1;
    }
}

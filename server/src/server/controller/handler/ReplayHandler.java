package server.controller.handler;

import server.HostedMode;
import server.Simulator;
import server.controller.CompanionController.Refused;
import server.controller.ReplayController;
import tool.HttpServer.Request;
import tool.HttpServer.Response;

import java.io.IOException;
import java.util.Map;

/**
 * Recorded flights (see {@link ReplayController} and docs/recorded-flights.md).
 * <ul>
 *   <li>{@code GET /recordings} the flights that can be watched, and what is open</li>
 *   <li>{@code GET /recordings/now} what is open, the moment it is at and where its vehicles are</li>
 *   <li>{@code GET /recordings/tracks} the open flight's ways, for drawing</li>
 *   <li>{@code POST /recordings/open} {@code {id}}, {@code /recordings/set} {@code {playing, t, speed}}, {@code /recordings/close}</li>
 *   <li>{@code POST /recordings/look} {@code {agent, tilt, mode, view}} asks the companion for the view from a vehicle</li>
 * </ul>
 * All refused in the online demo.
 */
public class ReplayHandler extends RestHandler {

    public ReplayHandler(String handlerName, Simulator simulator) {
        super(handlerName, simulator);
    }

    @Override
    public void handleGet(Request req, Response resp) throws IOException, UnregisteredPathException {
        if (refuseHosted(resp)) return;
        String rest = parseRemainingPath(req.getPath());
        try {
            if (rest == null || rest.equals("/")) CompanionHandler.sendJson(resp, 200, Map.of("flights", replay().list(), "now", replay().status()));
            else if (rest.equals("/now")) CompanionHandler.sendJson(resp, 200, replay().status());
            else if (rest.equals("/tracks")) CompanionHandler.sendJson(resp, 200, replay().tracks());
            else throw new UnregisteredPathException("No method for handling GET request on " + req.getPath());
        } catch (Refused e) {
            CompanionHandler.sendJson(resp, e.status, Map.of("error", e.getMessage()));
        }
    }

    @Override
    public void handlePost(Request req, Response resp) throws IOException, UnregisteredPathException {
        if (refuseHosted(resp)) return;
        String rest = String.valueOf(parseRemainingPath(req.getPath()));
        try {
            switch (rest) {
                case "/open" -> CompanionHandler.sendJson(resp, 200, replay().open(String.valueOf(CompanionHandler.body(req).get("id"))));
                case "/set" -> CompanionHandler.sendJson(resp, 200, replay().set(CompanionHandler.body(req)));
                case "/close" -> CompanionHandler.sendJson(resp, 200, replay().close());
                case "/look" -> CompanionHandler.sendJson(resp, 200, Map.of("camera", replay().look(CompanionHandler.body(req))));
                default -> throw new UnregisteredPathException("No method for handling POST request on " + req.getPath());
            }
        } catch (Refused e) {
            CompanionHandler.sendJson(resp, e.status, Map.of("error", e.getMessage()));
        }
    }

    private ReplayController replay() {
        return simulator.getReplayController();
    }

    private static boolean refuseHosted(Response resp) throws IOException {
        if (!HostedMode.enabled()) return false;
        resp.sendError(403, "Not available in the online demo");
        return true;
    }
}

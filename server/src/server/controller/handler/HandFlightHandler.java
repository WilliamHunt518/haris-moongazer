package server.controller.handler;

import server.Simulator;
import server.controller.CompanionController.Refused;
import server.controller.HandFlightController;
import tool.GsonUtils;
import tool.HttpServer.Request;
import tool.HttpServer.Response;

import java.io.IOException;
import java.util.Map;

/**
 * Flying one simulated drone by hand (see {@link HandFlightController} and docs/hand-flight.md).
 * {@code POST /flight/take} {id} answers a token, which goes with every {@code POST /flight/stick}
 * {token, forward, right, climb, turn} (each -1 to 1), {@code POST /flight/wingmen} {token, count, shape: v, line or ahead} and
 * {@code POST /flight/give-back} {token}.
 */
public class HandFlightHandler extends RestHandler {

    public HandFlightHandler(String handlerName, Simulator simulator) {
        super(handlerName, simulator);
    }

    @Override
    public void handlePost(Request req, Response resp) throws IOException, UnregisteredPathException {
        HandFlightController flights = simulator.getHandFlightController();
        String path = String.valueOf(parseRemainingPath(req.getPath()));
        try {
            Map<?, ?> body = CompanionHandler.body(req);
            Object answer = switch (path) {
                case "/take" -> flights.take(String.valueOf(body.get("id")));
                case "/stick" -> flights.stick(String.valueOf(body.get("token")), body);
                case "/wingmen" -> flights.wingmen(String.valueOf(body.get("token")), body.get("count") instanceof Number n ? n.intValue() : -1, String.valueOf(body.get("shape")));
                case "/give-back" -> flights.giveBack(String.valueOf(body.get("token")));
                default -> throw new UnregisteredPathException("No method for handling POST request on " + req.getPath());
            };
            CompanionHandler.sendJson(resp, 200, answer);
        } catch (Refused e) {
            CompanionHandler.sendJson(resp, e.status, Map.of("error", e.getMessage()));
        }
    }
}

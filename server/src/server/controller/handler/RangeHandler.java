package server.controller.handler;

import server.HostedMode;
import server.Simulator;
import tool.GsonUtils;
import tool.HttpServer.Request;
import tool.HttpServer.Response;

import java.io.IOException;
import java.util.Map;
import java.util.Set;

/**
 * The signal page (range.html): how well the radio reaches a real drone, for a phone on the same network.
 * <ul>
 *   <li>{@code GET /range?walk=ID&have=N} each radio's signal, and the range walk's samples from the Nth on</li>
 *   <li>{@code POST /range/action} start, stop or mark a range walk, or say where the phone is</li>
 * </ul>
 * Unlike /fleet this answers to other devices, so it passes on only {@link #ALLOWED}: nothing here can reach a drone.
 * tools/vehicles/range_walk.py does the work. Off in the online demo.
 */
public class RangeHandler extends RestHandler {

    private static final Set<String> ALLOWED = Set.of("walkStart", "walkStop", "walkMark", "phone");

    public RangeHandler(String handlerName, Simulator simulator) {
        super(handlerName, simulator);
    }

    @Override
    public void handleGet(Request req, Response resp) throws IOException, UnregisteredPathException {
        if (refused(resp)) return;
        if (parseRemainingPath(req.getPath()) != null)
            throw new UnregisteredPathException("No method for handling GET request on " + req.getPath());
        Map<String, String> q = req.getParams();
        int have = 0;
        try {
            have = Integer.parseInt(q.getOrDefault("have", "0"));
        } catch (NumberFormatException e) {
            // send it all
        }
        FleetHandler.sendJson(resp, 200, FleetHandler.FLEET.range(q.get("walk"), have));
    }

    @Override
    public void handlePost(Request req, Response resp) throws IOException, UnregisteredPathException {
        if (refused(resp)) return;
        if (!"/action".equals(parseRemainingPath(req.getPath())))
            throw new UnregisteredPathException("No method for handling POST request on " + req.getPath());
        // Another website open in the browser can't send this header
        if (req.getHeaders().get("X-HARIS-Fleet") == null) {
            FleetHandler.sendJson(resp, 403, Map.of("error", "Missing X-HARIS-Fleet header"));
            return;
        }
        Object body = null;
        try {
            body = GsonUtils.fromJson(req.getBodyContent());
        } catch (RuntimeException e) {
            // answered below
        }
        if (!(body instanceof Map<?, ?> m) || !(m.get("type") instanceof String type) || !ALLOWED.contains(type))
            FleetHandler.sendJson(resp, 400, Map.of("error", "type must be one of " + ALLOWED));
        else if (FleetHandler.FLEET.ask(m))
            FleetHandler.sendJson(resp, 200, Map.of("ok", true));
        else
            FleetHandler.sendJson(resp, 409, Map.of("error", "The drone helper isn't running on the laptop"));
    }

    private static boolean refused(Response resp) throws IOException {
        if (!HostedMode.enabled()) return false;
        FleetHandler.sendJson(resp, 403, Map.of("error", "Not available in the online demo"));
        return true;
    }
}

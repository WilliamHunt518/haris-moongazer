package server.controller.handler;

import server.HostedMode;
import server.Simulator;
import server.vehicles.Fleet;
import tool.GsonUtils;
import tool.HttpServer.Request;
import tool.HttpServer.Response;

import java.io.IOException;
import java.util.Map;

/**
 * The Drones page (fleet.html): a mailbox between the browser and tools/vehicles/fleet.py, which owns the USB ports and
 * radios (see {@link Fleet} and docs/real-vehicles.md).
 * <ul>
 *   <li>{@code GET /fleet} what the helper last reported</li>
 *   <li>{@code POST /fleet/action} the page asks for something: JSON {type, ...}</li>
 *   <li>{@code POST /fleet/helper} the helper reports its state and collects the actions waiting for it</li>
 * </ul>
 * These can change a drone's settings, so they answer only to this computer, and only to our own page: another website
 * open in the browser can't send the X-HARIS-Fleet header, and a foreign Host name is refused. Off in the online demo.
 */
public class FleetHandler extends RestHandler {

    /** Survives a change of mission, unlike the vehicle gateway. */
    private static final Fleet FLEET = new Fleet();

    public FleetHandler(String handlerName, Simulator simulator) {
        super(handlerName, simulator);
    }

    @Override
    public void handleGet(Request req, Response resp) throws IOException, UnregisteredPathException {
        if (refused(req, resp)) return;
        if (parseRemainingPath(req.getPath()) != null)
            throw new UnregisteredPathException("No method for handling GET request on " + req.getPath());
        sendJson(resp, 200, FLEET.view());
    }

    @Override
    public void handlePost(Request req, Response resp) throws IOException, UnregisteredPathException {
        if (refused(req, resp)) return;
        if (req.getHeaders().get("X-HARIS-Fleet") == null) {
            sendJson(resp, 403, Map.of("error", "Missing X-HARIS-Fleet header"));
            return;
        }
        Object body = null;
        try {
            body = GsonUtils.fromJson(req.getBodyContent());
        } catch (RuntimeException e) {
            // answered below
        }
        if (!(body instanceof Map<?, ?> m)) {
            sendJson(resp, 400, Map.of("error", "Expected a JSON object"));
            return;
        }
        String rest = parseRemainingPath(req.getPath());
        if ("/helper".equals(rest)) {
            sendJson(resp, 200, Map.of("actions", FLEET.report(m)));
        } else if ("/action".equals(rest)) {
            if (FLEET.ask(m)) sendJson(resp, 200, Map.of("ok", true));
            else sendJson(resp, 409, Map.of("error", "The drone helper isn't running"));
        } else {
            throw new UnregisteredPathException("No method for handling POST request on " + req.getPath());
        }
    }

    private static boolean refused(Request req, Response resp) throws IOException {
        if (HostedMode.enabled()) {
            sendJson(resp, 403, Map.of("error", "Not available in the online demo"));
            return true;
        }
        String host = String.valueOf(req.getHeaders().get("Host")).replaceFirst(":\\d+$", "");
        if (req.isLocal() && (host.equals("localhost") || host.equals("127.0.0.1") || host.equals("[::1]"))) return false;
        sendJson(resp, 403, Map.of("error", "Open this page on the computer that HARIS runs on (http://localhost:44101/fleet.html)"));
        return true;
    }

    private static void sendJson(Response resp, int status, Object o) throws IOException {
        resp.getHeaders().add("Content-type", "application/json; charset=utf-8");
        resp.send(status, GsonUtils.toJson(o));
    }
}

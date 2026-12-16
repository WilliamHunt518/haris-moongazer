package server.controller.handler;

import server.HostedMode;
import server.Simulator;
import server.vehicles.VehicleGateway;
import tool.GsonUtils;
import tool.HttpServer.Request;
import tool.HttpServer.Response;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Vehicle gateway endpoints (see {@link VehicleGateway} and docs/real-vehicles.md).
 * <ul>
 *   <li>{@code GET /vehicles} connected vehicles and the mission's limits</li>
 *   <li>{@code POST /vehicles} register: JSON {protocol, key, platform, model, name, position, video}</li>
 *   <li>{@code POST /vehicles/<id>/telemetry} JSON telemetry; answers with the vehicle's current command</li>
 *   <li>{@code POST /vehicles/<id>/command} operator: JSON {type: hold | rth | resume}</li>
 *   <li>{@code DELETE /vehicles/<id>} the vehicle leaves</li>
 * </ul>
 * The vehicle's token goes in the {@code X-Vehicle-Token} header (or a "token" field). Off in the online demo.
 */
public class VehicleHandler extends RestHandler {

    public VehicleHandler(String handlerName, Simulator simulator) {
        super(handlerName, simulator);
    }

    @Override
    public void handleGet(Request req, Response resp) throws IOException {
        if (refuseHosted(resp)) return;
        String rest = parseRemainingPath(req.getPath());
        if (rest != null && rest.length() > 1) {
            try {
                sendJson(resp, 200, gateway().detail(rest.substring(1).split("/")[0]));
            } catch (VehicleGateway.Refused e) {
                sendJson(resp, e.status, Map.of("error", e.getMessage()));
            }
            return;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("protocol", VehicleGateway.PROTOCOL);
        m.put("enabled", gateway().isEnabled());
        m.put("limits", gateway().limits());
        m.put("vehicles", gateway().list());
        sendJson(resp, 200, m);
    }

    @Override
    public void handlePost(Request req, Response resp) throws IOException, UnregisteredPathException {
        if (refuseHosted(resp)) return;
        Map<?, ?> body = readBody(req, resp);
        if (body == null) return;
        String rest = parseRemainingPath(req.getPath());
        try {
            if (rest == null || rest.equals("/")) {
                sendJson(resp, 200, gateway().register(body));
                return;
            }
            String[] parts = rest.substring(1).split("/");
            if (parts.length == 2 && parts[1].equals("telemetry")) {
                sendJson(resp, 200, gateway().telemetry(parts[0], token(req, body), body));
            } else if (parts.length == 2 && parts[1].equals("teleop")) {
                sendJson(resp, 200, gateway().teleop(parts[0], body));
            } else if (parts.length == 2 && parts[1].equals("command")) {
                gateway().operatorCommand(parts[0], String.valueOf(body.get("type")));
                resp.sendOkay();
            } else {
                throw new UnregisteredPathException("No method for handling POST request on " + req.getPath());
            }
        } catch (VehicleGateway.Refused e) {
            sendJson(resp, e.status, Map.of("error", e.getMessage()));
        }
    }

    @Override
    public void handleDelete(Request req, Response resp) throws IOException {
        if (refuseHosted(resp)) return;
        String id = parseId(req.getPath());
        try {
            gateway().leave(id, req.getHeaders().get("X-Vehicle-Token"));
            resp.sendOkay();
        } catch (VehicleGateway.Refused e) {
            sendJson(resp, e.status, Map.of("error", e.getMessage()));
        }
    }

    private VehicleGateway gateway() {
        return simulator.getVehicleGateway();
    }

    private static String token(Request req, Map<?, ?> body) {
        String t = req.getHeaders().get("X-Vehicle-Token");
        return t != null ? t : body.get("token") instanceof String s ? s : null;
    }

    private static boolean refuseHosted(Response resp) throws IOException {
        if (!HostedMode.enabled()) return false;
        resp.sendError(403, "Not available in the online demo");
        return true;
    }

    private static Map<?, ?> readBody(Request req, Response resp) throws IOException {
        try {
            if (GsonUtils.fromJson(req.getBodyContent()) instanceof Map<?, ?> m) return m;
        } catch (RuntimeException e) {
            // fall through
        }
        sendJson(resp, 400, Map.of("error", "Expected a JSON object"));
        return null;
    }

    private static void sendJson(Response resp, int status, Object o) throws IOException {
        resp.getHeaders().add("Content-type", "application/json; charset=utf-8");
        resp.send(status, GsonUtils.toJson(o));
    }
}

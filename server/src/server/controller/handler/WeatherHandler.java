package server.controller.handler;

import server.HostedMode;
import server.Simulator;
import server.model.Coordinate;
import server.vehicles.VehicleGateway;
import server.vehicles.Weather;
import tool.GsonUtils;
import tool.HttpServer.Request;
import tool.HttpServer.Response;

import java.io.IOException;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Weather at the hub of a mission built on the spot ({@link Weather}; shown by app/weather.js).
 * <ul>
 *   <li>{@code GET /weather} what is known now: warnings, the hours ahead, the nearest rain. Never waits on the network</li>
 *   <li>{@code GET /weather/radar/<time>/<z>/<x>/<y>.png} a radar picture from the list in the answer above, zoom 0 to 7</li>
 *   <li>{@code POST /weather/limits} JSON {gustGood, gustMax} in miles an hour</li>
 * </ul>
 * Only for the computer that HARIS runs on, as /mission is, and off in the online demo.
 */
public class WeatherHandler extends RestHandler {

    private static final Pattern PICTURE = Pattern.compile("/radar/(\\d{1,12})/(\\d)/(\\d{1,3})/(\\d{1,3})\\.png");
    private static final Weather WEATHER = new Weather();

    public WeatherHandler(String handlerName, Simulator simulator) {
        super(handlerName, simulator);
    }

    @Override
    public void handleGet(Request req, Response resp) throws IOException, UnregisteredPathException {
        if (refused(req, resp)) return;
        String rest = parseRemainingPath(req.getPath());
        if (rest == null) {
            Coordinate hub = simulator.getFieldMission().hub();
            FleetHandler.sendJson(resp, 200, hub == null ? Map.of("active", false) : WEATHER.view(hub.getLatitude(), hub.getLongitude()));
            return;
        }
        Matcher m = PICTURE.matcher(rest);
        if (!m.matches()) throw new UnregisteredPathException("No method for handling GET request on " + req.getPath());
        byte[] png = WEATHER.picture(Long.parseLong(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)), Integer.parseInt(m.group(4)));
        if (png == null) {
            FleetHandler.sendJson(resp, 404, Map.of("error", "No such radar picture"));
            return;
        }
        resp.sendHeaders(200, png.length, -1, null, "image/png", null);
        if (resp.getBody() != null) resp.getBody().write(png);
    }

    @Override
    public void handlePost(Request req, Response resp) throws IOException, UnregisteredPathException {
        if (refused(req, resp)) return;
        if (!"/limits".equals(parseRemainingPath(req.getPath())))
            throw new UnregisteredPathException("No method for handling POST request on " + req.getPath());
        // Another website open in the browser can't send this header
        if (req.getHeaders().get("X-HARIS-Mission") == null) {
            FleetHandler.sendJson(resp, 403, Map.of("error", "Missing X-HARIS-Mission header"));
            return;
        }
        Object body = null;
        try {
            body = GsonUtils.fromJson(req.getBodyContent());
        } catch (RuntimeException e) {
            // answered below
        }
        if (!(body instanceof Map<?, ?> m)) {
            FleetHandler.sendJson(resp, 400, Map.of("error", "Expected a JSON object"));
            return;
        }
        try {
            WEATHER.setLimits(m);
            FleetHandler.sendJson(resp, 200, Map.of("ok", true));
        } catch (VehicleGateway.Refused e) {
            FleetHandler.sendJson(resp, e.status, Map.of("error", e.getMessage()));
        }
    }

    private static boolean refused(Request req, Response resp) throws IOException {
        if (HostedMode.enabled()) {
            FleetHandler.sendJson(resp, 403, Map.of("error", "Not available in the online demo"));
            return true;
        }
        String host = String.valueOf(req.getHeaders().get("Host")).replaceFirst(":\\d+$", "");
        if (req.isLocal() && (host.equals("localhost") || host.equals("127.0.0.1") || host.equals("[::1]"))) return false;
        FleetHandler.sendJson(resp, 403, Map.of("error", "Open this page on the computer that HARIS runs on (http://localhost:44101)"));
        return true;
    }
}

package server.controller.handler;

import server.HostedMode;
import server.Simulator;
import server.controller.PlaceBuilder;
import tool.GsonUtils;
import tool.HttpServer.Request;
import tool.HttpServer.Response;

import java.io.IOException;
import java.util.Map;

/**
 * Places for the 3D companion, built from a point on the map ({@link PlaceBuilder}; the page is places.html, and
 * docs/places.md has the rest).
 * <ul>
 *   <li>{@code GET /places} whether places can be built here, those built so far, and how the newest build is doing</li>
 *   <li>{@code POST /places} JSON {name, lat, lng, across}: build the square around that point, 2 km across unless
 *       {@code across} says 4, 10 or 20. Answers at once; ask
 *       {@code GET /places} for the progress. <b>409</b> while another is being built</li>
 * </ul>
 * Building downloads data and writes files, so it answers only to this computer and only to our own pages or a
 * program: another website open in the browser can't send the X-HARIS-Places header. Off in the online demo.
 */
public class PlaceHandler extends RestHandler {

    private final PlaceBuilder builder;

    public PlaceHandler(String handlerName, Simulator simulator, PlaceBuilder builder) {
        super(handlerName, simulator);
        this.builder = builder;
    }

    @Override
    public void handleGet(Request req, Response resp) throws IOException, UnregisteredPathException {
        if (refused(req, resp)) return;
        if (parseRemainingPath(req.getPath()) != null)
            throw new UnregisteredPathException("No method for handling GET request on " + req.getPath());
        FleetHandler.sendJson(resp, 200, builder.view());
    }

    @Override
    public void handlePost(Request req, Response resp) throws IOException, UnregisteredPathException {
        if (refused(req, resp)) return;
        if (parseRemainingPath(req.getPath()) != null)
            throw new UnregisteredPathException("No method for handling POST request on " + req.getPath());
        if (req.getHeaders().get("X-HARIS-Places") == null) {
            FleetHandler.sendJson(resp, 403, Map.of("error", "Missing X-HARIS-Places header"));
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
            builder.start(m);
            FleetHandler.sendJson(resp, 202, Map.of("ok", true));
        } catch (PlaceBuilder.Refused e) {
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
        FleetHandler.sendJson(resp, 403, Map.of("error", "Open this page on the computer that HARIS runs on"));
        return true;
    }
}

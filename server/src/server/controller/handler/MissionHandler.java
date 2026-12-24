package server.controller.handler;

import server.HostedMode;
import server.Simulator;
import server.vehicles.FieldMission;
import server.vehicles.VehicleGateway;
import tool.GsonUtils;
import tool.HttpServer.Request;
import tool.HttpServer.Response;

import java.io.IOException;
import java.util.Map;

/**
 * A mission built on the spot ({@link FieldMission}; the page is sandbox.html?field=1).
 * <ul>
 *   <li>{@code GET /mission} whether one is running, its hub, fence and limits, and whether a saved one can be loaded</li>
 *   <li>{@code POST /mission/start} an empty mission; real vehicles can't join until the fence is set</li>
 *   <li>{@code POST /mission/hub} JSON {lat, lng}: place or move the hub</li>
 *   <li>{@code POST /mission/limits} JSON {geofence, maxAltitude, cruiseAltitude, maxSpeed, keepOut}: refused while a
 *       vehicle is in the air</li>
 *   <li>{@code POST /mission/guess} JSON {centre, reach, above}: trees at least that tall, from public height data, as
 *       suggested no-fly areas; nothing is put in force</li>
 *   <li>{@code POST /mission/mapped} JSON {centre, reach}: what OpenStreetMap has mapped there, asked by this server</li>
 *   <li>{@code POST /mission/simulated} add a simulated drone beside the hub, once the fence is in force</li>
 *   <li>{@code POST /mission/pack} JSON {name, flightSeconds, landsAt, newPack}: how long that drone flies on a full
 *       pack and the charge (percent) at which it lands itself; newPack says a fresh one has been fitted</li>
 *   <li>{@code POST /mission/path} JSON {do: record | stopRecording | fly | delete, vehicle, path, speed}: a path flown
 *       with the remote, for HARIS to fly again</li>
 *   <li>{@code POST /mission/restore} load the mission last saved on this computer</li>
 * </ul>
 * These set where real drones may fly, so they answer only to this computer and only to our own page (as /fleet does):
 * another website open in the browser can't send the X-HARIS-Mission header. Off in the online demo.
 */
public class MissionHandler extends RestHandler {

    public MissionHandler(String handlerName, Simulator simulator) {
        super(handlerName, simulator);
    }

    @Override
    public void handleGet(Request req, Response resp) throws IOException, UnregisteredPathException {
        if (refused(req, resp)) return;
        if (parseRemainingPath(req.getPath()) != null)
            throw new UnregisteredPathException("No method for handling GET request on " + req.getPath());
        FleetHandler.sendJson(resp, 200, mission().view());
    }

    @Override
    public void handlePost(Request req, Response resp) throws IOException, UnregisteredPathException {
        if (refused(req, resp)) return;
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
        String rest = String.valueOf(parseRemainingPath(req.getPath()));
        try {
            switch (rest) {
                case "/start" -> mission().start();
                case "/hub" -> mission().setHub(m);
                case "/limits" -> mission().setLimits(m);
                case "/pack" -> mission().setPack(m);
                case "/putback" -> mission().putBack(m);
                case "/give" -> mission().give(m);
                case "/path" -> mission().path(String.valueOf(m.get("do")), m);
                case "/simulated" -> {
                    FleetHandler.sendJson(resp, 200, Map.of("ok", true, "id", mission().addSimulated()));
                    return;
                }
                case "/mapped" -> {
                    FleetHandler.sendJson(resp, 200, mission().mapped(m));
                    return;
                }
                case "/guess" -> {
                    FleetHandler.sendJson(resp, 200, mission().guessTrees(m));
                    return;
                }
                case "/restore" -> {
                    int dropped = mission().restore();
                    FleetHandler.sendJson(resp, 200, Map.of("ok", true, "tasksLeftOut", dropped));
                    return;
                }
                default -> throw new UnregisteredPathException("No method for handling POST request on " + req.getPath());
            }
            FleetHandler.sendJson(resp, 200, Map.of("ok", true));
        } catch (VehicleGateway.Refused e) {
            FleetHandler.sendJson(resp, e.status, Map.of("error", e.getMessage()));
        }
    }

    private FieldMission mission() {
        return simulator.getFieldMission();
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

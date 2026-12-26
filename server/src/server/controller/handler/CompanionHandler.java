package server.controller.handler;

import server.HostedMode;
import server.Simulator;
import server.controller.CompanionController;
import server.controller.CompanionController.Refused;
import tool.GsonUtils;
import tool.HttpServer.Request;
import tool.HttpServer.Response;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Map;

/**
 * The 3D companion (see {@link CompanionController} and docs/companion.md).
 * <ul>
 *   <li>{@code GET /companion} whether one is connected</li>
 *   <li>{@code POST /companion} connect; answers the token for the header {@code X-Companion-Token}</li>
 *   <li>{@code GET /companion/world}, {@code GET /companion/update} the mission, for the companion only</li>
 *   <li>{@code POST /companion/scans/<id>} a scan's picture</li>
 *   <li>{@code GET /companion/pictures/<id>} and {@code .../<id>/about} the picture and its boxes, for the browser</li>
 *   <li>{@code POST /companion/cameras/<agent>} a frame of a live view, and {@code GET} the newest one, for the browser</li>
 *   <li>{@code GET /companion/wall} and {@code POST /companion/look}, for the camera wall (cameras.html): whose cameras there are, and asking for one</li>
 *   <li>{@code DELETE /companion} disconnect</li>
 * </ul>
 * All refused in the online demo.
 */
public class CompanionHandler extends RestHandler {

    private static final String TOKEN = "X-Companion-Token";

    public CompanionHandler(String handlerName, Simulator simulator) {
        super(handlerName, simulator);
    }

    @Override
    public void handleGet(Request req, Response resp) throws IOException, UnregisteredPathException {
        if (refuseHosted(resp)) return;
        String[] p = parts(req);
        String token = req.getHeaders().get(TOKEN);
        try {
            if (p.length == 0) sendJson(resp, 200, companion().status());
            else if (p.length == 1 && p[0].equals("world")) sendJson(resp, 200, companion().world(token));
            else if (p.length == 1 && p[0].equals("update")) sendJson(resp, 200, companion().update(token));
            else if (p.length == 1 && p[0].equals("wall")) sendJson(resp, 200, companion().wall());
            else if (p.length == 1 && p[0].equals("hub")) sendJson(resp, 200, companion().hub());
            else if (p.length == 2 && p[0].equals("pictures")) sendPicture(resp, p[1]);
            else if (p.length == 1 && p[0].equals("frames")) sendFrames(req, resp);
            else if (p.length == 2 && p[0].equals("cameras")) {
                Object[] frame = companion().newestFrame(p[1]);
                if (frame == null) resp.sendError(404, "No picture from that camera");
                else {
                    if (frame[2] != null) resp.getHeaders().add("X-Companion-View", (String) frame[2]);
                    if (frame[3] != null) resp.getHeaders().add("X-Companion-Seen", (String) frame[3]);
                    send(resp, (String) frame[0], (byte[]) frame[1]);
                }
            } else if (p.length == 3 && p[0].equals("pictures") && p[2].equals("about")) {
                Map<String, Object> about = companion().about(p[1]);
                if (about == null) sendJson(resp, 404, Map.of("error", "No such picture"));
                else sendJson(resp, 200, about);
            } else throw new UnregisteredPathException("No method for handling GET request on " + req.getPath());
        } catch (Refused e) {
            sendJson(resp, e.status, Map.of("error", e.getMessage()));
        }
    }

    @Override
    public void handlePost(Request req, Response resp) throws IOException, UnregisteredPathException {
        if (refuseHosted(resp)) return;
        String[] p = parts(req);
        try {
            if (p.length == 0) {
                // A web page elsewhere can post here from the operator's browser, but only a program can set this header
                if (req.getHeaders().get("X-Companion") == null) throw new Refused(400, "The X-Companion header is missing");
                sendJson(resp, 200, companion().connect(body(req)));
            } else if (p.length == 1 && p[0].equals("link")) {
                sendJson(resp, 200, Map.of("byDistance", companion().setLinkByDistance(Boolean.TRUE.equals(body(req).get("byDistance")))));
            } else if (p.length == 1 && p[0].equals("look")) {
                sendJson(resp, 200, Map.of("camera", companion().look(body(req))));
            } else if (p.length == 2 && p[0].equals("scans")) {
                String length = req.getHeaders().get("Content-Length");
                if (length != null && Long.parseLong(length.trim()) > CompanionController.MAX_PICTURE_BYTES * 3L / 2)
                    throw new Refused(413, "The picture is over 8 MB");
                companion().deliver(req.getHeaders().get(TOKEN), p[1], body(req));
                resp.sendOkay();
            } else if (p.length == 2 && p[0].equals("cameras")) {
                String length = req.getHeaders().get("Content-Length");
                if (length != null && Long.parseLong(length.trim()) > CompanionController.MAX_FRAME_BYTES * 3L / 2)
                    throw new Refused(413, "The frame is over 1 MB");
                companion().frame(req.getHeaders().get(TOKEN), p[1], body(req));
                resp.sendOkay();
            } else throw new UnregisteredPathException("No method for handling POST request on " + req.getPath());
        } catch (Refused e) {
            sendJson(resp, e.status, Map.of("error", e.getMessage()));
        }
    }

    @Override
    public void handleDelete(Request req, Response resp) throws IOException {
        if (refuseHosted(resp)) return;
        try {
            companion().disconnect(req.getHeaders().get(TOKEN));
            resp.sendOkay();
        } catch (Refused e) {
            sendJson(resp, e.status, Map.of("error", e.getMessage()));
        }
    }

    /**
     * GET /companion/frames?have=<id>:<number>,<id>:<number>: the frames newer than those numbers, one after another. Each is
     * four bytes with the length of a line of JSON about the frame, that JSON, and the picture ("bytes" in the JSON says how long).
     */
    private void sendFrames(Request req, Response resp) throws IOException {
        Map<String, Long> have = new java.util.LinkedHashMap<>();
        String asked = req.getParams().get("have");
        for (String one : asked == null ? new String[0] : asked.split(",")) {
            int at = one.lastIndexOf(':');
            if (at <= 0 || have.size() >= 12) continue;
            try {
                have.put(one.substring(0, at), Long.parseLong(one.substring(at + 1)));
            } catch (NumberFormatException e) {
                have.put(one.substring(0, at), 0L);
            }
        }
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        for (CompanionController.Sent f : companion().frames(have, 800)) {
            byte[] about = new com.google.gson.Gson().toJson(f.about()).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            out.write(new byte[]{(byte) (about.length >>> 24), (byte) (about.length >>> 16), (byte) (about.length >>> 8), (byte) about.length});
            out.write(about);
            out.write(f.picture());
        }
        send(resp, "application/octet-stream", out.toByteArray());
    }

    private void sendPicture(Response resp, String id) throws IOException {
        byte[] b = companion().picture(id);
        if (b == null) {
            resp.sendError(404, "No such picture");
            return;
        }
        send(resp, companion().pictureType(id), b);
    }

    private static void send(Response resp, String type, byte[] b) throws IOException {
        resp.getHeaders().add("Content-Type", type);
        resp.getHeaders().add("Cache-Control", "no-store");
        resp.sendHeaders(200, b.length, -1, null, null, null);
        resp.sendBody(new ByteArrayInputStream(b), b.length, null);
    }

    private CompanionController companion() {
        return simulator.getCompanionController();
    }

    private String[] parts(Request req) {
        String rest = parseRemainingPath(req.getPath());
        return rest == null || rest.equals("/") ? new String[0] : rest.substring(1).split("/");
    }

    static Map<?, ?> body(Request req) throws IOException, Refused {
        try {
            if (GsonUtils.fromJson(req.getBodyContent()) instanceof Map<?, ?> m) return m;
        } catch (RuntimeException e) {
            // fall through
        }
        throw new Refused(400, "Expected a JSON object");
    }

    private static boolean refuseHosted(Response resp) throws IOException {
        if (!HostedMode.enabled()) return false;
        resp.sendError(403, "Not available in the online demo");
        return true;
    }

    static void sendJson(Response resp, int status, Object o) throws IOException {
        resp.getHeaders().add("Content-type", "application/json; charset=utf-8");
        resp.send(status, GsonUtils.toJson(o));
    }
}

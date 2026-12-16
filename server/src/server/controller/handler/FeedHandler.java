package server.controller.handler;

import server.HostedMode;
import server.Simulator;
import tool.GsonUtils;
import tool.HttpServer.Request;
import tool.HttpServer.Response;

import java.io.IOException;
import java.util.Map;

/**
 * Camera and video feeds (see {@link server.controller.FeedController}).
 * <ul>
 *   <li>{@code GET /feeds} the current feeds (also in state.json as {@code cameraFeeds})</li>
 *   <li>{@code POST /feeds} JSON feed: add, or replace the one with the same id</li>
 *   <li>{@code DELETE /feeds/<id>} remove a feed</li>
 *   <li>{@code POST /feeds/log} JSON {event, feed, snapshot, decision, videoTime}: log what the operator did</li>
 * </ul>
 * The online demo (hosted mode) only allows GET and the log.
 */
public class FeedHandler extends RestHandler {

    public FeedHandler(String handlerName, Simulator simulator) {
        super(handlerName, simulator);
    }

    @Override
    public void handleGet(Request req, Response resp) throws IOException {
        resp.getHeaders().add("Content-type", "application/json; charset=utf-8");
        resp.send(200, GsonUtils.toJson(simulator.getState().getCameraFeeds()));
    }

    @Override
    public void handlePost(Request req, Response resp) throws IOException, UnregisteredPathException {
        String rPath = parseRemainingPath(req.getPath());
        Object body;
        try {
            body = GsonUtils.fromJson(req.getBodyContent());
        } catch (RuntimeException e) {
            resp.send(400, "Expected a JSON object");
            return;
        }
        if (!(body instanceof Map<?, ?> json)) {
            resp.send(400, "Expected a JSON object");
            return;
        }
        if ("/log".equals(rPath)) {
            simulator.getFeedController().log(json);
            resp.sendOkay();
            return;
        }
        if (rPath != null && !rPath.equals("/"))
            throw new UnregisteredPathException("No method for handling POST request on " + req.getPath());
        if (HostedMode.enabled()) {
            resp.sendError(403, "Not available in the online demo");
            return;
        }
        Map<String, Object> feed = simulator.getFeedController().put(json);
        if (feed == null) {
            resp.send(400, "Feed needs a src (a path under web/ or an http(s) URL) and a kind of file, whep, hls or mjpeg");
            return;
        }
        resp.getHeaders().add("Content-type", "application/json; charset=utf-8");
        resp.send(200, GsonUtils.toJson(feed));
    }

    @Override
    public void handleDelete(Request req, Response resp) throws IOException {
        if (HostedMode.enabled()) {
            resp.sendError(403, "Not available in the online demo");
            return;
        }
        String id = parseId(req.getPath());
        if (id != null && simulator.getFeedController().remove(id)) resp.sendOkay();
        else resp.send(404, "No such feed");
    }
}

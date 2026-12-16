package server.controller;

import server.Simulator;
import server.model.Coordinate;
import server.model.agents.Agent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

/**
 * Camera and video feeds for the sensor viewer.
 *
 * <p>A feed is a small map that the browser turns into a media item. The server never touches video bytes: it only
 * keeps the list (scenario key {@code "cameraFeeds"}, or {@code POST /feeds} at run time, for example from a drone
 * gateway or a script that starts a MediaMTX stream) and logs what the operator does with it.
 *
 * <pre>
 * { "id": "cam1",                 // unique; made up when missing
 *   "label": "Drone 1 camera",    // shown in the viewer
 *   "agent": "UAV-1",             // optional: the drone carrying the camera (position and map link)
 *   "kind": "file",               // file (mp4/webm by URL), whep (WebRTC, e.g. MediaMTX), hls, mjpeg
 *   "src": "videos/feeds/feed-1.mp4",   // URL; "${host}" is replaced by the browser's host name
 *   "detections": "videos/feeds/feed-1.detections.json",  // optional time-synced boxes (files only)
 *   "simulated": true }           // shows the "illustrative" note
 * </pre>
 */
public class FeedController extends AbstractController {

    private static final Logger LOG = Logger.getLogger(FeedController.class.getName());
    private static final Set<String> KINDS = Set.of("file", "whep", "hls", "mjpeg");
    private static final Set<String> KEYS = Set.of("id", "label", "agent", "kind", "src", "detections", "simulated", "loop");

    public FeedController(Simulator simulator) {
        super(simulator, FeedController.class.getName());
    }

    /** Replaces the feeds with the scenario's list (null or not a list clears them). */
    public synchronized void configure(Object json) {
        List<Map<String, Object>> feeds = new ArrayList<>();
        if (json instanceof List<?> list) {
            for (Object o : list) {
                if (!(o instanceof Map<?, ?> m)) continue;
                Map<String, Object> f = normalise(m, feeds.size() + 1);
                if (f != null) feeds.add(f);
            }
        }
        simulator.getState().setCameraFeeds(Collections.unmodifiableList(feeds));
    }

    /** Adds a feed, or replaces the one with the same id. @return the stored feed, or null if it was refused */
    public synchronized Map<String, Object> put(Map<?, ?> json) {
        List<Map<String, Object>> feeds = new ArrayList<>(simulator.getState().getCameraFeeds());
        Map<String, Object> f = normalise(json, feeds.size() + 1);
        if (f == null) return null;
        feeds.removeIf(x -> f.get("id").equals(x.get("id")));
        feeds.add(f);
        simulator.getState().setCameraFeeds(Collections.unmodifiableList(feeds));
        LOGGER.info(String.format("%s; FEEDADD; Camera feed added (id, agent, kind); %s; %s; %s;",
                simulator.getState().getTime(), f.get("id"), f.get("agent"), f.get("kind")));
        return f;
    }

    /** @return true if a feed with this id was removed */
    public synchronized boolean remove(String id) {
        List<Map<String, Object>> feeds = new ArrayList<>(simulator.getState().getCameraFeeds());
        boolean removed = feeds.removeIf(x -> String.valueOf(x.get("id")).equals(id));
        if (removed) {
            simulator.getState().setCameraFeeds(Collections.unmodifiableList(feeds));
            LOGGER.info(String.format("%s; FEEDDEL; Camera feed removed (id); %s;", simulator.getState().getTime(), id));
        }
        return removed;
    }

    /**
     * Logs something the operator did with a feed: a snapshot taken from it, or a decision on that snapshot.
     * The drone's position is added from the sim, so the log says where the camera was.
     */
    public void log(Map<?, ?> body) {
        String event = clean(body.get("event"), 32);
        String feed = clean(body.get("feed"), 64);
        String snapshot = clean(body.get("snapshot"), 64);
        String decision = clean(body.get("decision"), 64);
        Object vt = body.get("videoTime");
        String agentId = null;
        for (Map<String, Object> f : simulator.getState().getCameraFeeds())
            if (String.valueOf(f.get("id")).equals(feed)) agentId = (String) f.get("agent");
        String pos = "";
        if (agentId != null) {
            Agent a = simulator.getState().getAgent(agentId);
            if (a != null) {
                Coordinate c = a.getCoordinate();
                pos = c.getLatitude() + ", " + c.getLongitude();
            }
        }
        LOGGER.info(String.format("%s; FEEDEV; Camera feed event (event, feed, snapshot, decision, videoTime, agent, agentPos); %s; %s; %s; %s; %s; %s; %s;",
                simulator.getState().getTime(), event, feed, snapshot, decision, vt, agentId, pos));
    }

    private static String clean(Object o, int max) {
        if (o == null) return null;
        String s = String.valueOf(o).replaceAll("[;\\r\\n]", " ").strip();
        return s.length() > max ? s.substring(0, max) : s;
    }

    /** Keeps the known keys only, checks the kind and URL. @return null if the feed is unusable */
    static Map<String, Object> normalise(Map<?, ?> in, int n) {
        Map<String, Object> f = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : in.entrySet()) {
            String k = String.valueOf(e.getKey());
            if (KEYS.contains(k) && e.getValue() != null) f.put(k, e.getValue());
        }
        String src = f.get("src") instanceof String s ? s.strip() : null;
        if (src == null || src.isEmpty() || !safeUrl(src)) {
            LOG.warning("Camera feed ignored: missing or unsupported src " + src);
            return null;
        }
        f.put("src", src);
        if (f.get("detections") instanceof String d && !safeUrl(d.strip())) f.remove("detections");
        String kind = f.get("kind") instanceof String k ? k.toLowerCase() : guessKind(src);
        if (!KINDS.contains(kind)) {
            LOG.warning("Camera feed ignored: unknown kind " + kind);
            return null;
        }
        f.put("kind", kind);
        if (!(f.get("id") instanceof String id) || id.isBlank()) f.put("id", "feed-" + n);
        else f.put("id", clean(id, 64));
        if (f.get("agent") != null) f.put("agent", clean(f.get("agent"), 64));
        if (!(f.get("label") instanceof String)) f.put("label", f.get("agent") != null ? f.get("agent") + " camera" : "Camera " + n);
        f.put("simulated", Boolean.TRUE.equals(f.get("simulated")));
        return f;
    }

    private static String guessKind(String src) {
        String s = src.toLowerCase();
        if (s.endsWith("/whep")) return "whep";
        if (s.contains(".m3u8")) return "hls";
        if (s.contains("mjpeg") || s.contains("/stream?")) return "mjpeg";
        return "file";
    }

    /** Relative paths inside web/, or http(s) URLs. No javascript:, data: or path climbing. */
    private static boolean safeUrl(String u) {
        String l = u.toLowerCase();
        if (l.startsWith("http://") || l.startsWith("https://")) return !u.contains("\"") && !u.contains("<") && !u.contains(" ");
        if (l.contains(":") || u.startsWith("/") || u.startsWith("\\")) return false;
        for (String part : u.split("[/\\\\]")) if (part.equals("..")) return false;
        return true;
    }
}

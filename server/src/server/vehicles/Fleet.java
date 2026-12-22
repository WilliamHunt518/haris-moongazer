package server.vehicles;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What the Drones page and the signal page show and ask for. tools/vehicles/fleet.py does the work and calls in about twice a second; this
 * only passes its state to the page, and the page's requests to it.
 */
public class Fleet {

    /** The helper is taken as stopped after this long without a report. */
    static final long HELPER_GONE_MS = 5000;
    private static final int MAX_WAITING = 20;

    private Map<?, ?> state = Map.of();
    private long lastReport = Long.MIN_VALUE / 2;
    private List<Map<?, ?>> waiting = new ArrayList<>();

    /** The helper's report. Returns what the page has asked for since the last one; each request is handed over once. */
    public synchronized List<Map<?, ?>> report(Map<?, ?> state) {
        // Requests made before the helper went away are stale: someone may have changed the drones round since
        if (!running()) waiting = new ArrayList<>();
        this.state = state;
        lastReport = now();
        List<Map<?, ?>> out = waiting;
        waiting = new ArrayList<>();
        return out;
    }

    /** A request from the page. False if there is no helper to carry it out. */
    public synchronized boolean ask(Map<?, ?> action) {
        if (!running() || waiting.size() >= MAX_WAITING) return false;
        waiting.add(action);
        return true;
    }

    public synchronized Map<String, Object> view() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("running", running());
        Map<Object, Object> shown = new LinkedHashMap<>(running() ? state : Map.of());
        shown.remove("range");
        m.put("state", shown);
        return m;
    }

    /**
     * What the signal page shows: how each radio is doing, and the range walk. A walk has a sample for every second, so
     * the page says which walk it has and how many samples of it, and gets only the ones after those.
     */
    public synchronized Map<String, Object> range(String walkId, int have) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("running", running());
        if (!running() || !(state.get("range") instanceof Map<?, ?> range)) return m;
        range.forEach((k, v) -> m.put(String.valueOf(k), v));
        if (range.get("walk") instanceof Map<?, ?> walk && walk.get("samples") instanceof List<?> samples) {
            boolean same = walk.get("id") instanceof Number n && String.valueOf(n.longValue()).equals(walkId);
            int from = same ? Math.max(0, Math.min(have, samples.size())) : 0;
            Map<Object, Object> part = new LinkedHashMap<>(walk);
            part.put("from", from);
            part.put("samples", samples.subList(from, samples.size()));
            m.put("walk", part);
        }
        return m;
    }

    private boolean running() {
        return now() - lastReport < HELPER_GONE_MS;
    }

    long now() {
        return System.nanoTime() / 1_000_000;
    }
}

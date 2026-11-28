package server.strattac.duo;

import server.strattac.duo.DuoModel.Drone;
import server.strattac.duo.DuoModel.Mission;
import server.strattac.duo.DuoModel.Request;
import server.strattac.duo.DuoModel.Task;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A plain scripted pair of players for tests: sends each mission what its biggest task needs, plans greedily. */
final class Scripted {
    private Scripted() {}

    static Map<String, Object> act(DuoEngine e, String role, Object... kv) {
        Map<String, Object> a = DuoEngine.map(kv);
        a.put("role", role);
        return e.dispatch(a);
    }

    static void strategic(DuoEngine e) {
        for (Mission m : e.missions()) {
            if (!"waiting".equals(m.status)) continue;
            Map<String, Integer> want = DuoRules.zero();
            for (Task t : m.tasks) for (Map.Entry<String, Integer> n : t.need.entrySet()) want.merge(n.getKey(), n.getValue(), Math::max);
            Map<String, Integer> hub = hubCounts(e);
            boolean enough = true;
            for (String type : DuoRules.TYPES) if (hub.get(type) < want.get(type)) enough = false;
            if (enough) act(e, DuoRules.STRATEGIC, "type", "DUO_DISPATCH", "missionId", m.id, "counts", want);
        }
        for (Request r : e.requests()) {
            if (!"open".equals(r.status)) continue;
            List<String> ids = new ArrayList<>();
            for (Drone d : e.drones().values())
                if (d.type.equals(r.type) && DuoRules.STRATEGIC.equals(d.owner) && ids.size() < r.count - r.sent) ids.add(d.id);
            if (!ids.isEmpty()) act(e, DuoRules.STRATEGIC, "type", "DUO_DISPATCH", "missionId", r.missionId, "droneIds", ids, "requestId", r.id);
        }
    }

    static Map<String, Integer> hubCounts(DuoEngine e) {
        Map<String, Integer> hub = DuoRules.zero();
        for (Drone d : e.drones().values()) if ("hub".equals(d.state)) hub.merge(d.type, 1, Integer::sum);
        return hub;
    }

    private static final Map<String, String> LAST = new java.util.HashMap<>();

    static void tactical(DuoEngine e) {
        for (Mission m : e.missions()) {
            if (!"active".equals(m.status)) continue;
            List<Drone> team = new ArrayList<>();
            for (Drone d : e.drones().values()) if (m.id.equals(d.missionId) && DuoRules.TACTICAL.equals(d.owner)) team.add(d);
            if (team.isEmpty()) continue;
            boolean planned = false;
            StringBuilder sig = new StringBuilder();
            for (Drone d : team) { if (!d.chain.isEmpty()) planned = true; sig.append(d.id).append(','); }
            for (Task t : m.tasks) if ("pending".equals(t.status)) sig.append(t.id).append(';');
            if (planned && (m.planProblems.isEmpty() || sig.toString().equals(LAST.get(m.id)))) continue;
            LAST.put(m.id, sig.toString());
            Map<String, List<String>> chains = new LinkedHashMap<>();
            Map<String, Double> load = new LinkedHashMap<>();
            for (Drone d : team) {
                chains.put(d.id, new ArrayList<>());
                load.put(d.id, 0.0);
                if ("working".equals(d.state)) { chains.get(d.id).add(d.taskId); load.put(d.id, 30.0); }
            }
            Map<String, Integer> shortfall = DuoRules.zero();
            for (Task t : m.tasks) {
                if (!"pending".equals(t.status)) continue;
                List<String> pick = new ArrayList<>();
                boolean ok = true;
                for (Map.Entry<String, Integer> n : t.need.entrySet()) {
                    List<Drone> of = new ArrayList<>();
                    for (Drone d : team) if (d.type.equals(n.getKey())) of.add(d);
                    of.sort((a, b) -> Double.compare(load.get(a.id), load.get(b.id)));
                    if (of.size() < n.getValue()) { ok = false; shortfall.merge(n.getKey(), n.getValue() - of.size(), Math::max); continue; }
                    for (int i = 0; i < n.getValue(); i++) pick.add(of.get(i).id);
                }
                if (!ok) continue;
                for (String id : pick) { chains.get(id).add(t.id); load.merge(id, t.workTime, Double::sum); }
            }
            act(e, DuoRules.TACTICAL, "type", "DUO_PLAN", "missionId", m.id, "chains", chains);
            for (Map.Entry<String, Integer> s : shortfall.entrySet()) {
                if (s.getValue() == 0) continue;
                boolean asked = false;
                for (Request r : e.requests()) if (r.missionId.equals(m.id) && r.type.equals(s.getKey()) && "open".equals(r.status)) asked = true;
                if (!asked) act(e, DuoRules.TACTICAL, "type", "DUO_REQUEST", "missionId", m.id, "droneType", s.getKey(), "count", s.getValue());
            }
        }
    }

    /** Plays a whole game, both players acting once a second. */
    static DuoEngine play(long seed, DuoRules rules) {
        DuoEngine e = new DuoEngine(rules, seed, null);
        LAST.clear();
        e.start();
        while (!"ended".equals(e.phase())) {
            e.step(1.0);
            strategic(e);
            tactical(e);
        }
        return e;
    }
}

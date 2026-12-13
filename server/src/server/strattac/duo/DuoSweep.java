package server.strattac.duo;

import server.strattac.duo.DuoModel.Drone;
import server.strattac.duo.DuoModel.Mission;
import server.strattac.duo.DuoModel.Task;

import java.util.*;

/** Feasibility sweeps (scratch): AI play-style headroom, and an idealised broker meta-agent. */
public final class DuoSweep {
    static final Map<String, Object> RULES = new LinkedHashMap<>();
    static final class Cfg {
        String name; DuoAI.Style s = new DuoAI.Style(), t = new DuoAI.Style();
        double ps = 1, pt = 1; double brokerCompliance = 0, brokerDelay = 5;
        Cfg(String n) { name = n; }
    }
    static final class Out { double score, tasks, stranded, wait, released; }

    public static void main(String[] a) {
        int games = a.length > 0 ? Integer.parseInt(a[0]) : 200;
        String which = a.length > 1 ? a[1] : "style";
        for (int i = 2; i < a.length; i++) RULES.put(a[i].substring(0, a[i].indexOf('=')), Double.parseDouble(a[i].substring(a[i].indexOf('=') + 1)));
        List<Cfg> cfgs = new ArrayList<>();
        cfgs.add(new Cfg("standard"));
        if (which.equals("style")) {
            Cfg c;
            c = new Cfg("strat: parallel (aggressive)"); c.s.parallel = true; cfgs.add(c);
            c = new Cfg("strat: +1 spare"); c.s.extraSpares = 1; cfgs.add(c);
            c = new Cfg("strat: +2 spares"); c.s.extraSpares = 2; cfgs.add(c);
            c = new Cfg("strat: spare on small too"); c.s.spareOnSmall = true; cfgs.add(c);
            c = new Cfg("strat: aggressive +1 spare"); c.s.parallel = true; c.s.extraSpares = 1; cfgs.add(c);
            c = new Cfg("tac: keep 0 spares"); c.t.keepSpares = 0; cfgs.add(c);
            c = new Cfg("tac: keep 2 spares"); c.t.keepSpares = 2; cfgs.add(c);
            c = new Cfg("tac: hoard (never release)"); c.t.keepSpares = 99; c.t.honourAsks = false; cfgs.add(c);
            c = new Cfg("tac: ignore asks"); c.t.honourAsks = false; cfgs.add(c);
            c = new Cfg("strat slow x1.5"); c.ps = 1.5; cfgs.add(c);
            c = new Cfg("strat fast x0.6"); c.ps = 0.6; cfgs.add(c);
            c = new Cfg("tac slow x1.5"); c.pt = 1.5; cfgs.add(c);
            c = new Cfg("tac fast x0.6"); c.pt = 0.6; cfgs.add(c);
        } else if (which.equals("keep")) {
            Cfg c;
            c = new Cfg("tac: keep 0 spares"); c.t.keepSpares = 0; cfgs.add(c);
            c = new Cfg("tac: keep 2 spares"); c.t.keepSpares = 2; cfgs.add(c);
        } else {
            for (double comp : new double[]{0.5, 0.8, 1.0}) {
                Cfg c = new Cfg("broker, " + (int) (comp * 100) + "% followed, 5 s"); c.brokerCompliance = comp; cfgs.add(c);
            }
            Cfg h = new Cfg("hoarder (keep 2, ignore asks)"); h.t.keepSpares = 2; h.t.honourAsks = false; cfgs.add(h);
            for (double comp : new double[]{0.5, 1.0}) {
                Cfg c = new Cfg("hoarder + broker " + (int) (comp * 100) + "%"); c.t.keepSpares = 2; c.t.honourAsks = false; c.brokerCompliance = comp; cfgs.add(c);
            }
        }
        Map<String, Integer> fleet = null;
        double[] base = null;
        System.out.printf("%-36s %7s %16s %7s %9s %8s %8s%n", "config", "score", "change [95% CI]", "tasks%", "stranded", "wait s", "released");
        for (Cfg c : cfgs) {
            double[] sc = new double[games]; double tasks = 0, str = 0, wait = 0, rel = 0;
            for (int g = 0; g < games; g++) {
                Out o = play(g + 1, c);
                sc[g] = o.score; tasks += o.tasks; str += o.stranded; wait += o.wait; rel += o.released;
            }
            if (base == null) base = sc;
            double m = mean(sc), diff[] = new double[games];
            for (int g = 0; g < games; g++) diff[g] = sc[g] - base[g];
            double md = mean(diff), se = sd(diff) / Math.sqrt(games);
            System.out.printf("%-36s %7.0f %+5.0f [%+4.0f,%+4.0f] %6.0f%% %9.0f %8.1f %8.1f%n", c.name, m, md, md - 1.96 * se, md + 1.96 * se, 100 * tasks / games, str / games, wait / games, rel / games);
        }
        System.out.printf("(%d games per row, same seeds; score SD across games for standard = %.0f; stranded = drone-seconds/game)%n", games, sd(base));
    }

    static double mean(double[] x) { double s = 0; for (double v : x) s += v; return s / x.length; }
    static double sd(double[] x) { double m = mean(x), s = 0; for (double v : x) s += (v - m) * (v - m); return Math.sqrt(s / (x.length - 1)); }

    static Out play(long seed, Cfg c) {
        DuoEngine e = new DuoEngine(DuoRules.from(RULES), seed, null);
        DuoAI.Strategic s = new DuoAI.Strategic(seed, DuoAI.Strategic.PACE * c.ps); s.style = c.s;
        DuoAI.Tactical t = new DuoAI.Tactical(seed, DuoAI.Tactical.PACE * c.pt); t.style = c.t;
        Random rng = new Random(seed * 7919);
        Map<String, Double> releaseAt = new HashMap<>();
        Set<String> decided = new HashSet<>();
        Out o = new Out();
        e.start();
        while (!"ended".equals(e.phase())) {
            e.step(DuoEngine.TICK);
            if (!"playing".equals(e.phase())) break;
            s.act(e, DuoRules.STRATEGIC);
            t.act(e, DuoRules.TACTICAL);
            double now = e.time();
            // Types a waiting (arrived, not dispatched) mission uses that the hub has none of
            Map<String, Integer> hub = DuoAI.Strategic.hub(e);
            Set<String> short_ = new HashSet<>();
            for (Mission m : e.missions()) if ("waiting".equals(m.status)) for (String ty : m.types) if (hub.get(ty) < 1) short_.add(ty);
            List<String> stranded = new ArrayList<>();
            for (Drone d : e.drones().values()) {
                if (!"idle".equals(d.state) || !DuoRules.TACTICAL.equals(d.owner) || !short_.contains(d.type) || d.missionId == null) continue;
                Mission m = null; for (Mission x : e.missions()) if (x.id.equals(d.missionId)) m = x;
                boolean needed = false;
                if (m != null) for (Task tk : m.tasks) if ("pending".equals(tk.status) && tk.need.getOrDefault(d.type, 0) > 0) needed = true;
                if (!needed) stranded.add(d.id);
            }
            o.stranded += stranded.size() * DuoEngine.TICK;
            if (c.brokerCompliance > 0) {
                for (String id : stranded) if (decided.add(id + "@" + e.drones().get(id).missionId) && rng.nextDouble() < c.brokerCompliance) releaseAt.put(id, now + c.brokerDelay);
                for (Iterator<Map.Entry<String, Double>> it = releaseAt.entrySet().iterator(); it.hasNext(); ) {
                    Map.Entry<String, Double> en = it.next();
                    if (now < en.getValue()) continue;
                    it.remove();
                    Drone d = e.drones().get(en.getKey());
                    if (d != null && DuoRules.TACTICAL.equals(d.owner) && "idle".equals(d.state)) {
                        Map<String, Object> r = e.dispatch(DuoEngine.map("type", "DUO_RELEASE", "role", DuoRules.TACTICAL, "droneIds", List.of(d.id)));
                        if (Boolean.TRUE.equals(r.get("ok"))) o.released++;
                    }
                }
            }
        }
        int n = 0, done = 0, w = 0;
        for (Mission m : e.missions()) {
            for (Task tk : m.tasks) { n++; if ("completed".equals(tk.status)) done++; }
            if (m.dispatchTime != null) { o.wait += m.dispatchTime - m.arrivalTime; w++; }
        }
        o.wait /= Math.max(1, w);
        o.tasks = (double) done / n;
        o.score = ((Number) e.summary().get("score")).doubleValue();
        return o;
    }
}

package server.strattac.duo;

import server.strattac.duo.DuoModel.Mission;
import server.strattac.duo.DuoModel.Request;
import server.strattac.duo.DuoModel.Task;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Plays many AI-with-AI games headless and prints the balance numbers the game is tuned on.
 * Run: ./gradlew -q duoBalance [-Pgames=500] [-Pset="pDiscoverUncover=0.5 meanGap=30"]
 */
public final class DuoBalance {
    private DuoBalance() {}

    public static void main(String[] args) {
        int games = 300;
        Map<String, Object> overrides = new java.util.LinkedHashMap<>();
        for (String a : args) {
            if (a.startsWith("games=")) games = Integer.parseInt(a.substring(6));
            else if (a.contains("=")) overrides.put(a.substring(0, a.indexOf('=')), Double.parseDouble(a.substring(a.indexOf('=') + 1)));
        }
        Result r = run(games, overrides);
        System.out.println(r);
    }

    public static final class Result {
        public int games, missions, discoveredMissions, discoveredNeedMissing, discoveries, discoveredOnTime;
        public int tasks, tasksDone, earlyTasks, earlyDone, missionsDone, requests, requestsAnswered;
        public double responseSum, scoreSum;
        public List<Long> scores = new ArrayList<>();

        public double discoveryShare() { return (double) discoveredMissions / missions; }
        public double completion() { return (double) tasksDone / tasks; }

        @Override public String toString() {
            Collections.sort(scores);
            return String.format(
                    "games %d | missions/game %.1f | missions with a discovered task %.0f%% (need missing type %.0f%%, done within the bonus window %.0f%%)%n" +
                    "tasks done %.0f%% (of missions arriving 90 s or more before the end %.0f%%) | missions done %.0f%% | requests/game %.1f, answered %.0f%%, mean response %.1f s%n" +
                    "score mean %.0f, p10 %d, median %d, p90 %d",
                    games, (double) missions / games, 100 * discoveryShare(), 100.0 * discoveredNeedMissing / Math.max(1, discoveries),
                    100.0 * discoveredOnTime / Math.max(1, discoveries), 100 * completion(), 100.0 * earlyDone / Math.max(1, earlyTasks), 100.0 * missionsDone / missions,
                    (double) requests / games, 100.0 * requestsAnswered / Math.max(1, requests), responseSum / Math.max(1, requestsAnswered),
                    scoreSum / games, scores.get(scores.size() / 10), scores.get(scores.size() / 2), scores.get(scores.size() * 9 / 10));
        }
    }

    public static Result run(int games, Map<String, Object> overrides) {
        Result r = new Result();
        for (long seed = 1; seed <= games; seed++) {
            DuoEngine e = playAi(seed, DuoRules.from(overrides));
            r.games++;
            for (Mission m : e.missions()) {
                r.missions++;
                if ("completed".equals(m.status)) r.missionsDone++;
                boolean found = false;
                for (Task t : m.tasks) {
                    r.tasks++;
                    if ("completed".equals(t.status)) r.tasksDone++;
                    if (m.arrivalTime <= e.rules.duration - 90) { r.earlyTasks++; if ("completed".equals(t.status)) r.earlyDone++; }
                    if (t.discovered) {
                        found = true;
                        r.discoveries++;
                        if (t.need.getOrDefault(m.missingType, 0) > 0) r.discoveredNeedMissing++;
                        if (t.completionTime != null && t.completionTime - t.discoveredAt <= e.rules.discoveredBonusWindow) r.discoveredOnTime++;
                    }
                }
                if (found) r.discoveredMissions++;
            }
            for (Request q : e.requests()) {
                r.requests++;
                if (q.answeredAt != null) { r.requestsAnswered++; r.responseSum += q.answeredAt - q.createdAt; }
            }
            Object score = e.summary().get("score");
            long sc = ((Number) score).longValue();
            r.scores.add(sc);
            r.scoreSum += sc;
        }
        return r;
    }

    /** One AI-with-AI game, both agents acting every tick as they do in a room. */
    public static DuoEngine playAi(long seed, DuoRules rules) {
        DuoEngine e = new DuoEngine(rules, seed, null);
        DuoAI.Strategic s = new DuoAI.Strategic(seed);
        DuoAI.Tactical t = new DuoAI.Tactical(seed);
        e.start();
        while (!"ended".equals(e.phase())) {
            e.step(DuoEngine.TICK);
            if (!"playing".equals(e.phase())) break;
            s.act(e, DuoRules.STRATEGIC);
            t.act(e, DuoRules.TACTICAL);
        }
        return e;
    }
}

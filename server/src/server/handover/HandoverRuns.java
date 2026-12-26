package server.handover;

import server.handover.HandoverEngine.Area;
import server.handover.HandoverEngine.Drone;
import tool.GsonUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.IntStream;

/**
 * Whole missions without a server or a person, to compare how the agents keep up with a plan (docs/handover.md).
 *
 * A scripted operator has one of the patterns of {@link Intent}. It takes a sector at the start, orders four
 * searches, and hands the sector back at once. It picks as {@link Intent} takes people to, but more sharply (SHARP 8, not
 * 5), so some of its picks stray from its pattern. Then the agent is on its own, and is scored on what the operator
 * would have done:
 *
 *   orders kept   of the four areas of the sector that are gone to first after the handback, the share that the
 *                 operator ordered. Picking at random gets 4 of 12, so 33%
 *   carried on    of the first two areas after that which the operator had not ordered, the share that are among the two
 *                 that the operator would have gone to next. Picking at random gets 2 of the 8 left, so 25%
 *   questions     how many times it asked how to go on. The scripted operator answers truly when its pattern is offered
 *
 * The patterns planted are ones that the agent knows of, apart from "none", so this shows that the machinery works. It
 * says nothing about how well it reads people.
 *
 * Run: ./gradlew -q handoverRuns [-Pruns=40]
 */
public final class HandoverRuns {
    private HandoverRuns() {}

    public record Result(double kept, double carried, int questions) {}

    /** @param how resume, orders, infer, or told: infer, with the pattern said at the handback */
    public static Result run(Object scenario, Ground ground, String pattern, String how, long seed) {
        Random random = new Random(seed * 31 + pattern.hashCode());
        Map<?, ?> block = (Map<?, ?>) ((Map<?, ?>) scenario).get("handover");
        Map<Object, Object> config = new LinkedHashMap<>(block);
        config.put("keepUp", "told".equals(how) ? "infer" : how);
        config.put("hidden", List.of());                         // pictures would only get in the way here
        config.put("clue", List.of(random.nextDouble() * 1200 - 500, random.nextDouble() * 1200 - 700));
        HandoverEngine e = new HandoverEngine(config, ground, List.of("1", "2", "3", "4", "5", "6"));
        for (Area a : e.areas()) a.prior *= 0.5 + random.nextDouble();
        String sector = seed % 2 == 0 ? "north" : "south";
        e.take(sector, null);
        List<Drone> mine = e.drones().stream().filter(d -> d.sector.equals(sector)).skip(1).toList();
        Area previous = null;
        List<Area> open = new ArrayList<>(e.areas().stream().filter(a -> a.sector.equals(sector)).toList());
        for (int i = 0; i < 4; i++) {
            Area a = pick(pattern, open, previous, e, random);
            e.search(mine.get(i % 2).id, a.id, i > 1);
            open.remove(a);
            previous = a;
        }
        // What it would have gone on with
        List<Area> next = new ArrayList<>(), left = new ArrayList<>(open);
        for (int i = 0; i < 2; i++) {
            Area a = "none".equals(pattern) ? left.get(random.nextInt(left.size())) : Intent.next(pattern, left, previous, e);
            next.add(a);
            left.remove(a);
            previous = a;
        }
        List<Area> orders = e.seatOf(sector).plan.orders.stream().filter(o -> o.area != null).map(o -> o.area).toList();
        int questions = 0;
        e.back(sector, "told".equals(how) && !"none".equals(pattern) ? pattern : null, null);
        for (int t = 0; t < 900; t++) {
            step(e, 1);
            questions += answer(e, pattern);
        }
        List<Area> after = e.begun().stream().filter(a -> a.sector.equals(sector)).toList();
        double kept = after.stream().limit(4).filter(orders::contains).count() / 4.0;
        double carried = after.stream().filter(a -> !orders.contains(a)).limit(2).filter(next::contains).count() / 2.0;
        return new Result(kept, carried, questions);
    }

    private static Area pick(String pattern, List<Area> open, Area previous, HandoverEngine e, Random random) {
        double[] w = new double[open.size()];
        double sum = 0;
        for (int i = 0; i < w.length; i++) sum += w[i] = "none".equals(pattern) || "neighbour".equals(pattern) && previous == null ? 1 : Math.exp(8 * e.value(pattern, open.get(i), previous));
        double r = random.nextDouble() * sum;
        for (int i = 0; i < w.length; i++) if ((r -= w[i]) <= 0) return open.get(i);
        return open.get(open.size() - 1);
    }

    private static void step(HandoverEngine e, double seconds) {
        for (double t = 0; t < seconds; t += 0.5) e.step(0.5);
    }

    /** @return how many questions about the way to go on were answered */
    private static int answer(HandoverEngine e, String pattern) {
        int asked = 0;
        for (Object o : (List<?>) (e.openCalls() == 0 ? List.of() : e.state().get("calls"))) {
            Map<?, ?> c = (Map<?, ?>) o;
            List<?> options = (List<?>) c.get("options");
            int answer = 0;
            if ("doubt".equals(c.get("kind"))) {
                asked++;
                answer = options.size() - 1;
                for (int i = 0; i < options.size(); i++) if (Intent.PATTERNS.get(pattern).equalsIgnoreCase(String.valueOf(((Map<?, ?>) options.get(i)).get("label")))) answer = i;
            }
            e.answer((Integer) c.get("id"), answer);
        }
        return asked;
    }

    public static void main(String[] args) throws Exception {
        int runs = args.length > 0 ? Integer.parseInt(args[0]) : 40;
        GsonUtils.create();
        Object scenario = GsonUtils.fromJson(GsonUtils.readFile("web/scenarios/Handover_StridingEdge.json"));
        Ground ground = Ground.read(GsonUtils.fromJson(GsonUtils.readFile("web/terrain/Helvellyn.heights.json")));
        HandoverEngine about = new HandoverEngine((Map<?, ?>) ((Map<?, ?>) scenario).get("handover"), ground, List.of("1", "2", "3", "4", "5", "6"));
        System.out.println("Areas that need a relay: " + about.areas().stream().filter(a -> a.shadow).map(a -> a.id).toList());
        System.out.printf("%d runs for each cell: orders kept / carried on / questions a run%n%-46s%22s%22s%22s%22s%n", runs, "The operator goes by", "resume", "orders", "infer", "told");
        Map<String, double[]> known = new LinkedHashMap<>();         // sums over the patterns apart from "none"
        for (String pattern : Intent.PATTERNS.keySet()) {
            StringBuilder line = new StringBuilder(String.format("%-46s", Intent.PATTERNS.get(pattern)));
            for (String how : List.of("resume", "orders", "infer", "told")) {
                List<Result> all = IntStream.range(0, runs).parallel().mapToObj(i -> run(scenario, ground, pattern, how, i)).toList();
                line.append(String.format("%22s", String.format("%.0f%% / %.0f%% / %.2f", 100 * all.stream().mapToDouble(Result::kept).average().orElse(0),
                        100 * all.stream().mapToDouble(Result::carried).average().orElse(0), all.stream().mapToInt(Result::questions).average().orElse(0))));
                double[] sum = known.computeIfAbsent(how, h -> new double[2]);
                if (!"none".equals(pattern)) for (Result r : all) {
                    sum[0] += r.kept;
                    sum[1] += r.carried;
                }
            }
            System.out.println(line);
        }
        int n = runs * (Intent.PATTERNS.size() - 1);
        StringBuilder mean = new StringBuilder(String.format("%-46s", "mean of the patterns, without the last"));
        known.forEach((how, sum) -> mean.append(String.format("%22s", String.format("%.0f%% / %.0f%%", 100 * sum[0] / n, 100 * sum[1] / n))));
        System.out.println(mean);
    }
}

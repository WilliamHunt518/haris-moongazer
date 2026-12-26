package server.handover;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What the operator seems to be going by when they pick the next area to search.
 *
 * Each pattern gives every area a value from 0 to 1. The operator is taken to pick areas of a high value more often:
 * the chance of picking an area is in proportion to exp(SHARP x value), among the areas that were still open at that
 * moment. After each pick the belief in every pattern is multiplied by that chance (Bayes' rule). "none" is the pattern
 * of somebody who follows none of the others: each open area is as likely as the next.
 *
 * It keeps up with one plan, from taking the seat to the end of that plan. It learns nothing about the operator.
 */
public final class Intent {
    public static final double SHARP = 5;
    /** How sure it has to be before it carries a pattern on without having been told. */
    public static final double SURE = 0.5;

    public static final Map<String, String> PATTERNS = new LinkedHashMap<>();
    static {
        PATTERNS.put("likely", "the likeliest areas first");
        PATTERNS.put("edge", "along the foot of the ridge");
        PATTERNS.put("low", "from the low ground up");
        PATTERNS.put("high", "from the tops down");
        PATTERNS.put("clue", "outwards from the last clue");
        PATTERNS.put("neighbour", "from each area to the one next to it");
        PATTERNS.put("none", "no pattern I can see");
    }

    /** What the values of the areas are worked out from. */
    public interface World {
        double value(String pattern, HandoverEngine.Area area, HandoverEngine.Area previous);
    }

    private final Map<String, Double> belief = new LinkedHashMap<>();
    private HandoverEngine.Area previous;
    private String told;
    private int picks;

    public Intent() {
        for (String p : PATTERNS.keySet()) belief.put(p, 1.0 / PATTERNS.size());
    }

    /** The operator picked an area while the others in {@code open} (which holds the picked one too) could have been picked. */
    public void picked(HandoverEngine.Area area, Collection<HandoverEngine.Area> open, World world) {
        double all = 0;
        for (Map.Entry<String, Double> b : belief.entrySet()) {
            double chance;
            if ("none".equals(b.getKey()) || "neighbour".equals(b.getKey()) && previous == null) {
                chance = 1.0 / open.size();
            } else {
                double sum = 0;
                for (HandoverEngine.Area a : open) sum += Math.exp(SHARP * world.value(b.getKey(), a, previous));
                chance = Math.exp(SHARP * world.value(b.getKey(), area, previous)) / sum;
            }
            b.setValue(b.getValue() * chance);
            all += b.getValue();
        }
        for (Map.Entry<String, Double> b : belief.entrySet()) b.setValue(b.getValue() / all);
        previous = area;
        picks++;
    }

    /** The operator said which pattern it is; that settles it. */
    public void tell(String pattern) {
        if (PATTERNS.containsKey(pattern)) told = pattern;
    }

    public boolean isTold() {
        return told != null;
    }

    public int picks() {
        return picks;
    }

    /** The pattern believed in most, or the one that was told. */
    public String best() {
        if (told != null) return told;
        String best = "none";
        for (String p : belief.keySet()) if (belief.get(p) > belief.get(best)) best = p;
        return best;
    }

    public double sure() {
        return told != null ? 1 : belief.get(best());
    }

    /** Whether it can be carried on: told, or believed in enough after two picks or more. */
    public boolean usable() {
        return !"none".equals(best()) && (told != null || picks > 1 && sure() >= SURE);
    }

    /** The two most believed patterns, the best first, without "none". */
    public List<String> candidates() {
        List<String> all = new ArrayList<>(PATTERNS.keySet());
        all.remove("none");
        all.sort((a, b) -> Double.compare(belief.get(b), belief.get(a)));
        return all.subList(0, 2);
    }

    public Map<String, Double> belief() {
        return new LinkedHashMap<>(belief);
    }

    public HandoverEngine.Area previous() {
        return previous;
    }

    /** The open area that the pattern would take next. */
    public static HandoverEngine.Area next(String pattern, Collection<HandoverEngine.Area> open, HandoverEngine.Area previous, World world) {
        HandoverEngine.Area best = null;
        double most = -1;
        for (HandoverEngine.Area a : open) {
            double v = "neighbour".equals(pattern) && previous == null ? 0 : world.value(pattern, a, previous);
            if (v > most) {
                most = v;
                best = a;
            }
        }
        return best;
    }
}

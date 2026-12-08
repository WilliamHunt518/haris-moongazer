package server.strattac.duo;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

/**
 * The anonymous results of finished duo games, and the comparison each player sees at the end: their team's score
 * against every other counted game (percentile, histogram, top ten under generated team names).
 *
 * <p>Results are one JSON object per line in a file that survives restarts, so the comparison does too:
 * {@code {"type":"game", ...}} when a game ends and {@code {"type":"answers", ...}} for each player's end questions.
 * Nothing identifies a person: no IP address, browser, account or time of day, only the date.
 *
 * <p>A game counts for the comparison when a human seat took part (it sent at least one game action).
 */
public class DuoResults {

    /** What the comparison needs from each counted game. */
    public record Game(String room, String name, long score, String strategic, String tactical) {}

    private static final Gson GSON = new GsonBuilder().serializeNulls().create();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String[] ADJ = {"Amber", "Brisk", "Bright", "Calm", "Clever", "Cobalt", "Copper", "Crimson", "Daring",
            "Deft", "Eager", "Emerald", "Fearless", "Golden", "Hardy", "Keen", "Lively", "Lucky", "Mighty", "Nimble", "Plucky",
            "Quick", "Rapid", "Ready", "Silver", "Steady", "Swift", "Tidy", "Valiant", "Vivid", "Watchful", "Wily"};
    private static final String[] ANIMAL = {"Badger", "Buzzard", "Curlew", "Dipper", "Falcon", "Fox", "Gannet", "Hare", "Heron",
            "Kestrel", "Kite", "Lapwing", "Marten", "Merlin", "Osprey", "Otter", "Owl", "Plover", "Puffin", "Raven", "Robin",
            "Shrew", "Skylark", "Stoat", "Swift", "Tern", "Vole", "Wagtail", "Weasel", "Wren"};
    static final int HIST_BINS = 12;
    static final int TOP = 10;

    private final Path file;
    private final Logger logger;
    private final List<Game> games = new ArrayList<>();

    /** @param file the results file, or null to keep results in memory only */
    public DuoResults(Path file, Logger logger) {
        this.file = file;
        this.logger = logger;
        load();
    }

    public static String teamName() {
        return ADJ[RANDOM.nextInt(ADJ.length)] + " " + ANIMAL[RANDOM.nextInt(ANIMAL.length)];
    }

    public synchronized int counted() { return games.size(); }

    private void load() {
        if (file == null || !Files.exists(file)) return;
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (line.isBlank()) continue;
                try {
                    JsonObject o = new JsonParser().parse(line).getAsJsonObject();
                    if (!"game".equals(str(o, "type")) || !o.has("counted") || !o.get("counted").getAsBoolean()) continue;
                    JsonObject seats = o.getAsJsonObject("seats");
                    games.add(new Game(str(o, "room"), str(o, "name"), o.get("score").getAsLong(),
                            seats == null ? null : str(seats, "strategic"), seats == null ? null : str(seats, "tactical")));
                } catch (RuntimeException e) {
                    // a damaged line is skipped, not fatal
                }
            }
        } catch (IOException e) {
            logger.warning("Could not read duo results: " + e);
        }
    }

    private static String str(JsonObject o, String k) {
        return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : null;
    }

    /** Records a finished game. Returns whether it counts for the comparison. */
    public synchronized boolean recordGame(String room, String name, long seed, Map<String, Object> summary,
                                           Map<String, String> seatKinds, Map<String, Integer> actions, Map<String, Object> planCompare) {
        boolean counted = false;
        for (Map.Entry<String, String> s : seatKinds.entrySet())
            if ("human".equals(s.getValue()) && actions.getOrDefault(s.getKey(), 0) > 0) counted = true;
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("type", "game");
        e.put("date", LocalDate.now(ZoneOffset.UTC).toString());
        e.put("room", room);
        e.put("name", name);
        e.put("seed", seed);
        e.put("seats", seatKinds);
        e.put("actions", actions);
        e.put("counted", counted);
        e.put("score", summary.get("score"));
        e.put("summary", summary);
        e.put("planCompare", planCompare);
        append(e);
        if (counted) {
            long score = ((Number) summary.get("score")).longValue();
            games.add(new Game(room, name, score, seatKinds.get(DuoRules.STRATEGIC), seatKinds.get(DuoRules.TACTICAL)));
        }
        return counted;
    }

    /** Keeps a chat-partner game's conversation for analysis: what the player wrote and what the partner said. */
    public synchronized void recordChat(String room, String partnerRole, String model, List<DuoChat.Line> lines) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (DuoChat.Line l : lines) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("t", l.t());
            x.put("who", l.who());
            x.put("text", l.text());
            out.add(x);
        }
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("type", "chat");
        e.put("date", LocalDate.now(ZoneOffset.UTC).toString());
        e.put("room", room);
        e.put("partnerRole", partnerRole);
        e.put("model", model);
        e.put("lines", out);
        append(e);
    }

    /** Records one player's end-of-game answers (each 1 to 7), with the role and what their partner was. */
    public synchronized void recordAnswers(String room, String role, String partnerKind, Map<String, Integer> answers) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("type", "answers");
        e.put("date", LocalDate.now(ZoneOffset.UTC).toString());
        e.put("room", room);
        e.put("role", role);
        e.put("partner", partnerKind);
        e.putAll(answers);
        append(e);
    }

    /**
     * The comparison a player sees: their score's percentile among counted games (other games scoring lower, ties
     * counting half), a histogram, and the top ten with this game marked.
     */
    public synchronized Map<String, Object> compare(String room, long score) {
        List<Long> others = new ArrayList<>();
        for (Game g : games) if (!g.room().equals(room)) others.add(g.score());
        double below = 0;
        for (long o : others) below += o < score ? 1 : o == score ? 0.5 : 0;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("score", score);
        out.put("games", others.size());
        out.put("percentile", others.isEmpty() ? null : (int) Math.round(100 * below / others.size()));

        long lo = score, hi = score;
        for (long o : others) { lo = Math.min(lo, o); hi = Math.max(hi, o); }
        double width = Math.max(1, Math.ceil((hi - lo + 1) / (double) HIST_BINS));
        long start = (long) (Math.floor(lo / width) * width);
        int[] counts = new int[HIST_BINS];
        for (long o : others) counts[Math.min(HIST_BINS - 1, (int) ((o - start) / width))]++;
        out.put("histogram", Map.of("start", start, "width", (long) width, "counts", counts,
                "you", Math.min(HIST_BINS - 1, (int) ((score - start) / width))));

        List<Game> sorted = new ArrayList<>(games);
        sorted.sort(Comparator.comparingLong(Game::score).reversed().thenComparing(Game::room));
        List<Map<String, Object>> top = new ArrayList<>();
        int rank = 0;
        Integer yourRank = null;
        for (Game g : sorted) {
            rank++;
            if (g.room().equals(room)) yourRank = rank;
            if (top.size() < TOP)
                top.add(DuoEngine.map("rank", rank, "name", g.name(), "score", g.score(), "you", g.room().equals(room),
                        "partner", "ai".equals(g.strategic()) || "ai".equals(g.tactical()) ? "with the AI" : "two players"));
        }
        out.put("top", top);
        out.put("rank", yourRank);
        return out;
    }

    private void append(Map<String, Object> e) {
        if (file == null) return;
        try {
            if (file.getParent() != null) Files.createDirectories(file.getParent());
            try (BufferedWriter w = Files.newBufferedWriter(file, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
                w.write(GSON.toJson(e));
                w.newLine();
            }
        } catch (IOException ex) {
            logger.warning("Could not write duo results: " + ex);
        }
    }
}

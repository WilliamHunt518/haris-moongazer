package server.vehicles;

import tool.GsonUtils;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;
import java.util.logging.Logger;

/**
 * Weather for a mission flown for real: the hourly wind, gusts and rain forecast from Open-Meteo (the Met Office's 2 km
 * model in the UK), and the rain radar from RainViewer. Both are free without a key for non-commercial use.
 *
 * <p>It only warns. Nothing here stops a hand-over or moves a drone, and nothing that flies a drone waits for it: the
 * network is used on a thread of its own, only while a page asks, and {@link #view} answers at once with what is known.
 *
 * <p>Missing data must never pass for good weather. "Good" needs a forecast that covers this hour, fetched within
 * {@link #FORECAST_OLD}, and a radar picture newer than {@link #RADAR_OLD} of a place the radar reaches. Anything less
 * is "unknown", with the age of what there was; a warning from the half that still works is kept.
 *
 * <p>The forecast is asked for a position rounded to 0.1 degree (about 10 km), and the radar for whole map tiles about
 * 200 km across, so neither service is given the exact spot.
 */
public class Weather {

    private static final Logger LOGGER = Logger.getLogger(Weather.class.getName());
    static final String FORECAST = "https://api.open-meteo.com", RADAR = "https://api.rainviewer.com";
    static final long FORECAST_EVERY = 15 * 60, RADAR_EVERY = 2 * 60, RETRY = 60;      // seconds
    static final long FORECAST_OLD = 2 * 3600, RUN_OLD = 18 * 3600, RADAR_OLD = 30 * 60;
    static final double DRIZZLE = 0.1, WET = 0.5;         // mm in an hour
    static final double NEAR_KM = 10;
    private static final int PER_MINUTE = 80;             // the radar allows 100 requests a minute
    private static final String UK = "ukmo_uk_deterministic_2km";

    /** One hour of the forecast. Speeds in miles an hour; gust and rain are the most, and the sum, over the hour from start. */
    record Hour(long start, double wind, double gust, double from, double rain) { }

    record Forecast(double lat, double lng, long fetched, boolean metOffice, Long run, List<Hour> hours) { }

    record Radar(double lat, double lng, long time, boolean covered, List<RainRadar.Nearest> newestFirst) { }

    /** The radar's list of pictures: their times and paths, oldest first. */
    record Index(String host, TreeMap<Long, String> frames) { }

    private final LongSupplier clock;                     // seconds since 1970
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).followRedirects(HttpClient.Redirect.NORMAL).build();
    private final String forecastBase, radarBase;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "weather");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean busy = new AtomicBoolean();
    private volatile Forecast forecast;
    private volatile Radar radar;
    private volatile Index index;
    private volatile String forecastError, radarError;
    private volatile long forecastDue, radarDue;
    private final Map<String, byte[]> tiles = Collections.synchronizedMap(new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, byte[]> e) {
            return size() > 400;
        }
    });
    private final Deque<Long> asked = new ArrayDeque<>();
    private File folder;
    private double[] limits;                              // gusts up to the first are fine, above the second a warning

    /** {@code -Dharis.weather=http://localhost:8099} reads pretend weather from tools/vehicles/fake_weather.py instead. */
    public Weather() {
        this(System.getProperty("haris.weather", ""), () -> System.currentTimeMillis() / 1000, defaultFolder());
    }

    Weather(String pretend, LongSupplier clock, File folder) {
        this.forecastBase = pretend.isBlank() ? FORECAST : pretend;
        this.radarBase = pretend.isBlank() ? RADAR : pretend;
        this.clock = clock;
        this.folder = folder;
    }

    private static File defaultFolder() {
        String env = System.getenv("HARIS_LOCAL_DATA");
        return new File(env != null && !env.isBlank() ? new File(env) : new File(new File("..", "tools").isDirectory() ? "../local-data" : "local-data"), "weather");
    }

    // ----- The gust limits, kept on this computer -----

    synchronized double[] limits() {
        if (limits != null) return limits;
        limits = new double[]{15, 20};
        try {
            File f = new File(folder, "limits.json");
            if (f.isFile() && GsonUtils.fromJson(Files.readString(f.toPath())) instanceof Map<?, ?> m) {
                double good = SafetyPolicy.num(m, "gustGood", Double.NaN), max = SafetyPolicy.num(m, "gustMax", Double.NaN);
                if (good > 0 && max >= good) limits = new double[]{good, max};
            }
        } catch (IOException | RuntimeException e) {
            LOGGER.warning("Could not read the weather limits: " + e.getMessage());
        }
        return limits;
    }

    public synchronized void setLimits(Map<?, ?> body) throws VehicleGateway.Refused {
        double good = SafetyPolicy.num(body, "gustGood", Double.NaN), max = SafetyPolicy.num(body, "gustMax", Double.NaN);
        if (!(good >= 1 && max >= good && max <= 60)) throw new VehicleGateway.Refused(400, "Gust limits go from 1 to 60 mph, the lower one first");
        limits = new double[]{good, max};
        try {
            Files.createDirectories(folder.toPath());
            Files.writeString(new File(folder, "limits.json").toPath(), GsonUtils.toJson(Map.of("gustGood", good, "gustMax", max)));
        } catch (IOException e) {
            throw new VehicleGateway.Refused(500, "The limits are set, but couldn't be saved: " + e.getMessage());
        }
    }

    // ----- Fetching, on the weather thread -----

    static double rounded(double degrees) {
        return Math.round(degrees * 10) / 10.0;
    }

    /** Starts whatever fetch is due, without waiting for it. */
    private void fetchIfDue(double lat, double lng) {
        long now = clock.getAsLong();
        Forecast f = forecast;
        Radar r = radar;
        boolean wantForecast = now >= forecastDue || f != null && (f.lat != rounded(lat) || f.lng != rounded(lng));
        boolean wantRadar = now >= radarDue || r != null && moved(r, lat, lng);
        if (!wantForecast && !wantRadar || !busy.compareAndSet(false, true)) return;
        worker.execute(() -> {
            try {
                if (wantForecast) fetchForecast(rounded(lat), rounded(lng));
                if (wantRadar) fetchRadar(lat, lng);
            } finally {
                busy.set(false);
            }
        });
    }

    private static boolean moved(Radar r, double lat, double lng) {
        return Math.abs(r.lat - lat) > 0.005 || Math.abs(r.lng - lng) > 0.005;
    }

    void fetchForecast(double lat, double lng) {
        long now = clock.getAsLong();
        try {
            Forecast f = null;
            try {
                f = readForecast(text(forecastUrl(lat, lng, UK)), lat, lng, now, true);
            } catch (IOException e) {
                // outside the UK model's area, or it is down: any model will do, and the page says which it was
                if (!(e instanceof Answered a) || a.status == 429) throw e;
            }
            if (f == null || at(f, now) == null) f = readForecast(text(forecastUrl(lat, lng, null)), lat, lng, now, false);
            if (at(f, now) == null) throw new IOException("the forecast doesn't cover this hour");
            if (f.metOffice) f = new Forecast(f.lat, f.lng, f.fetched, true, run(), f.hours);
            forecast = f;
            forecastError = null;
            forecastDue = now + FORECAST_EVERY;
        } catch (IOException | RuntimeException e) {
            forecastError = plain(e);
            forecastDue = now + again(e);
        }
    }

    private String forecastUrl(double lat, double lng, String model) {
        return forecastBase + String.format(Locale.ROOT, "/v1/forecast?latitude=%.1f&longitude=%.1f", lat, lng)
                + "&hourly=wind_speed_10m,wind_gusts_10m,wind_direction_10m,precipitation&wind_speed_unit=mph&timeformat=unixtime&timezone=GMT&forecast_days=2"
                + (model == null ? "" : "&models=" + model);
    }

    /** When the model run behind the forecast began, or null: only the age shown depends on it. */
    private Long run() {
        try {
            Object o = GsonUtils.fromJson(text(forecastBase + "/data/" + UK + "/static/meta.json"));
            return o instanceof Map<?, ?> m && m.get("last_run_initialisation_time") instanceof Number n ? n.longValue() : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Open-Meteo stamps gusts and rain with the END of the hour they cover, and the mean wind with the moment itself. */
    static Forecast readForecast(String json, double lat, double lng, long now, boolean metOffice) throws IOException {
        if (!(GsonUtils.fromJson(json) instanceof Map<?, ?> m) || !(m.get("hourly") instanceof Map<?, ?> h) || !(h.get("time") instanceof List<?> time))
            throw new IOException("the forecast isn't in the expected form");
        // The unit is checked because a limit in mph against km/h would warn too much, and against m/s far too little
        if (!(m.get("hourly_units") instanceof Map<?, ?> u) || !"mp/h".equals(u.get("wind_gusts_10m")) && !"mph".equals(u.get("wind_gusts_10m")))
            throw new IOException("the forecast isn't in miles an hour");
        List<Hour> hours = new ArrayList<>();
        for (int i = 0; i < time.size(); i++) {
            Double wind = value(h, "wind_speed_10m", i), gust = value(h, "wind_gusts_10m", i), from = value(h, "wind_direction_10m", i), rain = value(h, "precipitation", i);
            if (gust == null || rain == null || !(time.get(i) instanceof Number t)) continue;        // no number is not a zero
            hours.add(new Hour(t.longValue() - 3600, wind == null ? Double.NaN : wind, gust, from == null ? Double.NaN : from, rain));
        }
        return new Forecast(lat, lng, now, metOffice, null, hours);
    }

    private static Double value(Map<?, ?> hourly, String name, int i) {
        return hourly.get(name) instanceof List<?> l && i < l.size() && l.get(i) instanceof Number n && Double.isFinite(n.doubleValue()) ? n.doubleValue() : null;
    }

    private static Hour at(Forecast f, long when) {
        for (Hour h : f.hours) if (h.start <= when && when < h.start + 3600) return h;
        return null;
    }

    void fetchRadar(double lat, double lng) {
        long now = clock.getAsLong();
        try {
            Index i = readIndex(text(radarBase + "/public/weather-maps.json"));
            List<Map.Entry<Long, String>> newest = new ArrayList<>(i.frames.descendingMap().entrySet());
            Radar was = radar;
            if (was == null || moved(was, lat, lng) || was.time != newest.get(0).getKey()) {
                RainRadar.TileId home = RainRadar.tileAt(lat, lng);
                boolean covered = RainRadar.covered(RainRadar.decode(tile(i, "/v2/coverage/0", home.x(), home.y(), RainRadar.ZOOM, "0/0_0")), lat, lng);
                List<RainRadar.Nearest> found = new ArrayList<>();
                for (Map.Entry<Long, String> f : newest.subList(0, Math.min(4, newest.size()))) {
                    Map<RainRadar.TileId, BufferedImage> open = new HashMap<>();
                    try {
                        found.add(RainRadar.nearest(id -> {
                            BufferedImage p = open.get(id);
                            if (p == null) open.put(id, p = RainRadar.decode(tile(i, f.getValue(), id.x(), id.y(), RainRadar.ZOOM, COLOURS)));
                            return p;
                        }, f.getKey(), lat, lng));
                    } catch (IOException e) {
                        if (found.isEmpty()) throw e;     // the newest picture is the one that matters
                        break;
                    }
                }
                radar = new Radar(lat, lng, newest.get(0).getKey(), covered, found);
            }
            index = i;
            radarError = null;
            radarDue = now + RADAR_EVERY;
        } catch (IOException | RuntimeException e) {
            radarError = plain(e);
            radarDue = now + again(e);
        }
    }

    private static final String COLOURS = "2/1_0";        // Universal Blue, smoothed, snow drawn like rain

    static Index readIndex(String json) throws IOException {
        TreeMap<Long, String> frames = new TreeMap<>();
        if (GsonUtils.fromJson(json) instanceof Map<?, ?> m && m.get("host") instanceof String host && m.get("radar") instanceof Map<?, ?> r && r.get("past") instanceof List<?> past) {
            for (Object o : past)
                if (o instanceof Map<?, ?> f && f.get("time") instanceof Number t && f.get("path") instanceof String path && path.matches("/[A-Za-z0-9/_-]+")) frames.put(t.longValue(), path);
            URI u = URI.create(host);
            boolean ours = u.getHost() != null && ("https".equals(u.getScheme()) && u.getHost().endsWith(".rainviewer.com") || u.getHost().equals("localhost"));
            if (!frames.isEmpty() && ours) return new Index(host, frames);
        }
        throw new IOException("the radar's list of pictures isn't in the expected form");
    }

    /** A picture for the page, from those the radar has listed. Null when there is no such picture, or none to be had. */
    public byte[] picture(long time, int z, int x, int y) {
        Index i = index;
        String path = i == null ? null : i.frames.get(time);
        if (path == null || z < 0 || z > RainRadar.ZOOM || x < 0 || y < 0 || x >= 1 << z || y >= 1 << z) return null;
        try {
            return tile(i, path, x, y, z, COLOURS);
        } catch (IOException e) {
            return null;
        }
    }

    private byte[] tile(Index i, String path, int x, int y, int z, String colours) throws IOException {
        String url = i.host + path + "/" + RainRadar.TILE + "/" + z + "/" + x + "/" + y + "/" + colours + ".png";
        byte[] had = tiles.get(url);
        if (had != null) return had;
        synchronized (asked) {
            long now = clock.getAsLong();
            while (!asked.isEmpty() && asked.peekFirst() <= now - 60) asked.pollFirst();
            if (asked.size() >= PER_MINUTE) throw new IOException("asked the radar for too much at once");
            asked.addLast(now);
        }
        byte[] b = bytes(url);
        tiles.put(url, b);
        return b;
    }

    private static final class Answered extends IOException {
        final int status;

        Answered(String host, int status) {
            super(status == 429 ? host + " has had too many requests from this internet connection" : host + " answered " + status);
            this.status = status;
        }
    }

    private byte[] bytes(String url) throws IOException {
        URI u = URI.create(url);
        try {
            HttpResponse<byte[]> r = http.send(HttpRequest.newBuilder(u).timeout(Duration.ofSeconds(12)).header("User-Agent", "HARIS-Moongazer").build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            if (r.statusCode() != 200) throw new Answered(u.getHost(), r.statusCode());
            return r.body();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        }
    }

    /** A service that says "too many requests" (a phone network's address is shared by many people) is left alone for longer. */
    private static long again(Exception e) {
        return e instanceof Answered a && a.status == 429 ? FORECAST_EVERY : RETRY;
    }

    private String text(String url) throws IOException {
        return new String(bytes(url), java.nio.charset.StandardCharsets.UTF_8);
    }

    private static String plain(Exception e) {
        if (e instanceof Answered) return e.getMessage();
        if (e instanceof java.net.ConnectException || e instanceof java.net.UnknownHostException || e instanceof java.net.http.HttpTimeoutException) return "no internet, or the service is down";
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }

    // ----- What the page is told -----

    /** The weather at the hub as far as it is known, at once. Asks for more in the background when it is time to. */
    public Map<String, Object> view(double lat, double lng) {
        fetchIfDue(lat, lng);
        return describe(lat, lng);
    }

    Map<String, Object> describe(double lat, double lng) {
        long now = clock.getAsLong();
        double[] limit = limits();
        Forecast f = forecast;
        if (f != null && (f.lat != rounded(lat) || f.lng != rounded(lng))) f = null;            // of somewhere else
        Radar r = radar;
        if (r != null && moved(r, lat, lng)) r = null;
        Index i = index;

        List<Map<String, Object>> warnings = new ArrayList<>();
        Hour hour = f == null ? null : at(f, now), next = f == null ? null : at(f, now + 3600);
        boolean windKnown = hour != null && now - f.fetched <= FORECAST_OLD && (f.run == null || now - f.run <= RUN_OLD);
        boolean radarKnown = r != null && r.covered && now - r.time <= RADAR_OLD;
        if (windKnown) windWarnings(warnings, hour, next, limit);
        if (radarKnown) radarWarnings(warnings, r, now);

        boolean bad = warnings.stream().anyMatch(w -> "warn".equals(w.get("level")));
        String level = bad ? "warn" : !windKnown || !radarKnown ? "unknown" : warnings.isEmpty() ? "good" : "careful";
        String missing = windKnown && radarKnown ? null : !windKnown && !radarKnown ? "No weather data" : !windKnown ? "No wind forecast" : "No rain radar";

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("active", true);
        m.put("now", now);
        m.put("pretend", !forecastBase.equals(FORECAST));
        m.put("hub", Map.of("lat", lat, "lng", lng));
        m.put("level", level);
        m.put("missing", missing);
        m.put("warnings", warnings);
        m.put("limits", Map.of("gustGood", limit[0], "gustMax", limit[1]));
        m.put("busy", busy.get());

        Map<String, Object> wind = new LinkedHashMap<>();
        wind.put("known", windKnown);
        wind.put("fetched", f == null ? null : f.fetched);
        wind.put("run", f == null ? null : f.run);
        wind.put("source", f == null ? null : f.metOffice ? "Met Office 2 km model" : "Open-Meteo's best model for here");
        wind.put("error", forecastError);
        List<Map<String, Object>> hours = new ArrayList<>();
        if (windKnown)
            for (Hour h : f.hours) {
                if (h.start + 3600 <= now || hours.size() >= 12) continue;
                Map<String, Object> x = new LinkedHashMap<>();
                x.put("start", h.start);
                x.put("wind", Double.isNaN(h.wind) ? null : Math.round(h.wind));
                x.put("gust", Math.round(h.gust));
                x.put("from", Double.isNaN(h.from) ? null : h.from);
                x.put("fromWords", Double.isNaN(h.from) ? null : RainRadar.compass(h.from));
                x.put("rain", Math.round(h.rain * 10) / 10.0);
                x.put("gustLevel", gustLevel(h, limit));
                x.put("rainLevel", rainLevel(h));
                hours.add(x);
            }
        wind.put("hours", hours);
        m.put("forecast", wind);

        Map<String, Object> rain = new LinkedHashMap<>();
        rain.put("known", radarKnown);
        rain.put("time", r == null ? null : r.time);
        rain.put("covered", r == null ? null : r.covered);
        rain.put("error", radarError);
        rain.put("reach", RainRadar.REACH_KM);
        if (radarKnown) {
            RainRadar.Nearest n = r.newestFirst.get(0);
            rain.put("km", n.km());
            rain.put("direction", n.km() == null ? null : RainRadar.compass(n.bearing()));
            Double away = RainRadar.minutesAway(r.newestFirst);
            rain.put("minutes", away == null ? null : Math.round(away));
        }
        rain.put("frames", i == null ? List.of() : new ArrayList<>(i.frames.keySet()));
        m.put("radar", rain);
        return m;
    }

    private static String gustLevel(Hour h, double[] limit) {
        long g = Math.round(h.gust);                      // judged as it is shown, so that "20, above your limit of 20" can't happen
        return g > limit[1] ? "warn" : g > limit[0] ? "careful" : "good";
    }

    private static String rainLevel(Hour h) {
        return h.rain >= WET - 1e-6 ? "warn" : h.rain >= DRIZZLE - 1e-6 ? "careful" : "good";
    }

    /** kind stays the same while a warning lasts, so that the page can say each one aloud once. */
    private static void warn(List<Map<String, Object>> to, String kind, String level, String text, String say) {
        Map<String, Object> w = new LinkedHashMap<>();
        w.put("kind", kind);
        w.put("level", level);
        w.put("text", text);
        w.put("say", say);
        to.add(w);
    }

    static void windWarnings(List<Map<String, Object>> out, Hour hour, Hour next, double[] limit) {
        String now = gustLevel(hour, limit), then = next == null ? "good" : gustLevel(next, limit);
        long g = Math.round(hour.gust), n = next == null ? 0 : Math.round(next.gust), max = Math.round(limit[1]), good = Math.round(limit[0]);
        if (now.equals("warn")) warn(out, "gust-now", "warn", "Gusts " + g + " mph this hour, above your limit of " + max, "gusts " + g + " miles an hour, above your limit");
        else if (then.equals("warn")) warn(out, "gust-next", "careful", "Gusts " + n + " mph next hour, above your limit of " + max, "gusts " + n + " miles an hour in the next hour, above your limit");
        else if (now.equals("careful")) warn(out, "gust-some", "careful", "Gusts " + g + " mph this hour: marginal, over " + good, "gusts " + g + " miles an hour, marginal");
        String wet = rainLevel(hour), later = next == null ? "good" : rainLevel(next);
        if (!wet.equals("good")) warn(out, "rain-now", wet, (wet.equals("warn") ? "Rain" : "A little rain") + " forecast this hour (" + Math.round(hour.rain * 10) / 10.0 + " mm)", (wet.equals("warn") ? "rain" : "a little rain") + " forecast this hour");
        else if (!later.equals("good")) warn(out, "rain-next", "careful", "Rain forecast next hour (" + Math.round(next.rain * 10) / 10.0 + " mm)", "rain forecast in the next hour");
    }

    static void radarWarnings(List<Map<String, Object>> out, Radar r, long now) {
        RainRadar.Nearest n = r.newestFirst.get(0);
        if (n.km() == null) return;
        long age = Math.max(0, Math.round((now - r.time) / 60.0));
        String rain = n.heavy() ? "Heavy rain" : "Rain", seen = " (radar, " + age + " min ago)", way = RainRadar.compass(n.bearing());
        Double minutes = RainRadar.minutesAway(r.newestFirst);
        long km = Math.max(1, Math.round(n.km()));
        if (n.km() <= RainRadar.HERE_KM) warn(out, "radar-here", "warn", rain + " here now" + seen, rain.toLowerCase(Locale.ROOT) + " here now on the radar");
        else if (minutes != null) {
            long about = Math.max(5, Math.round(minutes / 5) * 5);
            warn(out, "radar-coming", about <= 15 ? "warn" : "careful", rain + " " + km + " km to the " + way + " and getting closer: here in roughly " + about + " min" + seen,
                    rain.toLowerCase(Locale.ROOT) + " " + km + " kilometres to the " + way + ", getting closer");
        } else if (n.km() <= NEAR_KM) warn(out, "radar-near", "careful", rain + " " + km + " km to the " + way + seen, rain.toLowerCase(Locale.ROOT) + " " + km + " kilometres to the " + way);
    }
}

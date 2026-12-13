package gateway;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;

/**
 * The online-demo gateway: one public address in front of a few private HARIS simulators.
 *
 * The HARIS server holds one mission at a time, so each visitor gets a simulator process of their own (a "slot").
 * The gateway starts the slots, gives a visitor a free one when they open a page, keeps them on it with a cookie,
 * and passes every request through to it. When a visitor leaves or runs out of time, the slot's simulator is
 * restarted clean for the next person. With every slot taken, a visitor sees a short "busy" page.
 *
 * Entry points: {@code /} (the launch page in a fresh slot), {@code /play?scenario=<file under web/scenarios/>}
 * (straight into one study), {@code /gateway/status} (JSON). Settings are environment variables, see
 * docs/hosting.md. The simulators run in hosted mode ({@code HARIS_HOSTED=1}) and inherit the Maps key from the
 * environment; the gateway never reads or logs it.
 *
 * One game is different: the two-player Relay Rescue ({@code HARIS_DUO_SCENARIO}) has to put strangers in the same
 * game, so it runs in ONE shared simulator that holds many games at once. A visitor who chooses it gets a
 * {@code haris_duo} cookie instead of a slot, and the gateway passes that game's page and its {@link #DUO_PATHS}
 * to the shared simulator. Leaving for any other page drops the cookie.
 */
public class Gateway {
    static final String COOKIE = "haris_slot";
    static final String DUO_COOKIE = "haris_duo";
    /** What a Relay Rescue visitor may call on the shared simulator (pages and static files aside). */
    static final Set<String> DUO_PATHS = Set.of("/strattac/config", "/strattac/room", "/strattac/match",
            "/strattac/state", "/strattac/action", "/mode/in-progress", "/mode/page");
    /** Requests that count as the game being played (the pages poll these several times a second). */
    static final Set<String> GAME_POLLS = Set.of("/state.json", "/strattac/state");
    private static final Set<String> SKIP_REQUEST_HEADERS = Set.of("connection", "content-length", "expect", "host",
            "upgrade", "keep-alive", "proxy-connection", "te", "trailer", "transfer-encoding", "accept-encoding",
            "http2-settings");
    private static final Set<String> SKIP_RESPONSE_HEADERS = Set.of("connection", "content-length", "transfer-encoding",
            "keep-alive", "content-encoding", "date");

    private final int port, basePort;
    private final List<String> slotCommand;
    private final String slotJavaOpts;
    private final SlotPool pool;
    private final Process[] processes;
    private final boolean[] startingNow;   // a restart of that slot is in progress
    private final HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final Path usageFile;
    private long sessionsStarted = 0;

    // The shared two-player simulator; duoScenario is null when it is turned off
    private String duoScenario = null;
    private int duoPort;
    private Process duoProcess;
    private volatile boolean duoReady = false;
    private volatile String duoPage = "/studio.html";
    private final Object duoLock = new Object();
    private boolean duoStarting = false;
    private long duoVisits = 0;

    Gateway(int port, int basePort, int slots, List<String> slotCommand, String slotJavaOpts,
            long idleMs, long maxMs, long claimMs, Path usageFile) {
        this.port = port;
        this.basePort = basePort;
        this.slotCommand = slotCommand;
        this.slotJavaOpts = slotJavaOpts;
        this.pool = new SlotPool(slots, idleMs, maxMs, claimMs, System::currentTimeMillis);
        this.processes = new Process[slots];
        this.startingNow = new boolean[slots];
        this.usageFile = usageFile;
    }

    public static void main(String[] args) throws Exception {
        int port = intEnv("PORT", 8080);
        int slots = intEnv("HARIS_SLOTS", 2);
        int basePort = intEnv("HARIS_SLOT_BASE_PORT", 45001);
        String cmd = env("HARIS_SLOT_CMD", "/opt/haris/bin/haris-moongazer");
        String javaOpts = env("HARIS_SLOT_JAVA_OPTS", "-Xmx256m");
        long idle = intEnv("HARIS_IDLE_SECONDS", 300) * 1000L;
        long max = intEnv("HARIS_MAX_SECONDS", 1800) * 1000L;
        long claim = intEnv("HARIS_CLAIM_SECONDS", 90) * 1000L;
        Path usage = Path.of(env("HARIS_USAGE_FILE", "log/usage.csv"));
        Gateway g = new Gateway(port, basePort, slots, List.of(cmd.trim().split("\\s+")), javaOpts, idle, max, claim, usage);
        String duo = env("HARIS_DUO_SCENARIO", "");
        if (!duo.isBlank() && !duo.equalsIgnoreCase("off"))
            g.withDuo(duo.trim(), intEnv("HARIS_DUO_PORT", 45000));
        g.start();
    }

    /** Turns on the shared simulator for a two-player scenario (a file under web/scenarios/). */
    Gateway withDuo(String scenario, int port) {
        this.duoScenario = scenario;
        this.duoPort = port;
        return this;
    }

    void start() throws IOException {
        if (duoScenario != null) {
            Thread t = new Thread(this::restartDuo, "duo-start");
            t.setDaemon(true);
            t.start();
        }
        for (int i = 0; i < pool.size(); i++)
            pool.restarting(i);
        for (int i = 0; i < pool.size(); i++) {
            final int slot = i;
            Thread t = new Thread(() -> restartSlot(slot), "slot-start-" + i);
            t.setDaemon(true);
            t.start();
        }
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            for (Process p : processes)
                if (p != null)
                    p.destroy();
            if (duoProcess != null)
                duoProcess.destroy();
        }));

        var reaper = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "reaper");
            t.setDaemon(true);
            return t;
        });
        reaper.scheduleWithFixedDelay(this::reap, 5, 5, TimeUnit.SECONDS);

        HttpServer server = HttpServer.create(new InetSocketAddress(port), 64);
        server.createContext("/", this::handle);
        server.setExecutor(Executors.newFixedThreadPool(32));
        server.start();
        log("Gateway listening on " + port + " with " + pool.size() + " slots");
    }

    // ---------------------------------------------------------------- slots

    private int slotPort(int i) {
        return basePort + i;
    }

    /** Stops a slot's simulator (if running), starts a fresh one and waits until it answers. */
    private void restartSlot(int i) {
        synchronized (startingNow) {
            if (startingNow[i])
                return;
            startingNow[i] = true;
        }
        try {
            doRestartSlot(i);
        } catch (RuntimeException e) {
            log("Slot " + i + " restart failed: " + e);
        } finally {
            synchronized (startingNow) {
                startingNow[i] = false;
            }
        }
    }

    private void doRestartSlot(int i) {
        pool.restarting(i);
        Process old = processes[i];
        if (old != null) {
            old.destroy();
            try {
                if (!old.waitFor(5, TimeUnit.SECONDS))
                    old.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        for (int attempt = 1; attempt <= 5; attempt++) {
            try {
                processes[i] = launch(slotPort(i), false);
                if (waitUntilUp(() -> processes[i], slotPort(i), 30_000)) {
                    pool.ready(i);
                    log("Slot " + i + " ready on port " + slotPort(i));
                    return;
                }
                processes[i].destroyForcibly();
            } catch (IOException e) {
                log("Slot " + i + " failed to start: " + e.getMessage());
            }
            sleep(2000L * attempt);
        }
        processes[i] = null;
        log("Slot " + i + " could not be started; the reaper will try again");
    }

    /** Starts a hosted simulator on a port. Only the shared two-player one is told where to keep its results. */
    private Process launch(int simPort, boolean duo) throws IOException {
        List<String> command = new ArrayList<>(slotCommand);
        command.add(String.valueOf(simPort));
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.environment().put("HARIS_HOSTED", "1");
        if (!duo) {
            pb.environment().remove("HARIS_DUO_RESULTS");   // a lone Relay Rescue in a private slot keeps none
            pb.environment().remove("ANTHROPIC_API_KEY");   // and has no chatting partner: one process, one daily chat limit
        }
        String opts = pb.environment().getOrDefault("JAVA_OPTS", "");
        pb.environment().put("JAVA_OPTS", (opts + " " + slotJavaOpts).trim());
        pb.redirectErrorStream(true);
        pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);   // each simulator logs to log/
        return pb.start();
    }

    private boolean waitUntilUp(java.util.function.Supplier<Process> proc, int simPort, long timeoutMs) {
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end) {
            Process p = proc.get();
            if (p == null || !p.isAlive())
                return false;
            try {
                HttpResponse<Void> r = client.send(HttpRequest.newBuilder(portUri(simPort, "/mode/in-progress"))
                        .timeout(Duration.ofSeconds(2)).GET().build(), HttpResponse.BodyHandlers.discarding());
                if (r.statusCode() == 200)
                    return true;
            } catch (IOException e) {
                // not listening yet
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
            sleep(200);
        }
        return false;
    }

    /** (Re)starts the shared two-player simulator with its scenario loaded and running. */
    private void restartDuo() {
        synchronized (duoLock) {
            if (duoStarting)
                return;
            duoStarting = true;
        }
        try {
            duoReady = false;
            if (duoProcess != null) {
                duoProcess.destroyForcibly();
                try {
                    duoProcess.waitFor(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            for (int attempt = 1; attempt <= 5; attempt++) {
                try {
                    duoProcess = launch(duoPort, true);
                    if (waitUntilUp(() -> duoProcess, duoPort, 30_000) && loadDuoScenario()) {
                        duoReady = true;
                        log("Shared two-player simulator ready on port " + duoPort + " with " + duoScenario);
                        return;
                    }
                    duoProcess.destroyForcibly();
                } catch (IOException | InterruptedException e) {
                    log("Shared two-player simulator failed to start: " + e.getMessage());
                }
                sleep(2000L * attempt);
            }
            duoProcess = null;
            log("Shared two-player simulator could not be started; the reaper will try again");
        } finally {
            synchronized (duoLock) {
                duoStarting = false;
            }
        }
    }

    private boolean loadDuoScenario() throws IOException, InterruptedException {
        HttpResponse<String> r = client.send(HttpRequest.newBuilder(portUri(duoPort, "/mode/scenario"))
                .timeout(Duration.ofSeconds(30)).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("file-name=" + URLEncoder.encode(duoScenario, StandardCharsets.UTF_8)))
                .build(), HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200) {
            log("Shared two-player simulator refused " + duoScenario + ": " + r.statusCode());
            return false;
        }
        HttpResponse<String> pg = client.send(HttpRequest.newBuilder(portUri(duoPort, "/mode/page"))
                .timeout(Duration.ofSeconds(10)).GET().build(), HttpResponse.BodyHandlers.ofString());
        String p = jsonString(pg.body(), "page");
        if (p != null && !p.isBlank())
            duoPage = p.startsWith("/") ? p : "/" + p;
        HttpResponse<Void> st = client.send(HttpRequest.newBuilder(portUri(duoPort, "/mode/scenario/start"))
                .timeout(Duration.ofSeconds(10)).POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.discarding());
        return st.statusCode() == 200;
    }

    /** Ends finished sessions, restarts their simulators, and revives any simulator that died. */
    private void reap() {
        try {
            if (duoScenario != null) {
                boolean starting;
                synchronized (duoLock) {
                    starting = duoStarting;
                }
                if (!starting && (duoProcess == null || !duoProcess.isAlive())) {
                    log("Shared two-player simulator is not running; restarting it");
                    restartDuo();
                }
            }
            for (SlotPool.Ended e : pool.expire()) {
                recordUsage(e);
                restartSlot(e.slot());
            }
            for (int i = 0; i < processes.length; i++) {
                Process p = processes[i];
                boolean busy;
                synchronized (startingNow) {
                    busy = startingNow[i];
                }
                if (!busy && (p == null || !p.isAlive())) {
                    log("Slot " + i + " simulator is not running; restarting it");
                    restartSlot(i);
                }
            }
        } catch (Exception ex) {
            log("Reap failed: " + ex);
        }
    }

    /** Claims a slot, waiting a little while slots are still starting (e.g. just after the machine woke up). */
    private SlotPool.Slot claimSlot() {
        long end = System.currentTimeMillis() + 15_000;
        while (true) {
            SlotPool.Slot s = pool.claim();
            if (s != null) {
                synchronized (this) {
                    sessionsStarted++;
                }
                return s;
            }
            boolean anyStarting = false;
            synchronized (startingNow) {
                for (boolean b : startingNow)
                    anyStarting |= b;
            }
            if (!anyStarting || System.currentTimeMillis() > end)
                return null;
            sleep(250);
        }
    }

    // ---------------------------------------------------------------- HTTP

    private void handle(HttpExchange ex) throws IOException {
        try {
            String path = ex.getRequestURI().getPath();
            if (path.equals("/gateway/status")) {
                status(ex);
                return;
            }
            boolean page = isPageNavigation(ex);
            SlotPool.Slot slot = pool.lookup(cookie(ex));
            if (path.equals("/play")) {
                play(ex, slot);
                return;
            }
            if (duoScenario != null) {
                // The launch page loads a scenario with POST /mode/scenario and then asks /mode/page where to go:
                // for the two-player game, move the visitor to the shared simulator instead of their own slot
                if (path.equals("/mode/scenario") && ex.getRequestMethod().equals("POST")) {
                    byte[] body = ex.getRequestBody().readAllBytes();
                    String s = queryParam(new String(body, StandardCharsets.UTF_8), "file-name");
                    if (duoScenario.equals(s)) {
                        enterDuo(ex, slot);
                        sendText(ex, duoReady ? 200 : 503, "text/plain", duoReady ? "OK" : "Starting, try again");
                        return;
                    }
                    if (slot != null)
                        clearDuo(ex);
                    // Already read: put it back for proxy(). Not ex.setAttribute(), whose attributes belong to the
                    // whole context and so leaked this body into every later request (all POSTs lost their data).
                    ex.setStreams(new java.io.ByteArrayInputStream(body), null);
                }
                if (hasDuoCookie(ex)) {
                    if (duoRoute(path, page, duoPage)) {
                        if (!duoReady) {
                            sendText(ex, 503, "text/plain", "The game is starting. Please reload in a few seconds.");
                            return;
                        }
                        proxyTo(ex, duoPort, null, true);
                        return;
                    }
                    if (page)
                        clearDuo(ex);   // left the two-player game for another page
                }
            }
            if (slot == null) {
                if (page) {
                    // a new visitor, or one whose session ended: give them a fresh slot
                    boolean hadCookie = cookie(ex) != null;
                    if (hadCookie && !path.equals("/") && !path.equals("/index.html")) {
                        sendHtml(ex, 410, endedPage());
                        return;
                    }
                    slot = claimSlot();
                    if (slot == null) {
                        sendHtml(ex, 503, busyPage());
                        return;
                    }
                    setCookie(ex, slot);
                } else if (ex.getRequestMethod().equals("GET") && isStaticAsset(path)) {
                    proxy(ex, anyRunningSlot(), null);   // scripts, styles and images are the same in every slot
                    return;
                } else {
                    sendText(ex, 410, "application/json", "{\"error\":\"Your demo session has ended. Reload the page to start again.\"}");
                    return;
                }
            }
            pool.touch(slot, GAME_POLLS.contains(path));
            proxy(ex, slot.index, slot);
        } catch (Exception e) {
            log("Request failed: " + e);
            try {
                sendText(ex, 502, "text/plain", "The demo server had a problem. Please reload the page.");
            } catch (IOException ignored) {
            }
        } finally {
            ex.close();
        }
    }

    /**
     * {@code /play?scenario=X}: a fresh session, the scenario loaded, then the scenario's own page.
     * An optional {@code &look=classic} (or {@code modern}) is passed on to that page, where theme/look.js applies it.
     * The study links use classic, the interface the studies ran on.
     */
    private void play(HttpExchange ex, SlotPool.Slot existing) throws IOException, InterruptedException {
        String query = ex.getRequestURI().getRawQuery();
        String scenario = queryParam(query, "scenario");
        if (duoScenario != null && duoScenario.equals(scenario)) {
            // The two-player game: no private slot, the shared simulator instead (wait briefly if it is starting)
            long end = System.currentTimeMillis() + 15_000;
            while (!duoReady && System.currentTimeMillis() < end)
                sleep(250);
            if (!duoReady) {
                sendHtml(ex, 503, simplePage("Relay Rescue is starting", "<h1>The game is starting</h1><p>Please try "
                        + "again in a few seconds.</p><a class=\"btn\" href=\"javascript:location.reload()\">Try again</a>"));
                return;
            }
            enterDuo(ex, existing);
            ex.getResponseHeaders().add("Location", withLook(duoPage, queryParam(query, "look")));
            ex.getResponseHeaders().add("Cache-Control", "no-store");
            ex.sendResponseHeaders(303, -1);
            return;
        }
        clearDuo(ex);
        SlotPool.Slot slot = existing;
        if (slot == null) {
            slot = claimSlot();
            if (slot == null) {
                sendHtml(ex, 503, busyPage());
                return;
            }
            setCookie(ex, slot);
        }
        pool.touch(slot, false);
        String target = "/";
        if (scenario != null && !scenario.isBlank()) {
            // A visitor who presses Play again keeps their slot, and loading a scenario on top of another fails on
            // the server, so clear the old mission first (as the launch page does)
            if (existing != null)
                client.send(HttpRequest.newBuilder(slotUri(slot.index, "/reset")).timeout(Duration.ofSeconds(10))
                        .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.discarding());
            HttpResponse<String> r = client.send(HttpRequest.newBuilder(slotUri(slot.index, "/mode/scenario"))
                    .timeout(Duration.ofSeconds(30))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString("file-name=" + URLEncoder.encode(scenario, StandardCharsets.UTF_8)))
                    .build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() == 200) {
                pool.noteScenario(slot, scenario);
                HttpResponse<String> pg = client.send(HttpRequest.newBuilder(slotUri(slot.index, "/mode/page"))
                        .timeout(Duration.ofSeconds(10)).GET().build(), HttpResponse.BodyHandlers.ofString());
                String p = jsonString(pg.body(), "page");
                target = p == null || p.isBlank() ? "/sandbox.html" : (p.startsWith("/") ? p : "/" + p);
            }
        }
        ex.getResponseHeaders().add("Location", withLook(target, queryParam(query, "look")));
        ex.getResponseHeaders().add("Cache-Control", "no-store");
        ex.sendResponseHeaders(303, -1);
    }

    private void status(HttpExchange ex) throws IOException {
        long started, visits;
        synchronized (this) {
            started = sessionsStarted;
            visits = duoVisits;
        }
        String json = String.format(Locale.ROOT, "{\"slots\":%d,\"free\":%d,\"sessionsSinceStart\":%d,"
                + "\"twoPlayer\":%s,\"twoPlayerVisitsSinceStart\":%d}",
                pool.size(), pool.freeCount(), started, duoScenario == null ? "\"off\"" : duoReady ? "\"ready\"" : "\"starting\"",
                visits);
        ex.getResponseHeaders().add("Access-Control-Allow-Origin", "*");
        sendText(ex, 200, "application/json", json);
    }

    private int anyRunningSlot() {
        for (int i = 0; i < processes.length; i++)
            if (processes[i] != null && processes[i].isAlive() && !pool.isRestarting(i))
                return i;
        return 0;
    }

    private void proxy(HttpExchange ex, int slotIndex, SlotPool.Slot slot) throws IOException, InterruptedException {
        proxyTo(ex, slotPort(slotIndex), slot, false);
    }

    /** Passes a request to the simulator on a port. {@code duo}: the shared two-player one (no time limit). */
    private void proxyTo(HttpExchange ex, int simPort, SlotPool.Slot slot, boolean duo) throws IOException, InterruptedException {
        URI uri = portUri(simPort, ex.getRequestURI().getRawPath()
                + (ex.getRequestURI().getRawQuery() == null ? "" : "?" + ex.getRequestURI().getRawQuery()));
        byte[] body = ex.getRequestBody().readAllBytes();
        if (slot != null && ex.getRequestURI().getPath().equals("/mode/scenario")) {
            String s = queryParam(new String(body, StandardCharsets.UTF_8), "file-name");
            if (s != null)
                pool.noteScenario(slot, s);
        }
        HttpRequest.Builder rb = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(120))
                .method(ex.getRequestMethod(), body.length == 0 ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofByteArray(body));
        for (var h : ex.getRequestHeaders().entrySet()) {
            String name = h.getKey().toLowerCase(Locale.ROOT);
            if (SKIP_REQUEST_HEADERS.contains(name))
                continue;
            for (String v : h.getValue())
                rb.header(h.getKey(), v);
        }
        HttpResponse<byte[]> r = client.send(rb.build(), HttpResponse.BodyHandlers.ofByteArray());
        Headers out = ex.getResponseHeaders();
        String type = "";
        for (var h : r.headers().map().entrySet()) {
            String name = h.getKey().toLowerCase(Locale.ROOT);
            if (SKIP_RESPONSE_HEADERS.contains(name) || name.startsWith(":"))
                continue;
            if (name.equals("content-type"))
                type = String.join(",", h.getValue()).toLowerCase(Locale.ROOT);
            for (String v : h.getValue())
                out.add(h.getKey(), v);
        }
        byte[] data = r.body();
        if (slot != null && type.contains("text/html"))
            data = addBanner(data, pool.secondsLeft(slot));
        else if (duo && type.contains("text/html"))
            data = addBanner(data, -1);
        send(ex, r.statusCode(), data, isCompressible(type));
    }

    // ---------------------------------------------------------------- helpers

    private URI slotUri(int i, String pathAndQuery) {
        return portUri(slotPort(i), pathAndQuery);
    }

    private static URI portUri(int simPort, String pathAndQuery) {
        return URI.create("http://127.0.0.1:" + simPort + pathAndQuery);
    }

    /**
     * Whether a request from a Relay Rescue visitor goes to the shared simulator: the game's own page, the static
     * files, and the few game endpoints in {@link #DUO_PATHS}. Anything else (the launch page, another study, the
     * endpoints that load or reset a mission) never reaches the shared simulator.
     */
    static boolean duoRoute(String path, boolean pageNavigation, String duoPage) {
        if (pageNavigation) {
            int q = duoPage.indexOf('?');
            return path.equals(q < 0 ? duoPage : duoPage.substring(0, q));
        }
        return DUO_PATHS.contains(path) || isStaticAsset(path);
    }

    private boolean hasDuoCookie(HttpExchange ex) {
        return "1".equals(cookieNamed(ex, DUO_COOKIE));
    }

    /** Moves a visitor to the shared two-player simulator, giving back their private slot if they held one. */
    private void enterDuo(HttpExchange ex, SlotPool.Slot slot) {
        String proto = ex.getRequestHeaders().getFirst("X-Forwarded-Proto");
        String secure = "https".equalsIgnoreCase(proto) ? "; Secure" : "";
        ex.getResponseHeaders().add("Set-Cookie", DUO_COOKIE + "=1; Path=/; Max-Age=14400; HttpOnly; SameSite=Lax" + secure);
        synchronized (this) {
            duoVisits++;
        }
        recordUsageLine(duoScenario, 0, "shared");
        if (slot != null) {
            SlotPool.Ended e = pool.release(slot);
            if (e != null) {
                recordUsage(e);
                Thread t = new Thread(() -> restartSlot(e.slot()), "slot-restart-" + e.slot());
                t.setDaemon(true);
                t.start();
            }
            ex.getResponseHeaders().add("Set-Cookie", COOKIE + "=; Path=/; Max-Age=0; HttpOnly; SameSite=Lax" + secure);
        }
    }

    private void clearDuo(HttpExchange ex) {
        if (hasDuoCookie(ex))
            ex.getResponseHeaders().add("Set-Cookie", DUO_COOKIE + "=; Path=/; Max-Age=0; HttpOnly; SameSite=Lax");
    }

    static boolean isPageNavigation(HttpExchange ex) {
        if (!ex.getRequestMethod().equals("GET"))
            return false;
        String p = ex.getRequestURI().getPath();
        return p.equals("/") || p.endsWith(".html");
    }

    static boolean isStaticAsset(String path) {
        int slash = path.lastIndexOf('/');
        int dot = path.lastIndexOf('.');
        if (dot < slash)
            return false;
        String ext = path.substring(dot + 1).toLowerCase(Locale.ROOT);
        return Set.of("js", "css", "png", "jpg", "jpeg", "gif", "svg", "webp", "ico", "woff", "woff2", "ttf",
                "map", "mp4", "webm").contains(ext);
    }

    static boolean isCompressible(String type) {
        return type.contains("text/") || type.contains("json") || type.contains("javascript") || type.contains("svg");
    }

    private String cookie(HttpExchange ex) {
        return cookieNamed(ex, COOKIE);
    }

    private static String cookieNamed(HttpExchange ex, String name) {
        List<String> cookies = ex.getRequestHeaders().get("Cookie");
        if (cookies == null)
            return null;
        for (String header : cookies)
            for (String part : header.split(";")) {
                String p = part.trim();
                if (p.startsWith(name + "="))
                    return p.substring(name.length() + 1);
            }
        return null;
    }

    private void setCookie(HttpExchange ex, SlotPool.Slot slot) {
        String proto = ex.getRequestHeaders().getFirst("X-Forwarded-Proto");
        String secure = "https".equalsIgnoreCase(proto) ? "; Secure" : "";
        ex.getResponseHeaders().add("Set-Cookie", COOKIE + "=" + SlotPool.cookieValue(slot)
                + "; Path=/; HttpOnly; SameSite=Lax" + secure);
    }

    /** Adds {@code look=classic|modern} to a redirect target; any other value is dropped. */
    static String withLook(String target, String look) {
        if (!"classic".equals(look) && !"modern".equals(look))
            return target;
        return target + (target.contains("?") ? "&" : "?") + "look=" + look;
    }

    static String queryParam(String query, String name) {
        if (query == null)
            return null;
        for (String kv : query.split("&")) {
            int eq = kv.indexOf('=');
            String k = eq < 0 ? kv : kv.substring(0, eq);
            if (URLDecoder.decode(k, StandardCharsets.UTF_8).equals(name))
                return eq < 0 ? "" : URLDecoder.decode(kv.substring(eq + 1), StandardCharsets.UTF_8);
        }
        return null;
    }

    /** Reads a string field from a small flat JSON object, enough for {"page": "..."}. */
    static String jsonString(String json, String key) {
        if (json == null)
            return null;
        int k = json.indexOf("\"" + key + "\"");
        if (k < 0)
            return null;
        int colon = json.indexOf(':', k);
        int q1 = json.indexOf('"', colon + 1);
        int q2 = json.indexOf('"', q1 + 1);
        return colon < 0 || q1 < 0 || q2 < 0 ? null : json.substring(q1 + 1, q2);
    }

    /** Adds a small "online demo" strip with the time left to a page; a negative time shows no clock. */
    static byte[] addBanner(byte[] html, long secondsLeft) {
        String page = new String(html, StandardCharsets.UTF_8);
        int at = page.toLowerCase(Locale.ROOT).lastIndexOf("</body>");
        if (at < 0)
            return html;
        if (secondsLeft < 0) {
            String plain = "<div id=\"mg-demo-banner\" style=\"position:fixed;left:50%;bottom:6px;transform:translateX(-50%);"
                    + "z-index:99999;background:rgba(20,30,60,.85);color:#fff;font:12px/1.4 system-ui,sans-serif;"
                    + "padding:3px 10px;border-radius:10px;pointer-events:none\">Online demo: nothing personal is recorded</div>";
            return (page.substring(0, at) + plain + page.substring(at)).getBytes(StandardCharsets.UTF_8);
        }
        String banner = "<div id=\"mg-demo-banner\" style=\"position:fixed;left:50%;bottom:6px;transform:translateX(-50%);"
                + "z-index:99999;background:rgba(20,30,60,.85);color:#fff;font:12px/1.4 system-ui,sans-serif;"
                + "padding:3px 10px;border-radius:10px;pointer-events:none\">Online demo: nothing personal is recorded"
                + " &middot; <span id=\"mg-demo-left\"></span> left</div><script>(function(){var end=Date.now()+"
                + (secondsLeft * 1000) + ",el=document.getElementById('mg-demo-left');function t(){var s=Math.max(0,"
                + "Math.round((end-Date.now())/1000));el.textContent=Math.floor(s/60)+':'+('0'+s%60).slice(-2);}"
                + "t();setInterval(t,1000);})();</script>";
        return (page.substring(0, at) + banner + page.substring(at)).getBytes(StandardCharsets.UTF_8);
    }

    private void send(HttpExchange ex, int status, byte[] data, boolean compressible) throws IOException {
        String accept = ex.getRequestHeaders().getFirst("Accept-Encoding");
        if (compressible && data.length > 512 && accept != null && accept.contains("gzip")) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(data.length / 4);
            try (GZIPOutputStream gz = new GZIPOutputStream(bos)) {
                gz.write(data);
            }
            data = bos.toByteArray();
            ex.getResponseHeaders().set("Content-Encoding", "gzip");
            ex.getResponseHeaders().add("Vary", "Accept-Encoding");
        }
        boolean noBody = ex.getRequestMethod().equals("HEAD") || status == 204 || status == 304;
        ex.sendResponseHeaders(status, noBody ? -1 : (data.length == 0 ? -1 : data.length));
        if (!noBody && data.length > 0)
            try (OutputStream os = ex.getResponseBody()) {
                os.write(data);
            }
    }

    private void sendText(HttpExchange ex, int status, String type, String text) throws IOException {
        ex.getResponseHeaders().set("Content-Type", type + "; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        send(ex, status, text.getBytes(StandardCharsets.UTF_8), true);
    }

    private void sendHtml(HttpExchange ex, int status, String html) throws IOException {
        sendText(ex, status, "text/html", html);
    }

    private static String simplePage(String title, String body) {
        return "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" "
                + "content=\"width=device-width,initial-scale=1\"><title>" + title + "</title><style>body{font:16px/1.5 "
                + "system-ui,sans-serif;max-width:34em;margin:12vh auto;padding:0 16px;color:#1c2333;background:#f6f7fb}"
                + "a.btn{display:inline-block;margin-top:12px;padding:8px 16px;border-radius:8px;background:#1d3a8a;"
                + "color:#fff;text-decoration:none}@media(prefers-color-scheme:dark){body{background:#12151d;"
                + "color:#e6e9f2}}</style></head><body>" + body + "</body></html>";
    }

    String busyPage() {
        return busyPage(duoReady ? duoScenario : null);
    }

    static String busyPage(String duoScenario) {
        String duo = duoScenario == null ? "" : "<p>The two-player game <b>Relay Rescue</b> does not need a seat of its "
                + "own, so you can play it now.</p><a class=\"btn\" href=\"/play?scenario="
                + URLEncoder.encode(duoScenario, StandardCharsets.UTF_8) + "\">Play Relay Rescue</a>";
        return simplePage("HARIS demo is busy", "<h1>All demo seats are taken</h1><p>The online demo runs a private "
                + "simulator for each visitor, and they are all in use right now. Sessions last at most 30 minutes, so "
                + "please try again in a few minutes.</p><a class=\"btn\" href=\"javascript:location.reload()\">Try again</a>"
                + duo + "<p><a href=\"https://williamhunt518.github.io/haris-moongazer/\">Watch the videos instead</a></p>");
    }

    static String endedPage() {
        return simplePage("HARIS demo session ended", "<h1>Your demo session has ended</h1><p>Sessions end after 30 "
                + "minutes, or after 5 minutes without activity, so the simulator can be used by someone else.</p>"
                + "<a class=\"btn\" href=\"/\">Start a new session</a>");
    }

    private void recordUsage(SlotPool.Ended e) {
        recordUsageLine(e.scenario(), e.seconds(), e.reason().name().toLowerCase(Locale.ROOT));
    }

    /** One anonymous line: the hour, the scenario, how long, and how it ended ("shared" = a Relay Rescue visit). */
    private synchronized void recordUsageLine(String scenarioName, long seconds, String ended) {
        String hour = ZonedDateTime.now(ZoneOffset.UTC).format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH':00Z'"));
        String scenario = scenarioName == null ? "" : scenarioName.replaceAll("[^A-Za-z0-9_./-]", "");
        String line = hour + "," + scenario + "," + seconds + "," + ended;
        log("USAGE " + line);
        try {
            File dir = usageFile.toAbsolutePath().getParent().toFile();
            dir.mkdirs();
            boolean fresh = !Files.exists(usageFile);
            Files.writeString(usageFile, (fresh ? "hour_utc,scenario,seconds,ended\n" : "") + line + "\n",
                    StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ex) {
            log("Could not write usage file: " + ex.getMessage());
        }
    }

    private static void log(String s) {
        System.out.println(ZonedDateTime.now(ZoneOffset.UTC).format(DateTimeFormatter.ISO_INSTANT) + " " + s);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String env(String name, String def) {
        String v = System.getenv(name);
        return v == null || v.isBlank() ? def : v;
    }

    private static int intEnv(String name, int def) {
        try {
            return Integer.parseInt(env(name, String.valueOf(def)).trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }
}

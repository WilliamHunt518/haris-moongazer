package server.controller;

import server.Simulator;
import server.strattac.StratTacEngine;
import server.strattac.StudyLogWriter;
import server.strattac.duo.DuoRooms;
import tool.GsonUtils;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.logging.FileHandler;

/**
 * Hosts the strategic/tactical drone study (StratTac) inside HARIS.
 *
 * A scenario turns it on with a "strattac" block; its "interface" block is handed to the browser, where the interface
 * configurator (web/studio) builds the strategic and tactical views from it. The engine runs on the server and is
 * advanced by the simulator's main loop, so every browser tab sees one authoritative state.
 */
public class StratTacController extends AbstractController {

    private volatile StratTacEngine engine;
    private volatile Map<String, Object> scenario;
    private StudyLogWriter studyLog;
    /** The duo game (Relay Rescue): the engine's two-role mode, with many games at once. Null in study mode. */
    private volatile DuoRooms duoRooms;

    public StratTacController(Simulator simulator) {
        super(simulator, StratTacController.class.getName());
    }

    @SuppressWarnings("unchecked")
    public void configure(Map<String, Object> scenario) {
        this.scenario = scenario;
        closeLog();
        closeRooms();
        Object st = scenario.get("strattac");
        Object dir = st instanceof Map<?, ?> m ? m.get("logDir") : null;
        if (!server.HostedMode.keepStudyLogs())
            dir = Boolean.FALSE;   // hosted demo: no study or game files
        if (st instanceof Map<?, ?> m && "duo".equals(m.get("mode"))) {
            // "logDir": false turns the files off; a string picks another directory
            Path duoDir = Boolean.FALSE.equals(dir) ? null : Path.of(dir instanceof String d && !d.isBlank() ? d : "log/duo");
            Object block = m.get("duo");
            this.engine = null;
            this.duoRooms = new DuoRooms(block instanceof Map<?, ?> b ? (Map<String, Object>) b : null, duoDir, duoResultsFile(m), LOGGER);
            this.duoRooms.chatModel = chatModel();
            LOGGER.info(String.format("%s; STCFG; StratTac duo mode configured", simulator.getState().getTime()));
            return;
        }
        this.engine = new StratTacEngine(scenario, LOGGER);
        // "logDir": false turns the files off; a string picks another directory
        if (!Boolean.FALSE.equals(dir)) {
            studyLog = new StudyLogWriter(Path.of(dir instanceof String d && !d.isBlank() ? d : "log/strattac"), LOGGER);
            engine.setStudyLog(studyLog);
        }
        LOGGER.info(String.format("%s; STCFG; StratTac study configured", simulator.getState().getTime()));
    }

    /**
     * Where finished duo games and end answers are kept (anonymous; the end-of-game comparison reads them back):
     * the HARIS_DUO_RESULTS environment variable, else the scenario's "resultsFile", else log/duo/results.jsonl.
     * A hosted demo keeps them only when HARIS_DUO_RESULTS names a file; "false" keeps them in memory only.
     */
    static Path duoResultsFile(Map<?, ?> st) {
        String env = System.getenv("HARIS_DUO_RESULTS");
        Object f = env != null && !env.isBlank() ? env : st.get("resultsFile");
        if (Boolean.FALSE.equals(f) || "false".equals(f)) return null;
        if (f instanceof String s && !s.isBlank()) return Path.of(s);
        return server.HostedMode.keepStudyLogs() ? Path.of("log/duo/results.jsonl") : null;
    }

    public boolean isEnabled() {
        return engine != null || duoRooms != null;
    }

    public void step(double dt) {
        StratTacEngine e = engine;
        if (e != null) e.step(dt);
        DuoRooms r = duoRooms;
        if (r != null) r.step(dt);
    }

    public void reset() {
        closeLog();
        closeRooms();
        engine = null;
        scenario = null;
    }

    @Override
    public void resetLogger(FileHandler fileHandler) {
        super.resetLogger(fileHandler);
    }

    /** What the browser needs to build its views: the scenario's strattac and interface blocks. */
    public String configJson() {
        Map<String, Object> s = scenario;
        Map<String, Object> out = new LinkedHashMap<>();
        if (s != null) {
            out.put("gameId", s.get("gameId"));
            out.put("strattac", s.get("strattac"));
            out.put("interface", s.get("interface"));
            DuoRooms r = duoRooms;
            out.put("mode", r != null ? "duo" : "study");
            out.put("rules", r != null ? r.rulesJson() : server.strattac.Params.rules());
        }
        out.put("enabled", s != null);
        return GsonUtils.toJson(out);
    }

    private void closeRooms() {
        DuoRooms r = duoRooms;
        duoRooms = null;
        if (r != null) r.closeAll();
    }

    private static server.strattac.duo.DuoChat.Model chat;
    private static boolean chatChecked;

    /** The chatting partner's model, made once per server from the environment; null without ANTHROPIC_API_KEY. */
    private static synchronized server.strattac.duo.DuoChat.Model chatModel() {
        if (!chatChecked) {
            chatChecked = true;
            try {
                chat = server.strattac.duo.ClaudeChat.fromEnv();
            } catch (RuntimeException | LinkageError e) {
                java.util.logging.Logger.getLogger(StratTacController.class.getName()).warning("Relay Rescue chat partner unavailable: " + e);
            }
        }
        return chat;
    }

    public DuoRooms getDuoRooms() {
        return duoRooms;
    }

    private void closeLog() {
        if (studyLog != null) studyLog.close();
        studyLog = null;
    }

    public StratTacEngine getEngine() {
        return engine;
    }
}

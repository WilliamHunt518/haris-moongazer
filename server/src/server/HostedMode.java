package server;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Hosted mode: the switch for running HARIS as a public online demo, where strangers reach the server.
 *
 * Turn it on with the environment variable {@code HARIS_HOSTED=1} (or {@code -Dharis.hosted=true}). It then
 * <ul>
 *   <li>refuses the endpoints that drive real drones or write files ({@link #BLOCKED_PATHS}),</li>
 *   <li>loads only the scenarios named in {@code HARIS_HOSTED_SCENARIOS} (comma-separated paths under
 *       web/scenarios/), or any scenario when that is unset,</li>
 *   <li>caps the simulation speed at {@link #HOSTED_MAX_SPEED}x,</li>
 *   <li>keeps no participant or study logs (no registerUser log file, no StratTac study files),</li>
 *   <li>turns off generated directory listings.</li>
 * </ul>
 * The scenario-name and participant-name checks apply in every mode, because both values end up in file paths.
 */
public final class HostedMode {
    public static final String ENV_VAR = "HARIS_HOSTED";
    public static final String SYS_PROP = "haris.hosted";
    public static final String SCENARIOS_ENV_VAR = "HARIS_HOSTED_SCENARIOS";
    public static final double HOSTED_MAX_SPEED = 4.0;

    /** Endpoints a visitor may not call in hosted mode: real-drone control, file writes and unused stubs. */
    public static final Set<String> BLOCKED_PATHS = Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(
            "/register", "/teleop", "/ardrone_pos", "/configjson", "/provdoc", "/logger")));

    private static final Pattern UNSAFE_NAME_CHARS = Pattern.compile("[^A-Za-z0-9_-]");
    private static final int MAX_NAME_LENGTH = 40;

    private static Boolean override = null;      // for tests
    private static Set<String> scenarioOverride = null;

    private HostedMode() {
    }

    public static boolean enabled() {
        if (override != null)
            return override;
        return isTrue(System.getenv(ENV_VAR)) || isTrue(System.getProperty(SYS_PROP));
    }

    private static boolean isTrue(String v) {
        return v != null && (v.equals("1") || v.equalsIgnoreCase("true") || v.equalsIgnoreCase("yes"));
    }

    /** Whether hosted mode refuses this request path. Always false outside hosted mode. */
    public static boolean isBlocked(String path) {
        if (!enabled() || path == null)
            return false;
        String p = path.length() > 1 && path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        return BLOCKED_PATHS.contains(p);
    }

    /**
     * Whether a scenario path (relative to web/scenarios/) may be loaded. Any mode: no parent-directory steps,
     * no absolute paths, .json only. Hosted mode with HARIS_HOSTED_SCENARIOS set: only the listed files.
     */
    public static boolean scenarioAllowed(String name) {
        if (name == null || name.isBlank())
            return false;
        String n = name.replace('\\', '/');
        if (n.startsWith("/") || n.contains(":") || n.contains("\0") || !n.endsWith(".json"))
            return false;
        for (String part : n.split("/"))
            if (part.equals("..") || part.equals("."))
                return false;
        if (!enabled())
            return true;
        Set<String> allowed = allowedScenarios();
        return allowed.isEmpty() || allowed.contains(n);
    }

    /** The hosted scenario allowlist; empty means every scenario is allowed. */
    public static Set<String> allowedScenarios() {
        if (scenarioOverride != null)
            return scenarioOverride;
        String v = System.getenv(SCENARIOS_ENV_VAR);
        Set<String> out = new LinkedHashSet<>();
        if (v != null)
            for (String s : v.split(","))
                if (!s.isBlank())
                    out.add(s.trim());
        return out;
    }

    /** A participant name made safe for a file name: letters, digits, '_' and '-', at most 40 characters. */
    public static String safeUserName(String raw) {
        String s = raw == null ? "" : UNSAFE_NAME_CHARS.matcher(raw).replaceAll("");
        if (s.length() > MAX_NAME_LENGTH)
            s = s.substring(0, MAX_NAME_LENGTH);
        return s.isEmpty() ? "participant" : s;
    }

    /** The highest simulation speed a visitor can set: lower in hosted mode. */
    public static double maxSpeed(double normalMax) {
        return enabled() ? Math.min(normalMax, HOSTED_MAX_SPEED) : normalMax;
    }

    /** Whether participant and study logs should be written (never in hosted mode). */
    public static boolean keepStudyLogs() {
        return !enabled();
    }

    // Test hooks
    static void setOverrideForTest(Boolean on, Set<String> scenarios) {
        override = on;
        scenarioOverride = scenarios;
    }
}

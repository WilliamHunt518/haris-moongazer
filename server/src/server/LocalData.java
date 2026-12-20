package server;

import java.io.File;
import java.util.Map;

/**
 * Scenario key {@code "localData"}: {@code {"file": ..., "help": ...}}. For scenarios that need files which are not in
 * the repository (a dataset or a model under its own terms). When {@code file} (a path under {@code web/}) is missing,
 * the operator sees {@code help} instead of the mission text, so a half-set-up scenario explains itself.
 */
final class LocalData {

    private LocalData() {
    }

    /** The text to show instead of the mission description, or null when nothing is missing. */
    static String notice(String webRoot, Object localData) {
        if (!(localData instanceof Map<?, ?> m) || !(m.get("file") instanceof String file))
            return null;
        if (new File(webRoot, file).isFile())
            return null;
        return m.get("help") instanceof String help ? help : "This scenario needs a file that is not here: web/" + file;
    }
}

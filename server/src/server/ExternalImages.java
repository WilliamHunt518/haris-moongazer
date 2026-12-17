package server;

import java.io.File;
import java.io.IOException;

/**
 * Scan images kept outside the repository, served under {@code images/<name>/}. Today there is one: the SARD demo
 * frames ({@code images/sard/}), which come from a 4.8 GB dataset and are built by tools/detect/prepare_sard.py
 * (see docs/sard-demo.md).
 *
 * <p>The folder is {@code HARIS_SARD_DIR} (environment) or {@code -Dharis.sardDir}; otherwise
 * {@code ../datasets/SARD/haris} relative to the server's working directory, which is where the script writes by
 * default. Nothing is served when the folder does not exist.</p>
 */
public final class ExternalImages {

    public static final String SARD_PREFIX = "/images/sard";

    private ExternalImages() {}

    /** The SARD image folder, or null when there is none. */
    public static File sardDir() {
        String p = System.getProperty("haris.sardDir");
        if (p == null || p.isBlank()) p = System.getenv("HARIS_SARD_DIR");
        if (p == null || p.isBlank()) p = "../datasets/SARD/haris";
        try {
            File f = new File(p).getCanonicalFile();
            return f.isDirectory() ? f : null;
        } catch (IOException e) {
            return null;
        }
    }

    /** Whether a request path is for the SARD folder. */
    public static boolean isSard(String path) {
        return path != null && (path.equals(SARD_PREFIX) || path.startsWith(SARD_PREFIX + "/"));
    }
}

package server;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** The "localData" scenario key: a missing file replaces the mission text with the set-up help. */
class LocalDataTest {

    @Test
    void showsHelpOnlyWhileTheFileIsMissing(@TempDir Path web) throws Exception {
        Map<String, Object> key = Map.of("file", "images/SARD/detections.json", "help", "Run the tool first");
        assertEquals("Run the tool first", LocalData.notice(web.toString(), key));
        Files.createDirectories(web.resolve("images/SARD"));
        Files.writeString(web.resolve("images/SARD/detections.json"), "{}");
        assertNull(LocalData.notice(web.toString(), key));
    }

    @Test
    void scenariosWithoutTheKeyAreUnaffected(@TempDir Path web) {
        assertNull(LocalData.notice(web.toString(), null));
        assertNull(LocalData.notice(web.toString(), Map.of("help", "no file named")));
        assertTrue(LocalData.notice(web.toString(), Map.of("file", "x.json")).contains("web/x.json"));
    }
}

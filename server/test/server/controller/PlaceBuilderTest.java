package server.controller;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** The server's side of building a place, with a few lines of Python standing in for tools/world/make_place.py. */
class PlaceBuilderTest {

    private static final String PYTHON = System.getProperty("os.name").startsWith("Windows") ? "python" : "python3";

    @TempDir
    File root;
    private File web;

    @BeforeEach
    void folders() throws IOException {
        tool.GsonUtils.create();
        web = new File(root, "server/web");
        assertTrue(new File(web, "terrain").mkdirs() && new File(root, "tools/world").mkdirs());
        Files.writeString(new File(web, "terrain/Common.geojson").toPath(), "{}");
        try {
            Assumptions.assumeTrue(new ProcessBuilder(PYTHON, "--version").start().waitFor() == 0, "needs Python");
        } catch (IOException | InterruptedException e) {
            Assumptions.abort("needs Python");
        }
    }

    private PlaceBuilder with(String script) throws IOException {
        Files.writeString(new File(root, "tools/world/make_place.py").toPath(), script);
        return new PlaceBuilder(web, List.of(PYTHON));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> finished(PlaceBuilder b) throws InterruptedException {
        for (int i = 0; i < 300; i++) {
            Map<String, Object> build = (Map<String, Object>) b.view().get("build");
            if (!"running".equals(build.get("state"))) return build;
            Thread.sleep(100);
        }
        return fail("still building after 30 seconds");
    }

    @Test
    void aBuildReportsItsStepsAndItsResult() throws Exception {
        PlaceBuilder b = with("""
                import json, os, sys
                name, web = sys.argv[1], sys.argv[sys.argv.index("--web") + 1]
                print("[1/4] Roads", flush=True)
                print("[4/4] Writing the scenario", flush=True)
                os.makedirs(os.path.join(web, "terrain", "places"))
                about = {"name": name, "at": sys.argv[sys.argv.index("--at") + 1], "across": sys.argv[sys.argv.index("--across") + 1], "scenario": "Place_%s.json" % name}
                json.dump(about, open(os.path.join(web, "terrain", "places", name + ".about.json"), "w"))
                print("DONE " + json.dumps(about), flush=True)
                """);
        b.start(Map.of("name", "Keswick", "lat", 54.599, "lng", -3.139, "across", 20.0));
        Map<String, Object> build = finished(b);
        assertEquals("done", build.get("state"), String.valueOf(build));
        assertEquals("20", ((Map<?, ?>) build.get("result")).get("across"));
        assertEquals(4, build.get("step"));
        assertEquals("54.599,-3.139", ((Map<?, ?>) build.get("result")).get("at"));
        Map<?, ?> place = (Map<?, ?>) ((List<?>) b.view().get("places")).get(0);
        assertEquals("Keswick", place.get("name"));
        assertEquals(false, place.get("in3d"), "its place.bin isn't there");
        assertNull(place.get("scenario"), "nor its scenario, so none is offered");
    }

    @Test
    void aFailureSaysWhatToDo() throws Exception {
        PlaceBuilder b = with("import no_such_module_here\n");
        b.start(Map.of("name", "Keswick", "lat", 54.599, "lng", -3.139));
        Map<String, Object> build = finished(b);
        assertEquals("failed", build.get("state"));
        assertTrue(String.valueOf(build.get("error")).contains("pip install -r tools/world/requirements.txt"), String.valueOf(build.get("error")));
        b.start(Map.of("name", "Keswick", "lat", 54.599, "lng", -3.139));   // and it can be tried again
        finished(b);
    }

    @Test
    void oneAtATimeAndOnlySensibleRequests() throws Exception {
        PlaceBuilder b = with("import time\ntime.sleep(3)\n");
        for (Map<String, Object> bad : List.<Map<String, Object>>of(Map.of("name", "../up", "lat", 1.0, "lng", 1.0), Map.of("name", "Common", "lat", 1.0, "lng", 1.0),
                Map.of("name", "Fine", "lat", 89.0, "lng", 1.0), Map.of("name", "Fine", "lng", 1.0), Map.of("name", "Fine", "lat", 1.0, "lng", 1.0, "across", 7.0), Map.of("name", "Fine", "lat", "1; rm", "lng", 1.0)))
            assertEquals(400, assertThrows(PlaceBuilder.Refused.class, () -> b.start(bad), String.valueOf(bad)).status);
        b.start(Map.of("name", "Fine", "lat", 1.0, "lng", 1.0));
        assertEquals(409, assertThrows(PlaceBuilder.Refused.class, () -> b.start(Map.of("name", "Other", "lat", 1.0, "lng", 1.0))).status);
        assertEquals("failed", finished(b).get("state"), "a script that ends without a result has failed");
    }

    @Test
    void withoutTheScriptItSaysSo() {
        PlaceBuilder b = new PlaceBuilder(web, List.of(PYTHON));
        assertEquals(false, b.view().get("available"));
        assertEquals(409, assertThrows(PlaceBuilder.Refused.class, () -> b.start(Map.of("name", "Fine", "lat", 1.0, "lng", 1.0))).status);
    }
}

package server.controller;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import server.Simulator;
import server.controller.CompanionController.Refused;
import server.model.Coordinate;
import server.model.agents.AgentReal;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Keeping a mission and watching it again: what the companion is told, and that a real drone in the air comes first. */
class ReplayControllerTest {

    private static final String HEAD = "{\"harisFlight\":1,\"name\":\"Made up\",\"started\":5,\"centre\":{\"lat\":10,\"lng\":20},\"terrain\":\"terrain/Somewhere.geojson\",\"targets\":[{\"id\":\"T1\",\"lat\":10,\"lng\":20,\"real\":true}]}\n";

    @TempDir
    Path folder;
    private Simulator sim;
    private ReplayController replay;
    private CompanionController companion;
    private long clock = 1_000_000;
    private String token;

    @BeforeAll
    static void json() {
        tool.GsonUtils.create();
    }

    @BeforeEach
    void start() throws Exception {
        sim = new Simulator();
        replay = new ReplayController(sim) {
            @Override
            long now() {
                return clock;
            }
        };
        Files.createDirectories(folder.resolve("flights"));
        Files.createDirectories(folder.resolve("paths"));
        replay.setFolders(folder.resolve("flights").toFile(), folder.resolve("paths").toFile(), folder.resolve("none").toFile());
        // The simulator's own controllers, with this replay in place of its own
        var field = Simulator.class.getDeclaredField("replayController");
        field.setAccessible(true);
        field.set(sim, replay);
        companion = sim.getCompanionController();
        token = (String) companion.connect(Map.of("protocol", 1, "name", "test")).get("token");
        Files.writeString(folder.resolve("flights/a.jsonl"), HEAD
                + "{\"t\":100,\"v\":{\"UAV-1\":[10,20,30,350,\"air\",false],\"Truck\":[10,20,0,90,\"ground\",false]}}\n"
                + "{\"t\":101,\"v\":{\"UAV-1\":[10.0001,20,40,10]}}\n"
                + "{\"t\":110,\"v\":{\"UAV-1\":[10.0005,20,40,10]},\"gone\":[\"Truck\"]}\n"
                + "{\"t\":120}\n"
                + "{\"t\":121,\"v\":{\"UAV-1\":[10.0005,");          // cut short, as when HARIS is stopped
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> vehicle(Map<String, Object> from, String id) {
        return ((List<Map<String, Object>>) from.get("vehicles")).stream().filter(v -> v.get("id").equals(id)).findFirst().orElse(null);
    }

    @Test
    void listsWhatCanBeReadAndNothingElse() throws Exception {
        Files.writeString(folder.resolve("flights/notes.jsonl"), "hello\n");
        Files.writeString(folder.resolve("paths/p.json"), "{\"drone\":\"Drone 1\",\"source\":\"live\",\"recordedAt\":9,\"points\":[[3,10,20,2],[4,10,20.0001,2],[5,10.0001,20.0001,3]]}");
        List<Map<String, Object>> list = replay.list();
        assertEquals(List.of("path/p.json", "flight/a.jsonl"), list.stream().map(m -> m.get("id")).toList());
        assertEquals(20.0, list.get(1).get("duration"));
        assertEquals(2, list.get(1).get("vehicles"));
        assertEquals(true, list.get(0).get("real"));
        assertEquals(false, list.get(1).get("real"));
    }

    @Test
    void aPathFlownWithTheRemotePointsTheWayItMoves() throws Exception {
        Files.writeString(folder.resolve("paths/p.json"), "{\"drone\":\"Drone 1\",\"points\":[[3,10,20,2],[4,10,20.0001,2],[5,10.0001,20.0001,3]]}");
        replay.open("path/p.json");
        replay.set(Map.of("playing", false, "t", 0.0));
        assertEquals(90, (double) vehicle(replay.status(), "Drone 1").get("heading"), 0.5);
        replay.set(Map.of("t", 2.0));
        Map<String, Object> v = vehicle(replay.status(), "Drone 1");
        assertEquals(0, (double) v.get("heading"), 0.5);
        assertEquals(3.0, v.get("height"));
    }

    @Test
    void movesAlongTheLineButNeverAcrossAGap() throws Exception {
        replay.open("flight/a.jsonl");
        replay.set(Map.of("playing", false, "t", 0.5));
        Map<String, Object> v = vehicle(replay.status(), "UAV-1");
        assertEquals(10.00005, (double) v.get("lat"), 1e-9);
        assertEquals(35.0, (double) v.get("height"), 1e-9);
        assertEquals(0.0, (double) v.get("heading"), 1e-9);          // from 350 to 10 the short way, through north
        replay.set(Map.of("t", 5.0));                                 // nine seconds with no position: it waits
        assertEquals(10.0001, (double) vehicle(replay.status(), "UAV-1").get("lat"), 1e-9);
        assertNotNull(vehicle(replay.status(), "Truck"));
        replay.set(Map.of("t", 10.0));
        assertEquals(10.0005, (double) vehicle(replay.status(), "UAV-1").get("lat"), 1e-9);
        assertNull(vehicle(replay.status(), "Truck"));                 // it left the mission
    }

    @Test
    void playsAtItsSpeedAndStopsAtTheEnd() throws Exception {
        replay.open("flight/a.jsonl");
        clock += 2000;
        assertEquals(2.0, (double) replay.status().get("t"), 1e-9);
        replay.set(Map.of("speed", 5.0));
        clock += 1000;
        assertEquals(7.0, (double) replay.status().get("t"), 1e-9);
        replay.set(Map.of("playing", false));
        clock += 60000;
        assertEquals(7.0, (double) replay.status().get("t"), 1e-9);
        replay.set(Map.of("playing", true));
        clock += 60000;
        assertEquals(20.0, (double) replay.status().get("t"), 1e-9);
        assertEquals(false, replay.status().get("playing"));
        assertThrows(Refused.class, () -> replay.set(Map.of("speed", 3.0)));
    }

    @Test
    @SuppressWarnings("unchecked")
    void theCompanionIsShownTheFlightAndThenTheMissionAgain() throws Exception {
        sim.getAgentController().addVirtualAgent(50, -1, 0);
        int mission = (int) companion.update(token).get("mission");
        assertEquals(1, ((List<?>) companion.update(token).get("vehicles")).size());
        replay.open("flight/a.jsonl");
        Map<String, Object> update = companion.update(token), world = companion.world(token);
        assertNotEquals(mission, update.get("mission"));
        assertEquals(update.get("mission"), world.get("mission"));
        assertEquals(2, ((List<?>) update.get("vehicles")).size());
        assertEquals(List.of(), update.get("scans"));
        assertEquals("Recorded: Made up", world.get("name"));
        assertEquals("terrain/Somewhere.geojson", world.get("terrain"));
        assertEquals(1, ((List<?>) world.get("targets")).size());
        List<Map<String, Object>> paths = (List<Map<String, Object>>) world.get("paths");
        assertEquals(List.of("UAV-1", "Truck"), paths.stream().map(p -> p.get("agent")).toList());
        List<Map<String, Object>> way = (List<Map<String, Object>>) paths.get(0).get("points");
        assertEquals(3, way.size());
        assertEquals(Map.of("lat", 10.0005, "lng", 20.0, "height", 40.0, "t", 10.0), way.get(2));
        assertNull(update.get("follow"));
        replay.set(Map.of("follow", "UAV-1"));
        assertEquals("UAV-1", companion.update(token).get("follow"));
        replay.set(Map.of("follow", "Nobody"));
        assertNull(companion.update(token).get("follow"));
        assertEquals(1, sim.getState().getAgents().stream().filter(a -> !(a instanceof server.model.agents.Hub)).count());     // the mission's own drone is as it was
        replay.close();
        Map<String, Object> after = companion.update(token);
        assertNotEquals(update.get("mission"), after.get("mission"));
        assertNull(after.get("recorded"));
        assertEquals(1, ((List<?>) after.get("vehicles")).size());
    }

    @Test
    void aRealDroneInTheAirKeepsTheView() throws Exception {
        AgentReal real = new AgentReal("Drone 1", new Coordinate(10, 20), "fake", "Fake", 3, 5);
        sim.getState().add(real);
        real.setFlightState("landed");
        replay.open("flight/a.jsonl");
        assertEquals(true, companion.update(token).get("recorded"));
        real.setFlightState("flying");
        Map<String, Object> update = companion.update(token);
        assertNull(update.get("recorded"));
        assertNotNull(vehicle(update, "Drone 1"));
        assertNull(replay.status().get("open"));
        assertEquals("Drone 1", replay.status().get("flying"));
        assertEquals(409, assertThrows(Refused.class, () -> replay.open("flight/a.jsonl")).status);
        real.setFlightState("landed");
        replay.open("flight/a.jsonl");
    }

    @Test
    void onlyAListedFileOpens() {
        for (String id : List.of("flight/../a.jsonl", "flight/b.jsonl", "a.jsonl", "path/../flights/a.jsonl", "null"))
            assertEquals(404, assertThrows(Refused.class, () -> replay.open(id)).status, id);
    }

    @Test
    void theRecorderWritesWhatTheReaderReads() throws Exception {
        FlightRecorder recorder = sim.getFlightRecorder();
        File flights = folder.resolve("kept").toFile();
        recorder.setFolder(flights);
        var drone = sim.getAgentController().addVirtualAgent(50, -1, 0);
        for (int i = 0; i <= 60; i++) {
            sim.getState().incrementTime(0.25);
            if (i >= 20 && i < 40) drone.setCoordinate(new Coordinate(50 + (i - 19) * 1e-5, -1));
            recorder.tick();
        }
        assertNotNull(recorder.writing());
        recorder.finish();
        File[] files = flights.listFiles();
        assertEquals(1, files.length);
        Recording r = Recording.read(files[0]);
        assertEquals(15.0, r.duration, 1e-9);
        Recording.Track track = r.tracks.values().iterator().next();
        assertEquals("air", track.kind);
        assertEquals(50.0, Recording.where(track, 3)[1], 1e-9);
        assertEquals(50.0002, Recording.where(track, 15)[1], 1e-9);
        assertEquals(CompanionController.DEFAULT_HEIGHT, Recording.where(track, 3)[3]);
        // A mission of a few seconds leaves nothing behind
        sim.getState().incrementTime(1);
        recorder.tick();
        sim.getState().incrementTime(1);
        recorder.tick();
        recorder.finish();
        assertEquals(1, flights.listFiles().length);
    }
}

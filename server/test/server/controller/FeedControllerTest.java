package server.controller;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Feed entries from scenarios and POST /feeds: kinds, defaults and unsafe URLs. */
class FeedControllerTest {

    @Test
    void fillsDefaultsAndGuessesKind() {
        Map<String, Object> f = FeedController.normalise(Map.of("src", "videos/feeds/feed-1.mp4", "agent", "UAV-1"), 3);
        assertEquals("feed-3", f.get("id"));
        assertEquals("file", f.get("kind"));
        assertEquals("UAV-1 camera", f.get("label"));
        assertEquals(false, f.get("simulated"));
        assertEquals("whep", FeedController.normalise(Map.of("src", "http://${host}:8889/live1/whep"), 1).get("kind"));
        assertEquals("hls", FeedController.normalise(Map.of("src", "http://cam:8888/live1/index.m3u8"), 1).get("kind"));
        assertEquals("mjpeg", FeedController.normalise(Map.of("src", "http://ros:8080/stream?topic=/cam"), 1).get("kind"));
    }

    @Test
    void dropsUnknownKeysAndCleansIds() {
        Map<String, Object> f = FeedController.normalise(Map.of("id", "a;b\nc", "src", "x.mp4", "evil", "1"), 1);
        assertEquals("a b c", f.get("id"));
        assertFalse(f.containsKey("evil"));
    }

    @Test
    void refusesUnsafeOrMissingSources() {
        assertNull(FeedController.normalise(Map.of(), 1));
        assertNull(FeedController.normalise(Map.of("src", "javascript:alert(1)"), 1));
        assertNull(FeedController.normalise(Map.of("src", "../../etc/passwd"), 1));
        assertNull(FeedController.normalise(Map.of("src", "/abs/path.mp4"), 1));
        assertNull(FeedController.normalise(Map.of("src", "http://x/\"onerror=1"), 1));
        assertNull(FeedController.normalise(Map.of("src", "x.mp4", "kind", "flash"), 1));
        Map<String, Object> f = FeedController.normalise(Map.of("src", "x.mp4", "detections", "javascript:1"), 1);
        assertFalse(f.containsKey("detections"));
    }
}

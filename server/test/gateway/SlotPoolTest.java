package gateway;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class SlotPoolTest {
    private final AtomicLong now = new AtomicLong(1_000_000);

    private SlotPool pool(int n) {
        SlotPool p = new SlotPool(n, 300_000, 1_800_000, 90_000, now::get);
        for (int i = 0; i < n; i++)
            p.ready(i);
        return p;
    }

    @Test
    void claimsUntilFullThenRefuses() {
        SlotPool p = pool(2);
        SlotPool.Slot a = p.claim(), b = p.claim();
        assertNotNull(a);
        assertNotNull(b);
        assertNotEquals(a.index, b.index);
        assertNull(p.claim());
        assertEquals(0, p.freeCount());
    }

    @Test
    void cookieFindsOnlyItsOwnSlot() {
        SlotPool p = pool(2);
        SlotPool.Slot a = p.claim();
        assertSame(a, p.lookup(SlotPool.cookieValue(a)));
        assertNull(p.lookup(a.index + ".wrong"));
        assertNull(p.lookup("9." + "x"));
        assertNull(p.lookup("garbage"));
        assertNull(p.lookup(null));
    }

    @Test
    void neverPlayedSessionsEndQuickly() {
        SlotPool p = pool(1);
        SlotPool.Slot a = p.claim();
        now.addAndGet(91_000);
        List<SlotPool.Ended> ended = p.expire();
        assertEquals(1, ended.size());
        assertEquals(SlotPool.EndReason.NEVER_PLAYED, ended.get(0).reason());
        assertNull(p.lookup(SlotPool.cookieValue(a)), "old cookie no longer works");
        assertNull(p.claim(), "slot waits for its simulator to restart");
        p.ready(0);
        assertNotNull(p.claim());
    }

    @Test
    void idleAndTimeLimit() {
        SlotPool p = pool(2);
        SlotPool.Slot a = p.claim(), b = p.claim();
        p.noteScenario(a, "ScoutingDemo.json");
        p.touch(a, true);
        p.touch(b, true);
        // b keeps playing, a goes quiet
        for (int i = 0; i < 6; i++) {
            now.addAndGet(60_000);
            p.touch(b, true);
        }
        List<SlotPool.Ended> ended = p.expire();
        assertEquals(1, ended.size());
        assertEquals(a.index, ended.get(0).slot());
        assertEquals(SlotPool.EndReason.IDLE, ended.get(0).reason());
        assertEquals("ScoutingDemo.json", ended.get(0).scenario());
        // b reaches 30 minutes even though active
        for (int i = 0; i < 25; i++) {
            now.addAndGet(60_000);
            p.touch(b, true);
        }
        ended = p.expire();
        assertEquals(1, ended.size());
        assertEquals(SlotPool.EndReason.TIME_LIMIT, ended.get(0).reason());
    }

    @Test
    void slotsStartUnavailableUntilReady() {
        SlotPool p = new SlotPool(1, 1, 1, 1, now::get);
        p.restarting(0);
        assertNull(p.claim());
        p.ready(0);
        assertNotNull(p.claim());
    }

    @Test
    void movingToTheSharedGameGivesTheSlotBack() {
        SlotPool p = pool(1);
        SlotPool.Slot a = p.claim();
        String cookie = SlotPool.cookieValue(a);
        SlotPool.Ended e = p.release(a);
        assertEquals(SlotPool.EndReason.SWITCHED, e.reason());
        assertNull(p.lookup(cookie));
        assertNull(p.release(a), "only once");
        assertNull(p.claim(), "not until its simulator has restarted");
        p.ready(a.index);
        assertNotNull(p.claim());
    }
}

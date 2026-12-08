package gateway;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.function.LongSupplier;

/**
 * The player slots and who holds them. Pure bookkeeping (no processes, no HTTP), so it can be unit tested.
 *
 * A visitor claims a free slot and gets a token for it. Each request carrying the token marks the slot as seen.
 * A slot is freed when its visitor has been idle for {@code idleMs}, has played for {@code maxMs}, or claimed it
 * but never polled the game within {@code claimMs} (a crawler or a closed tab).
 */
public class SlotPool {

    /** Why a session ended, for the anonymous usage counts. */
    public enum EndReason { IDLE, TIME_LIMIT, NEVER_PLAYED, SWITCHED }

    public static final class Slot {
        public final int index;
        String token;          // null when not held by a visitor
        boolean restarting;    // its simulator is being (re)started, so it cannot be claimed yet
        long claimedAt;
        long lastSeen;
        boolean played;        // the visitor's page has polled the game at least once
        String scenario;       // last scenario the visitor loaded, for the usage counts

        Slot(int index) {
            this.index = index;
        }

        public boolean isFree() {
            return token == null && !restarting;
        }

        public String scenario() {
            return scenario;
        }
    }

    /** A session that has just ended. */
    public record Ended(int slot, EndReason reason, long seconds, String scenario) {
    }

    private final List<Slot> slots = new ArrayList<>();
    private final long idleMs, maxMs, claimMs;
    private final LongSupplier clock;
    private final SecureRandom random = new SecureRandom();

    public SlotPool(int count, long idleMs, long maxMs, long claimMs, LongSupplier clock) {
        for (int i = 0; i < count; i++)
            slots.add(new Slot(i));
        this.idleMs = idleMs;
        this.maxMs = maxMs;
        this.claimMs = claimMs;
        this.clock = clock;
    }

    public int size() {
        return slots.size();
    }

    /** Claims a free slot, or returns null when all are taken. The cookie value is {@code <index>.<token>}. */
    public synchronized Slot claim() {
        for (Slot s : slots) {
            if (s.isFree()) {
                byte[] b = new byte[16];
                random.nextBytes(b);
                s.token = HexFormat.of().formatHex(b);
                s.claimedAt = s.lastSeen = clock.getAsLong();
                s.played = false;
                s.scenario = null;
                return s;
            }
        }
        return null;
    }

    public static String cookieValue(Slot s) {
        return s.index + "." + s.token;
    }

    /** The slot a cookie value holds, or null when it is missing, malformed or no longer valid. */
    public synchronized Slot lookup(String cookie) {
        if (cookie == null)
            return null;
        int dot = cookie.indexOf('.');
        if (dot <= 0)
            return null;
        int i;
        try {
            i = Integer.parseInt(cookie.substring(0, dot));
        } catch (NumberFormatException e) {
            return null;
        }
        if (i < 0 || i >= slots.size())
            return null;
        Slot s = slots.get(i);
        String token = cookie.substring(dot + 1);
        return s.token != null && constantTimeEquals(s.token, token) ? s : null;
    }

    /** Marks a request from the slot's visitor. {@code gamePoll} is true for the game's state polls. */
    public synchronized void touch(Slot s, boolean gamePoll) {
        s.lastSeen = clock.getAsLong();
        if (gamePoll)
            s.played = true;
    }

    public synchronized void noteScenario(Slot s, String scenario) {
        s.scenario = scenario;
    }

    /** Frees every slot whose session has ended and returns them, so the caller can restart their simulators. */
    public synchronized List<Ended> expire() {
        long now = clock.getAsLong();
        List<Ended> out = new ArrayList<>();
        for (Slot s : slots) {
            if (s.token == null)
                continue;
            EndReason r = null;
            if (!s.played && now - s.claimedAt >= claimMs)
                r = EndReason.NEVER_PLAYED;
            else if (now - s.claimedAt >= maxMs)
                r = EndReason.TIME_LIMIT;
            else if (now - s.lastSeen >= idleMs)
                r = EndReason.IDLE;
            if (r != null) {
                out.add(new Ended(s.index, r, (now - s.claimedAt) / 1000, s.scenario));
                s.token = null;
                s.restarting = true;   // until the caller has a fresh simulator running: see ready()
            }
        }
        return out;
    }

    /**
     * Ends a visitor's session at once (they moved to the shared two-player game), so the slot can be restarted
     * for someone else. Returns null when the slot is no longer theirs.
     */
    public synchronized Ended release(Slot s) {
        if (s.token == null)
            return null;
        long now = clock.getAsLong();
        Ended e = new Ended(s.index, EndReason.SWITCHED, (now - s.claimedAt) / 1000, s.scenario);
        s.token = null;
        s.restarting = true;   // until the caller has a fresh simulator running: see ready()
        return e;
    }

    /** Marks a slot as unavailable while its simulator (re)starts. */
    public synchronized void restarting(int index) {
        Slot s = slots.get(index);
        s.token = null;
        s.restarting = true;
    }

    /** A slot's simulator is up again, so it can be claimed. */
    public synchronized void ready(int index) {
        slots.get(index).restarting = false;
    }

    public synchronized boolean isRestarting(int index) {
        return slots.get(index).restarting;
    }

    public synchronized int freeCount() {
        int n = 0;
        for (Slot s : slots)
            if (s.isFree())
                n++;
        return n;
    }

    /** Seconds left in this session before the time limit. */
    public synchronized long secondsLeft(Slot s) {
        return Math.max(0, (s.claimedAt + maxMs - clock.getAsLong()) / 1000);
    }

    private static boolean constantTimeEquals(String a, String b) {
        if (a.length() != b.length())
            return false;
        int d = 0;
        for (int i = 0; i < a.length(); i++)
            d |= a.charAt(i) ^ b.charAt(i);
        return d == 0;
    }
}

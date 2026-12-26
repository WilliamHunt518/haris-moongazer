package server.handover;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * One operator over a mountain search that agents run, seat by seat (docs/handover.md).
 *
 * Every seat (the sectors, the image analyst, the pilot) is run by an agent until the operator takes it. While the
 * operator has it, the agent keeps a record of the plan: the orders, what they depend on, what was asked for, and what
 * the operator seems to be going by. When the seat comes back the agent carries that plan on, and calls when it can't.
 *
 * This class knows nothing of the rest of HARIS, so that whole missions can be run without a server
 * ({@link HandoverRuns}). Positions are in metres east and north of the middle of the place, heights in metres above
 * the ground. Its methods are called from the simulation loop and from requests, hence synchronized.
 */
public final class HandoverEngine implements Intent.World {
    /** How the agent carries on with a plan it was handed: not at all, its orders only, or its pattern too. */
    public static final List<String> KEEP_UP = List.of("resume", "orders", "infer");
    /** When it calls the operator about their plan: never, when something the plan needs fails, or before every step of its own. */
    public static final List<String> CALLING = List.of("never", "failed", "always");

    static final double SPEED = 12, HELI_SPEED = 45, CLIMB = 3;
    static final double LANE = 40, SWATH = 26, CELL = 20;
    static final double ENDURANCE = 1500, CHARGE = 90;       // seconds in the air, and to charge
    static final double LOW = 0.12, RELAY_LOW = 0.2;
    static final double DONE = 0.9;                          // the share of an area seen that counts as searched
    static final double QUIET = 45;                          // seconds without an action before the agent offers to take over
    static final double PILOT_MEMORY = 90;                   // seconds of flying the agent goes by

    /** A refusal that the page shows to the operator. */
    public static final class Refused extends RuntimeException {
        public Refused(String why) {
            super(why);
        }
    }

    public static final class Area {
        public final String id, name, sector;
        public final double west, south, east, north;
        public double prior;
        double height;
        final int across, down;
        final boolean[] seen;
        int seenCount;
        boolean shadow;          // no link to the hub from here without a relay

        Area(String id, String name, String sector, double west, double south, double east, double north, double prior) {
            this.id = id;
            this.name = name;
            this.sector = sector;
            this.west = west;
            this.south = south;
            this.east = east;
            this.north = north;
            this.prior = prior;
            across = Math.max(1, (int) Math.round((east - west) / CELL));
            down = Math.max(1, (int) Math.round((north - south) / CELL));
            seen = new boolean[across * down];
        }

        public double x() { return (west + east) / 2; }
        public double y() { return (south + north) / 2; }
        double cellX(int i) { return west + (i % across + 0.5) * (east - west) / across; }
        double cellY(int i) { return north - (i / across + 0.5) * (north - south) / down; }
        public double coverage() { return (double) seenCount / seen.length; }

        void see(double x, double y) {
            if (x < west - SWATH || x > east + SWATH || y < south - SWATH || y > north + SWATH) return;
            for (int i = 0; i < seen.length; i++)
                if (!seen[i] && Math.hypot(cellX(i) - x, cellY(i) - y) <= SWATH) {
                    seen[i] = true;
                    seenCount++;
                }
        }
    }

    /** Something a drone is to do. */
    public static final class Order {
        public final int id;
        public final String kind;         // search, relay, look (closer, at a picture), box or line (finish what the pilot flew)
        public final String by;           // operator or agent
        public Area area;
        double x, y, height;
        List<double[]> route;             // for box and line
        Picture picture;
        public String status = "waiting"; // doing, done, dropped
        String why = "";

        Order(int id, String kind, String by, double height) {
            this.id = id;
            this.kind = kind;
            this.by = by;
            this.height = height;
        }

        public boolean open() { return "waiting".equals(status) || "doing".equals(status); }
    }

    public static final class Drone {
        public final String id;
        public final int number;
        public String sector;
        final String home;                // the sector it started in
        public double x, y, h, heading, battery;
        double vx, vy;
        final Deque<Order> queue = new ArrayDeque<>();
        public Order doing;
        final Deque<double[]> path = new ArrayDeque<>();
        boolean linked = true, waiting, returning, hand;
        double chargeUntil = -1;
        final Deque<double[]> track = new ArrayDeque<>();     // time, x, y, height; one a second

        Drone(String id, int number, String sector, double x, double y, double battery) {
            this.id = id;
            this.number = number;
            this.sector = home = sector;
            this.x = x;
            this.y = y;
            this.battery = battery;
        }

        boolean relaying() { return doing != null && "relay".equals(doing.kind); }
        boolean away() { return returning || chargeUntil >= 0; }
    }

    /** Something warm on the ground: a walker, or something that looks like one from above. */
    static final class Hidden {
        String kind;                      // walker, sheep, rock, rucksack
        double x, y, score, close;        // how sure the detector is from search height, and from near
        boolean pictured, reached;
    }

    public static final class Picture {
        public final int id;
        final Hidden of;
        final String drone;
        final double x, y, at;
        double score;
        boolean near;
        public String status = "new";     // looking (a closer look is asked for), dismissed, clue, find, confirmed
        boolean byOperator, asked;        // the operator judged it; the operator asked for the closer look

        Picture(int id, Hidden of, String drone, double x, double y, double at) {
            this.id = id;
            this.of = of;
            this.drone = drone;
            this.x = x;
            this.y = y;
            this.at = at;
            this.score = of.score;
        }
    }

    static final class Option {
        final String label, effect;
        final Runnable act;

        Option(String label, String effect, Runnable act) {
            this.label = label;
            this.effect = effect;
            this.act = act;
        }
    }

    /** A question to the operator: a decision only they make, or a plan of theirs that can't go on as it is. */
    static final class Call {
        final int id;
        final String kind, seat, text, why, key;
        final double at;
        final List<Option> options;

        Call(int id, String kind, String seat, String key, String text, String why, double at, List<Option> options) {
            this.id = id;
            this.kind = kind;
            this.seat = seat;
            this.key = key;
            this.text = text;
            this.why = why;
            this.at = at;
            this.options = options;
        }
    }

    /** The operator's plan for a seat, kept while they are in it and carried on after. */
    public static final class Plan {
        public final List<Order> orders = new ArrayList<>();
        public final Intent intent = new Intent();
        final List<String> notes = new ArrayList<>();
        boolean returned, finished, handsOff;     // back with the agent; nothing left of it; the operator said to go its own way
        Order relay;
        Area last;                                // the area the agent took last on this plan
        String read = "";                         // for the pilot: what the agent made of the flying
    }

    public static final class Seat {
        public final String id, name;
        public String holder = "agent";           // briefing (the agent still runs it), operator
        public Plan plan;
        double lastAct, since, lastVisit = -1;

        Seat(String id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    private record Line(double at, String seat, String who, String text) {}

    /** An area the agent took by its own choice, for {@link HandoverRuns}. */
    public record Choice(String sector, Area area, String by) {}

    private final Ground ground;
    private final Map<String, Area> areas = new LinkedHashMap<>();
    private final Map<String, Seat> seats = new LinkedHashMap<>();
    private final List<Drone> drones = new ArrayList<>();
    private final List<Hidden> hidden = new ArrayList<>();
    private final List<Picture> pictures = new ArrayList<>();
    private final List<Call> calls = new ArrayList<>();
    private final List<Line> feed = new ArrayList<>();
    private final List<Choice> choices = new ArrayList<>();
    private final List<Area> begun = new ArrayList<>();       // in the order in which they were first gone to
    private final Map<String, double[]> relayPoints = new LinkedHashMap<>();
    private final List<double[]> ridge = new ArrayList<>();
    private final double[] base, clue;
    private final double height;
    private final Drone helicopter;
    private Hidden heading;                       // where the helicopter is going
    private double heliWait = -1;
    private String keepUp, calling, operatorSeat, pilotDrone;
    private double time, nextSecond, nudgeAt = -1, analystAt, overAt = -1;
    private int ids;
    private Consumer<String> log = s -> {};

    /** @param config the scenario's "handover" block; @param droneIds HARIS's names for the drones, in the block's order, then the helicopter's */
    public HandoverEngine(Map<?, ?> config, Ground ground, List<String> droneIds) {
        this.ground = ground;
        keepUp = one(KEEP_UP, config.get("keepUp"), "infer");
        calling = one(CALLING, config.get("calling"), "failed");
        height = num(config.get("height"), 40);
        base = point(config.get("base"));
        clue = point(config.get("clue"));
        for (Object p : list(config.get("ridge"))) ridge.add(point(p));
        for (Object o : list(config.get("sectors"))) {
            Map<?, ?> s = (Map<?, ?>) o;
            String id = String.valueOf(s.get("id"));
            seats.put(id, new Seat(id, String.valueOf(s.get("name"))));
            if (s.get("relay") != null) relayPoints.put(id, point(s.get("relay")));
            for (Object a : list(s.get("areas"))) {
                Map<?, ?> m = (Map<?, ?>) a;
                List<?> r = list(m.get("box"));
                Area area = new Area(String.valueOf(m.get("id")), String.valueOf(m.get("name")), id, num(r.get(0), 0), num(r.get(1), 0), num(r.get(2), 0), num(r.get(3), 0), num(m.get("likely"), 0.1));
                area.height = ground.at(area.x(), area.y());
                area.shadow = !ground.clear(base[0], base[1], 4, area.x(), area.y(), height);
                areas.put(area.id, area);
            }
        }
        seats.put("analyst", new Seat("analyst", "Image analyst"));
        seats.put("pilot", new Seat("pilot", "Pilot"));
        int n = 0;
        for (Object o : list(config.get("drones"))) {
            Map<?, ?> d = (Map<?, ?>) o;
            drones.add(new Drone(droneIds.get(n), ++n, String.valueOf(d.get("sector")), base[0] + n * 9 - 30, base[1] - 12, num(d.get("battery"), 1)));
        }
        helicopter = droneIds.size() > n ? new Drone(droneIds.get(n), 0, null, base[0], base[1] + 30, 1) : null;
        for (Object o : list(config.get("hidden"))) {
            Map<?, ?> m = (Map<?, ?>) o;
            Hidden h = new Hidden();
            h.kind = String.valueOf(m.get("kind"));
            h.x = num(list(m.get("at")).get(0), 0);
            h.y = num(list(m.get("at")).get(1), 0);
            h.score = num(m.get("score"), 0.5);
            h.close = num(m.get("close"), "walker".equals(h.kind) ? 0.95 : 0.1);
            hidden.add(h);
        }
        say(null, "agent", "Search begins. The agents have every seat.");
    }

    public void log(Consumer<String> log) {
        this.log = log;
    }

    // ----- The clock -----

    public synchronized void step(double dt) {
        time += dt;
        for (Drone d : drones) move(d, dt);
        if (helicopter != null) fly(helicopter, dt);
        if (time >= nextSecond) {
            nextSecond = time + 1;
            links();
            for (Drone d : drones) {
                d.track.add(new double[]{time, d.x, d.y, d.h});
                while (d.track.size() > PILOT_MEMORY + 1) d.track.poll();
            }
            for (Seat s : seats.values()) if (relayable(s.id)) run(s);
            lend();
            analyse();
            nudge();
        }
    }

    private void move(Drone d, double dt) {
        d.battery = d.chargeUntil >= 0 ? d.battery : Math.max(0, d.battery - dt / ENDURANCE);
        if (d.hand) {
            look(d);
            return;
        }
        d.vx = d.vy = 0;
        if (d.chargeUntil >= 0) {
            d.h = Math.max(0, d.h - CLIMB * dt);
            if (time >= d.chargeUntil) {
                d.battery = 1;
                d.chargeUntil = -1;
                say(d.sector, "agent", name(d) + " is charged and back in the search.");
            }
            return;
        }
        if (!d.returning && d.battery < LOW) goHome(d);
        if (d.doing == null && !d.returning) next(d);
        // A hollow out of the hub's sight: a little higher will do. Behind the ridge it won't, and it waits for a relay
        if (d.waiting && !d.linked && d.doing != null && (d.doing.area == null || !d.doing.area.shadow)) d.doing.height = Math.min(85, Math.max(d.doing.height, d.h + 2));
        double aim = d.returning ? height + 20 : d.doing != null ? d.doing.height : height;
        d.h += Math.max(-CLIMB * dt, Math.min(CLIMB * dt, aim - d.h));
        // Without a link nothing it sees comes back, so it waits where it is
        d.waiting = d.doing != null && !d.linked && !"relay".equals(d.doing.kind) && !d.returning && inPlace(d);
        if (!d.waiting) {
            double left = SPEED * dt;
            while (left > 0 && !d.path.isEmpty()) {
                double[] to = d.path.peek();
                double dx = to[0] - d.x, dy = to[1] - d.y, far = Math.hypot(dx, dy);
                if (far > 0.01) {
                    d.heading = Math.toDegrees(Math.atan2(dx, dy));
                    d.vx = dx / far * SPEED;
                    d.vy = dy / far * SPEED;
                }
                double go = Math.min(left, far);
                if (far > 0) {
                    d.x += dx / far * go;
                    d.y += dy / far * go;
                }
                left -= go;
                if (go >= far - 1e-6) d.path.poll(); else break;
            }
            look(d);
        }
        if (d.path.isEmpty()) arrived(d);
    }

    /** Whether it has come to where its order is carried out. On the way there it needs no link. */
    private boolean inPlace(Drone d) {
        Order o = d.doing;
        if (o.area != null) return d.x > o.area.west - 40 && d.x < o.area.east + 40 && d.y > o.area.south - 40 && d.y < o.area.north + 40;
        return Math.hypot(d.x - o.x, d.y - o.y) < 60 || o.route != null;
    }

    private void arrived(Drone d) {
        if (d.returning) {
            d.returning = false;
            d.chargeUntil = time + CHARGE;
            return;
        }
        Order o = d.doing;
        if (o == null || "relay".equals(o.kind)) return;
        o.status = "done";
        d.doing = null;
        if (o.area != null) say(o.area.sector, "agent", name(d) + " finished " + o.area.name + ", " + percent(o.area.coverage()) + " seen.");
        if ("look".equals(o.kind)) looked(o.picture, d);
        if ("box".equals(o.kind) || "line".equals(o.kind)) {
            say("pilot", "agent", name(d) + " finished what you were flying.");
            Plan p = seats.get("pilot").plan;
            if (p != null) p.finished = true;
        }
        log.accept(String.format("HODONE; Order carried out (order, kind, drone, area); %s; %s; %s; %s;", o.id, o.kind, d.id, o.area == null ? "" : o.area.id));
    }

    private void goHome(Drone d) {
        boolean relay = d.relaying();
        if (d.doing != null) putBack(d);
        d.returning = true;
        d.path.clear();
        d.path.add(new double[]{base[0] + d.number * 9 - 30, base[1] - 12});
        say(d.sector, "agent", name(d) + (relay ? " leaves the relay to charge." : " goes to charge."));
    }

    /** What it was doing waits at the front of its queue. */
    private void putBack(Drone d) {
        d.doing.status = "waiting";
        d.queue.addFirst(d.doing);
        d.doing = null;
        d.path.clear();
    }

    private void next(Drone d) {
        while (!d.queue.isEmpty()) {
            Order o = d.queue.poll();
            if (!"waiting".equals(o.status)) continue;
            if ("search".equals(o.kind) && o.area.coverage() >= DONE) {
                o.status = "done";
                continue;
            }
            start(d, o);
            return;
        }
    }

    private void start(Drone d, Order o) {
        o.status = "doing";
        d.doing = o;
        d.path.clear();
        switch (o.kind) {
            case "search" -> {
                if (!begun.contains(o.area)) begun.add(o.area);
                d.path.addAll(lanes(o.area.west, o.area.south, o.area.east, o.area.north, d.x, d.y, o.area));
            }
            case "look" -> {
                for (int i = 0; i <= 8; i++) d.path.add(new double[]{o.x + 18 * Math.sin(i * Math.PI / 4), o.y + 18 * Math.cos(i * Math.PI / 4)});
            }
            case "relay" -> d.path.add(new double[]{o.x, o.y});
            default -> d.path.addAll(o.route);
        }
    }

    /** Lanes along the longer side, from the corner nearest to the drone, leaving out those that have been seen. */
    private static List<double[]> lanes(double west, double south, double east, double north, double x, double y, Area area) {
        boolean flat = east - west >= north - south;
        double wide = flat ? north - south : east - west;
        int n = Math.max(1, (int) Math.ceil(wide / LANE));
        boolean fromEnd = flat ? Math.abs(y - north) < Math.abs(y - south) : Math.abs(x - east) < Math.abs(x - west);
        boolean back = flat ? Math.abs(x - east) < Math.abs(x - west) : Math.abs(y - north) < Math.abs(y - south);
        double a1 = (flat ? west : south) + 12, a2 = (flat ? east : north) - 12;
        List<double[]> path = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            double across = (flat ? south : west) + (fromEnd ? n - i - 0.5 : i + 0.5) * wide / n;
            if (area != null && !anythingLeft(area, across, wide / n / 2, flat)) continue;
            double[] p = flat ? new double[]{a1, across} : new double[]{across, a1}, q = flat ? new double[]{a2, across} : new double[]{across, a2};
            path.add(back ? q : p);
            path.add(back ? p : q);
            back = !back;
        }
        return path;
    }

    private static boolean anythingLeft(Area a, double across, double half, boolean flat) {
        for (int i = 0; i < a.seen.length; i++)
            if (!a.seen[i] && Math.abs((flat ? a.cellY(i) : a.cellX(i)) - across) <= half) return true;
        return false;
    }

    /** What the drone's camera sees, when it is low enough and the picture gets through. */
    private void look(Drone d) {
        if (!d.linked || d.returning || d.h < 5 || d.h > 90 || d.doing != null && !d.hand && "relay".equals(d.doing.kind)) return;
        for (Area a : areas.values()) a.see(d.x, d.y);
        for (Hidden h : hidden)
            if (!h.pictured && Math.hypot(h.x - d.x, h.y - d.y) < 30) {
                h.pictured = true;
                Picture p = new Picture(pictures.size() + 1, h, d.id, h.x, h.y, time);
                pictures.add(p);
                say("analyst", "agent", name(d) + " sees something warm " + where(h.x, h.y) + ".");
                log.accept(String.format("HOPIC; Something warm in a drone's picture (picture, drone, x, y, detector); %d; %s; %.0f; %.0f; %.2f;", p.id, d.id, h.x, h.y, p.score));
            }
    }

    private void links() {
        for (Drone d : drones) d.linked = ground.clear(base[0], base[1], 4, d.x, d.y, Math.max(2, d.h));
        for (Drone d : drones)
            if (!d.linked)
                for (Drone r : drones)
                    if (r != d && r.relaying() && r.path.isEmpty() && ground.clear(base[0], base[1], 4, r.x, r.y, r.h) && ground.clear(r.x, r.y, r.h, d.x, d.y, Math.max(2, d.h))) d.linked = true;
    }

    // ----- The sector agents -----

    private boolean relayable(String seat) {
        return !"analyst".equals(seat) && !"pilot".equals(seat);
    }

    private List<Drone> in(String sector) {
        return drones.stream().filter(d -> sector.equals(d.sector)).toList();
    }

    private boolean ordered(Area a) {
        for (Drone d : drones) {
            if (d.doing != null && d.doing.area == a) return true;
            for (Order o : d.queue) if (o.area == a && o.open()) return true;
        }
        return false;
    }

    /** Areas of a sector that aren't searched and that nobody has been told to search. */
    private List<Area> open(String sector) {
        return areas.values().stream().filter(a -> a.sector.equals(sector) && a.coverage() < DONE && !ordered(a)).toList();
    }

    private boolean carriesPlan(Seat s) {
        return s.plan != null && s.plan.returned && !s.plan.finished && "agent".equals(s.holder);
    }

    private void run(Seat s) {
        relays(s);
        if ("operator".equals(s.holder)) return;
        Plan p = carriesPlan(s) ? s.plan : null;
        for (Drone d : in(s.id)) {
            if (d.hand || d.away() || d.doing != null || !d.queue.isEmpty()) continue;
            if (d.battery < LOW + 0.08) {        // too little left for another area
                goHome(d);
                continue;
            }
            // Orders of the operator's that another drone can't get to now, or, when it knows what they are for, isn't at yet
            Order stuck = p == null ? null : p.orders.stream().filter(o -> "waiting".equals(o.status) && "search".equals(o.kind) && (!beingHeld(o) || "infer".equals(keepUp))).findFirst().orElse(null);
            if (stuck != null) {
                for (Drone other : drones) other.queue.remove(stuck);
                d.queue.add(stuck);
                continue;
            }
            List<Area> open = open(s.id);
            if (open.isEmpty()) {
                if (p != null && in(s.id).stream().allMatch(e -> e.doing == null || e.relaying())) finishPlan(s, "The plan for " + s.name + " is finished.");
                continue;
            }
            if (p == null) {
                take(d, s, Intent.next("likely", open, null, this), "likeliest first", "agent");
            } else if (!"infer".equals(keepUp)) {
                // Only the orders were its to carry out
                if (p.orders.stream().noneMatch(Order::open)) finishPlan(s, "Your orders for " + s.name + " are done. I go by the likeliest areas from here.");
            } else if (p.intent.usable()) {
                Area a = Intent.next(p.intent.best(), open, lastPick(p), this);
                if ("always".equals(calling)) askFirst(s, p, d, a);
                else take(d, s, a, "your plan: " + Intent.PATTERNS.get(p.intent.best()), "plan");
            } else if ("never".equals(calling) || p.intent.picks() == 0) {
                finishPlan(s, "I go by the likeliest areas in " + s.name + " from here.");
            } else {
                askPattern(s, p);
            }
        }
    }

    private Area lastPick(Plan p) {
        return p.last != null ? p.last : p.intent.previous();
    }

    /** Whether the order is with a drone that is in the air and will get to it. */
    private boolean beingHeld(Order o) {
        for (Drone d : drones) if (d.queue.contains(o)) return !d.away() && !d.hand && !d.relaying();
        return false;
    }

    private void take(Drone d, Seat s, Area a, String why, String by) {
        Order o = new Order(++ids, "search", "agent", height);
        o.area = a;
        o.why = why;
        d.queue.add(o);
        choices.add(new Choice(s.id, a, by));
        if ("plan".equals(by)) s.plan.last = a;
        say(s.id, "agent", name(d) + " to " + a.name + " (" + why + ").");
        log.accept(String.format("HOAGENT; The agent picks an area (seat, drone, area, going by); %s; %s; %s; %s;", s.id, d.id, a.id, why));
    }

    private void finishPlan(Seat s, String text) {
        s.plan.finished = true;
        say(s.id, "agent", text);
        log.accept(String.format("HOPLANEND; The operator's plan is finished (seat); %s;", s.id));
    }

    private void askPattern(Seat s, Plan p) {
        List<Option> options = new ArrayList<>();
        for (String c : p.intent.candidates()) options.add(new Option(capital(Intent.PATTERNS.get(c)), "I carry on that way", () -> p.intent.tell(c)));
        options.add(new Option("Your own way", "I go by the likeliest areas", () -> finishPlan(s, "I go by the likeliest areas in " + s.name + " from here.")));
        call("doubt", s.id, "pattern", "Your orders for " + s.name + " are done. How should I go on?", "I can't tell how you were choosing the areas.", options);
    }

    private void askFirst(Seat s, Plan p, Drone d, Area a) {
        call("ask", s.id, "first", name(d) + " to " + a.name + " next?", "You were going " + Intent.PATTERNS.get(p.intent.best()) + ".", List.of(
                new Option("Yes", "Your plan goes on", () -> {
                    if (d.doing == null && d.queue.isEmpty() && !d.away()) take(d, s, a, "your plan: " + Intent.PATTERNS.get(p.intent.best()), "plan");
                }),
                new Option("Your own way", "I go by the likeliest areas", () -> finishPlan(s, "I go by the likeliest areas in " + s.name + " from here."))));
    }

    /** Whether something still to be searched in the sector needs a drone that passes the link on. */
    private boolean needsRelay(String sector) {
        for (Area a : areas.values()) if (a.sector.equals(sector) && a.shadow && a.coverage() < DONE) return true;
        return false;
    }

    private void relays(Seat s) {
        double[] point = relayPoints.get(s.id);
        if (point == null) return;
        List<Drone> mine = in(s.id);
        Drone relay = mine.stream().filter(d -> d.relaying() && !d.hand).findFirst().orElse(null);
        boolean needed = needsRelay(s.id);
        if (relay == null) {
            boolean coming = mine.stream().anyMatch(d -> !d.away() && d.queue.stream().anyMatch(o -> "relay".equals(o.kind) && o.open()));
            if (!needed || coming || open(s.id, "relay") || "operator".equals(s.holder)) return;
            Plan p = carriesPlan(s) ? s.plan : null;
            if (p != null && !"never".equals(calling) && p.relay != null && !"resume".equals(keepUp)) return;      // the call about it is out, or they wait
            Drone d = mine.stream().filter(e -> !e.away() && !e.hand).max(Comparator.comparingDouble(e -> (e.doing == null ? 1 : 0) + e.battery)).orElse(null);
            if (d != null) relay(d, point[0], point[1], "agent", s);
            return;
        }
        if (!needed) {
            relay.doing.status = "done";
            relay.doing = null;
            say(s.id, "agent", "Nothing left in " + s.name + " needs the relay. " + name(relay) + " is free.");
            return;
        }
        if (relay.battery > RELAY_LOW) {
            calls.removeIf(c -> c.seat.equals(s.id) && "relay".equals(c.key));
            return;
        }
        Drone from = relay;
        double x = relay.doing.x, y = relay.doing.y;
        boolean operators = "operator".equals(s.holder) || carriesPlan(s) && !"resume".equals(keepUp) && !"never".equals(calling);
        Drone own = mine.stream().filter(e -> e != from && !e.away() && !e.hand && e.battery > 0.4).max(Comparator.comparingDouble(e -> e.battery)).orElse(null);
        if (!operators) {
            if (own == null) return;
            relieve(from);
            relay(own, x, y, "agent", s);
            return;
        }
        List<Option> options = new ArrayList<>();
        Drone lent = drones.stream().filter(e -> !s.id.equals(e.sector) && !e.away() && !e.hand && !e.relaying() && e.battery > 0.4 && "agent".equals(seats.get(e.sector).holder)).max(Comparator.comparingDouble(e -> e.battery)).orElse(null);
        if (lent != null) options.add(new Option("Send " + name(lent) + " from " + seats.get(lent.sector).name, "Your plan goes on whole; " + seats.get(lent.sector).name + " has one drone fewer", () -> {
            release(lent);
            lent.sector = s.id;
            relay(lent, x, y, "operator", s);
            if (from.relaying()) relieve(from);
        }));
        if (own != null) options.add(new Option("Use " + name(own) + " from this sector", "Its area waits; the rest goes on", () -> {
            relay(own, x, y, "operator", s);
            if (from.relaying()) relieve(from);
        }));
        options.add(new Option("Wait for " + name(from), "The drones hold until it is charged, about 3 minutes", () -> {
            if (!from.relaying()) return;
            if (s.plan != null) s.plan.relay = from.doing;
            goHome(from);
        }));
        String left = s.plan == null ? "" : s.plan.orders.stream().filter(o -> o.open() && o.area != null && o.area.shadow).map(o -> o.area.name).distinct().reduce((a, b) -> a + " and " + b).orElse("");
        call("failed", s.id, "relay", name(from) + " must leave the relay in about " + Math.max(10, Math.round((from.battery - LOW) * ENDURANCE / 10) * 10) + " s.",
                left.isEmpty() ? "Your plan for " + s.name + " needs the link it holds." : "Your orders for " + left + " need the link it holds.", options);
    }

    /** Another takes the relay over, so it doesn't come back to it after charging. */
    private void relieve(Drone d) {
        stop(d);
        goHome(d);
    }

    private boolean open(String seat, String key) {
        return calls.stream().anyMatch(c -> c.seat.equals(seat) && c.key.equals(key));
    }

    private void relay(Drone d, double x, double y, String by, Seat s) {
        Order o = new Order(++ids, "relay", by, height + 15);
        o.x = x;
        o.y = y;
        // The agent's own errand is open again for others; an order of the operator's is kept
        d.queue.removeIf(q -> "agent".equals(q.by) && "search".equals(q.kind));
        if (d.doing != null) if ("agent".equals(d.doing.by) && "search".equals(d.doing.kind)) stop(d); else putBack(d);
        d.queue.addFirst(o);
        if ("operator".equals(by) && s.plan != null) {
            s.plan.relay = o;
            if (!s.plan.orders.contains(o)) s.plan.orders.add(o);
        }
        say(s.id, by, name(d) + " to the relay " + where(x, y) + ".");
    }

    /** Takes back what the agent had given a drone, before it goes to another sector. */
    private void release(Drone d) {
        if (d.doing != null) d.doing.status = "dropped";
        for (Order o : d.queue) o.status = "dropped";
        d.doing = null;
        d.queue.clear();
        d.path.clear();
    }

    /** Command: a sector with nothing left to do lends its drones to the one that has the most. */
    private void lend() {
        for (Drone d : drones) {
            if (d.sector == null || d.doing != null || !d.queue.isEmpty() || d.away() || d.hand || !open(d.sector).isEmpty() || !"agent".equals(seats.get(d.sector).holder) || carriesPlan(seats.get(d.sector))) continue;
            for (Seat s : seats.values())
                if (relayable(s.id) && !s.id.equals(d.sector) && open(s.id).size() > 1 && "agent".equals(s.holder)) {
                    say(null, "agent", "Command lends " + name(d) + " to " + s.name + ".");
                    d.sector = s.id;
                    return;
                }
        }
    }

    // ----- The analyst's agent -----

    private void analyse() {
        if ("operator".equals(seats.get("analyst").holder) || time < analystAt) return;
        for (Picture p : pictures) {
            if (!"new".equals(p.status) || time - p.at < 4) continue;
            analystAt = time + 4;
            judge(p, p.score >= 0.75 ? "walker" : p.near && "rucksack".equals(p.of.kind) ? "clue" : p.score < 0.35 || p.near ? "nothing" : "look", false);
            return;
        }
    }

    private void judge(Picture p, String verdict, boolean operator) {
        String who = operator ? "operator" : "agent";
        p.byOperator = operator;
        switch (verdict) {
            case "walker" -> {
                p.status = "find";
                find(p);
            }
            case "nothing" -> {
                p.status = "dismissed";
                say("analyst", who, "Picture " + p.id + " is not a walker" + (operator ? "." : " (" + percent(p.score) + ")."));
            }
            case "clue" -> {
                p.status = "clue";
                clue[0] = p.x;
                clue[1] = p.y;
                for (Area a : areas.values()) a.prior *= 0.6 + 1.4 * Math.exp(-Math.hypot(a.x() - p.x, a.y() - p.y) / 250);
                say("analyst", who, "Picture " + p.id + " is a clue: a rucksack " + where(p.x, p.y) + ". The areas near it are likelier now.");
            }
            case "look" -> {
                Drone d = drones.stream().filter(e -> !e.away() && !e.hand && !e.relaying()).min(Comparator.comparingDouble(e -> Math.hypot(e.x - p.x, e.y - p.y))).orElse(null);
                if (d == null) return;
                p.status = "looking";
                p.asked |= operator;
                Seat s = seats.get(d.sector);
                if ("operator".equals(s.holder) && !operator) {
                    call("request", s.id, "look" + p.id, "The analyst asks for a closer look at picture " + p.id + ". Send " + name(d) + "?", "The detector is " + percent(p.score) + " sure that it is a walker.", List.of(
                            new Option("Send it", name(d) + " takes its order up again after", () -> closer(d, p)),
                            new Option("Not now", "The analyst sets the picture aside", () -> p.status = "dismissed")));
                } else {
                    closer(d, p);
                    say("analyst", who, "Closer look at picture " + p.id + " asked of " + name(d) + ".");
                }
            }
            default -> throw new Refused("Not a verdict: " + verdict);
        }
        log.accept(String.format("HOJUDGE; A picture is judged (picture, by, verdict, what it is); %d; %s; %s; %s;", p.id, who, verdict, p.of.kind));
    }

    private void closer(Drone d, Picture p) {
        Order o = new Order(++ids, "look", "agent", 18);
        o.x = p.x;
        o.y = p.y;
        o.picture = p;
        if (d.doing != null) putBack(d);
        d.queue.addFirst(o);
    }

    private void looked(Picture p, Drone d) {
        p.near = true;
        p.score = p.of.close;
        p.status = "new";
        say("analyst", "agent", name(d) + " took a closer look at picture " + p.id + (p.asked ? ", as you asked." : "."));
    }

    private void find(Picture p) {
        call("decide", "analyst", "find" + p.id, "Picture " + p.id + " looks like a walker, " + where(p.x, p.y) + ". Send the helicopter?", "The detector is " + percent(p.score) + " sure" + (p.near ? ", after a closer look." : ", from search height."), List.of(
                new Option("Send it", "There is one helicopter; it is away until it is back", () -> {
                    p.status = "confirmed";
                    heading = p.of;
                    heliWait = -1;
                    if (helicopter != null) {
                        helicopter.path.clear();
                        helicopter.path.add(new double[]{p.x, p.y});
                    }
                }),
                new Option("Closer look first", "About a minute", () -> judge(p, "look", true)),
                new Option("Not a walker", "The picture is set aside", () -> judge(p, "nothing", true))));
    }

    private void fly(Drone d, double dt) {
        d.vx = d.vy = 0;
        double aim = d.path.isEmpty() ? heading != null ? 12 : 0 : 70;
        d.h += Math.max(-8 * dt, Math.min(8 * dt, aim - d.h));
        if (!d.path.isEmpty() && d.h > 15) {
            double[] to = d.path.peek();
            double dx = to[0] - d.x, dy = to[1] - d.y, far = Math.hypot(dx, dy), go = Math.min(far, HELI_SPEED * dt * Math.min(1, 0.25 + far / 200));
            if (far > 0.5) {
                d.heading = Math.toDegrees(Math.atan2(dx, dy));
                d.vx = dx / far * HELI_SPEED;
                d.vy = dy / far * HELI_SPEED;
                d.x += dx / far * go;
                d.y += dy / far * go;
            } else d.path.poll();
        } else if (d.path.isEmpty() && heading != null) {
            if (heliWait < 0) {
                heliWait = time + 30;
                heading.reached = true;
                say(null, "agent", "The helicopter has reached " + ("walker".equals(heading.kind) ? "a walker " : "the place: it was a " + heading.kind + " ") + where(heading.x, heading.y) + ".");
                log.accept(String.format("HOREACH; The helicopter is there (what, x, y); %s; %.0f; %.0f;", heading.kind, heading.x, heading.y));
                if (over()) {
                    overAt = time;
                    say(null, "agent", "Every walker has been reached, after " + clock(time) + ".");
                }
            } else if (time > heliWait) {
                heading = null;
                d.path.add(new double[]{base[0], base[1] + 30});
            }
        }
    }

    private boolean over() {
        return hidden.stream().noneMatch(h -> "walker".equals(h.kind) && !h.reached);
    }

    /** People seldom hand a seat back by themselves, so the agent offers to take it. */
    private void nudge() {
        if (operatorSeat == null || "pilot".equals(operatorSeat)) return;
        Seat s = seats.get(operatorSeat);
        if (!"operator".equals(s.holder) || time - s.lastAct < QUIET || nudgeAt >= s.lastAct) return;
        nudgeAt = time;
        call("nudge", s.id, "nudge", "Shall I take " + s.name + " back?", "You haven't changed anything there for " + Math.round(time - s.lastAct) + " s. I have your plan.", List.of(
                new Option("Yes, take it", "I carry your plan on", () -> { if ("operator".equals(s.holder)) back(s.id, null, null); }),
                new Option("I still have it", "", () -> s.lastAct = time)));
    }

    // ----- What the operator does -----

    public synchronized void settings(Object keepUp, Object calling) {
        this.keepUp = one(KEEP_UP, keepUp, this.keepUp);
        this.calling = one(CALLING, calling, this.calling);
        log.accept(String.format("HOSET; How the agents keep up, and when they call; %s; %s;", this.keepUp, this.calling));
    }

    private Seat seat(String id) {
        Seat s = seats.get(id);
        if (s == null) throw new Refused("There is no such seat");
        return s;
    }

    /** The operator asks to be brought up to speed. The agent goes on running the seat meanwhile. */
    public synchronized void brief(String id, String drone) {
        Seat s = seat(id);
        if (operatorSeat != null && !operatorSeat.equals(id)) {
            if ("operator".equals(seats.get(operatorSeat).holder)) throw new Refused("Hand back " + seats.get(operatorSeat).name + " first");
            seats.get(operatorSeat).holder = "agent";
        }
        if ("operator".equals(s.holder)) throw new Refused("You have " + s.name + " already");
        if ("pilot".equals(id)) pilotDrone = drone(drone).id;
        operatorSeat = id;
        s.holder = "briefing";
        log.accept(String.format("HOBRIEF; The operator asks for a briefing (seat, drone); %s; %s;", id, drone));
    }

    public synchronized void leaveBrief() {
        if (operatorSeat != null && "briefing".equals(seats.get(operatorSeat).holder)) {
            seats.get(operatorSeat).holder = "agent";
            operatorSeat = null;
        }
    }

    public synchronized void take(String id, String drone) {
        if (operatorSeat == null || !operatorSeat.equals(id) || drone != null && !drone.equals(pilotDrone)) brief(id, drone);
        Seat s = seat(id);
        if ("pilot".equals(id)) {
            Drone d = drone(pilotDrone);
            if (d.away()) throw new Refused(name(d) + " is on its way to charge");
            if (d.doing != null) putBack(d);
            d.path.clear();
            d.hand = true;
            d.track.clear();
        }
        Plan before = s.plan;
        s.plan = new Plan();
        // What is left of an earlier plan of theirs is still their plan
        if (before != null && !before.finished) before.orders.stream().filter(Order::open).forEach(s.plan.orders::add);
        s.holder = "operator";
        s.since = s.lastAct = time;
        calls.removeIf(c -> c.seat.equals(id) && ("doubt".equals(c.kind) || "ask".equals(c.kind)));
        say(id, "operator", "You have " + s.name + ("pilot".equals(id) ? ": " + name(drone(pilotDrone)) : "") + ".");
        log.accept(String.format("HOTAKE; The operator takes a seat (seat, drone); %s; %s;", id, "pilot".equals(id) ? pilotDrone : ""));
    }

    /** @param pattern which of Intent.PATTERNS the operator says they were going by, "own" for none of it, or null when they said nothing */
    public synchronized void back(String id, String pattern, String note) {
        Seat s = seat(id);
        if (!"operator".equals(s.holder)) throw new Refused("You don't have " + s.name);
        Plan p = s.plan;
        s.holder = "agent";
        s.lastVisit = time;
        operatorSeat = null;
        calls.removeIf(c -> "nudge".equals(c.kind));
        p.returned = true;
        if (note != null && !note.isBlank()) p.notes.add(note.strip());
        if (pattern != null) p.intent.tell(pattern);
        log.accept(String.format("HOBACK; The operator hands a seat back (seat, seconds held, pattern told, pattern read, how sure, keeping up); %s; %.0f; %s; %s; %.2f; %s;", id, time - s.since, pattern, p.intent.best(), p.intent.sure(), keepUp));
        if ("pilot".equals(id)) {
            landed(p);
        } else if ("analyst".equals(id)) {
            say(id, "agent", "I have the pictures. " + (pictures.stream().anyMatch(q -> q.asked && "looking".equals(q.status)) ? "I will bring back the closer looks you asked for." : "What you set aside stays set aside."));
            p.finished = pictures.stream().noneMatch(q -> q.asked && "looking".equals(q.status));
        } else if ("resume".equals(keepUp) || "own".equals(pattern)) {
            for (Order o : p.orders) if (o.open() && !"relay".equals(o.kind)) {
                o.status = "dropped";
                for (Drone d : drones) {
                    d.queue.remove(o);
                    if (d.doing == o) {
                        d.doing = null;
                        d.path.clear();
                    }
                }
            }
            p.finished = true;
            say(id, "agent", "I have " + s.name + ", and go by the likeliest areas.");
        } else {
            long left = p.orders.stream().filter(o -> o.open() && "search".equals(o.kind)).count();
            say(id, "agent", "I have " + s.name + ". " + (left == 0 ? "" : left == 1 ? "One of your orders is still to finish" : left + " of your orders are still to finish")
                    + (left > 0 ? "infer".equals(keepUp) && p.intent.usable() ? ", then on " + Intent.PATTERNS.get(p.intent.best()) + "." : "." : ""));
        }
    }

    private Drone drone(String id) {
        return drones.stream().filter(d -> d.id.equals(id)).findFirst().orElseThrow(() -> new Refused("There is no such drone"));
    }

    private Seat mine(Drone d) {
        Seat s = seats.get(d.sector);
        if (!"operator".equals(s.holder)) throw new Refused("Take " + s.name + " first");
        s.lastAct = time;
        return s;
    }

    /** Sends a drone to search an area: now, or after what it has already been told ({@code after}). */
    public synchronized void search(String drone, String area, boolean after) {
        Drone d = drone(drone);
        Seat s = mine(d);
        Area a = areas.get(area);
        if (a == null || !a.sector.equals(s.id)) throw new Refused("That area is not in " + s.name);
        if (d.away()) throw new Refused(name(d) + " is charging");
        List<Area> open = new ArrayList<>(open(s.id));
        if (!open.contains(a)) open.add(a);
        for (Drone e : drones) {                   // no two on the same area
            e.queue.removeIf(o -> o.area == a);
            if (e.doing != null && e.doing.area == a && e != d) stop(e);
        }
        if (!after) {
            // What the agent had lined up goes; what the operator had ordered stays behind this
            d.queue.removeIf(o -> "agent".equals(o.by) && "search".equals(o.kind));
            if (d.doing != null && "operator".equals(d.doing.by) && !"relay".equals(d.doing.kind)) putBack(d); else stop(d);
        } else if (d.doing != null && "agent".equals(d.doing.by) && "search".equals(d.doing.kind)) stop(d);
        Order o = new Order(++ids, "search", "operator", height);
        o.area = a;
        if (after) d.queue.add(o); else d.queue.addFirst(o);
        s.plan.orders.add(o);
        s.plan.intent.picked(a, open, this);
        say(s.id, "operator", name(d) + " to " + a.name + ".");
        log.accept(String.format("HOORDER; The operator orders a search (drone, area, after the others, pattern read, how sure); %s; %s; %s; %s; %.2f;", d.id, a.id, after, s.plan.intent.best(), s.plan.intent.sure()));
    }

    /** Puts a drone somewhere to pass the link on. */
    public synchronized void relay(String drone, double x, double y) {
        Drone d = drone(drone);
        Seat s = mine(d);
        if (d.away()) throw new Refused(name(d) + " is charging");
        if (!ground.clear(base[0], base[1], 4, x, y, height + 15)) throw new Refused("The hub can't see that spot, so it can't pass the link on");
        for (Drone e : in(s.id)) if (e != d && e.relaying()) stop(e);
        if (d.relaying()) stop(d);
        relay(d, x, y, "operator", s);
        log.accept(String.format("HORELAY; The operator places the relay (drone, x, y); %s; %.0f; %.0f;", d.id, x, y));
    }

    private void stop(Drone d) {
        if (d.doing != null) d.doing.status = "dropped";
        d.doing = null;
        d.path.clear();
    }

    public synchronized void judge(int picture, String verdict) {
        Seat s = seats.get("analyst");
        if (!"operator".equals(s.holder)) throw new Refused("Take the image analyst's seat first");
        s.lastAct = time;
        Picture p = pictures.stream().filter(q -> q.id == picture).findFirst().orElseThrow(() -> new Refused("There is no such picture"));
        if (!"new".equals(p.status) && !"dismissed".equals(p.status)) throw new Refused("That picture is being dealt with");
        judge(p, verdict, true);
    }

    public synchronized void answer(int call, int option) {
        Call c = calls.stream().filter(k -> k.id == call).findFirst().orElseThrow(() -> new Refused("That question is no longer open"));
        if (option < 0 || option >= c.options.size()) throw new Refused("There is no such answer");
        calls.remove(c);
        Option o = c.options.get(option);
        say(relayable(c.seat) || "analyst".equals(c.seat) ? c.seat : null, "operator", "You answered: " + o.label + ".");
        log.accept(String.format("HOANSWER; The operator answers (kind, seat, answer, seconds it waited); %s; %s; %s; %.0f;", c.kind, c.seat, o.label, time - c.at));
        o.act.run();
    }

    private void call(String kind, String seat, String key, String text, String why, List<Option> options) {
        if (open(seat, key)) return;
        calls.add(new Call(++ids, kind, seat, key, text, why, time, options));
        log.accept(String.format("HOCALL; The operator is asked (kind, seat, question); %s; %s; %s;", kind, seat, text));
    }

    // ----- The pilot's seat -----

    /** Where the drone flown by hand is, which HARIS works out. */
    public synchronized void flown(String id, double x, double y, double h, double heading) {
        Drone d = drone(id);
        d.vx = d.vy = 0;
        d.x = x;
        d.y = y;
        d.h = h;
        d.heading = heading;
    }

    public synchronized boolean byHand(String id) {
        return drone(id).hand;
    }

    /** The drone comes back: what was the pilot doing, and how does it go on? */
    private void landed(Plan p) {
        Drone d = drone(pilotDrone);
        d.hand = false;
        Order o = "infer".equals(keepUp) ? read(d, p) : null;
        if (o != null) {
            p.orders.add(o);
            start(d, o);
        } else {
            p.finished = true;
            if (p.read.isEmpty()) p.read = "It goes back to what it was doing.";
        }
        say("pilot", "agent", "I have " + name(d) + ". " + p.read);
        log.accept(String.format("HOREAD; What the agent made of the flying (drone, what); %s; %s;", d.id, p.read));
    }

    private Order read(Drone d, Plan p) {
        List<double[]> t = new ArrayList<>(d.track);
        double length = 0;
        for (int i = 1; i < t.size(); i++) length += Math.hypot(t.get(i)[1] - t.get(i - 1)[1], t.get(i)[2] - t.get(i - 1)[2]);
        if (length < 100) {
            p.read = "You hardly moved it, so it goes back to what it was doing.";
            return null;
        }
        double[] first = t.get(0), last = t.get(t.size() - 1);
        double net = Math.hypot(last[1] - first[1], last[2] - first[2]);
        if (net > 0.7 * length) {
            // Along the ridge: the ridge itself, moved over by how far off it the pilot kept
            double offX = 0, offY = 0, off = 0;
            int n = 0;
            for (double[] q : t) {
                double[] r = nearest(q[1], q[2]);
                if (r[2] < 160) {
                    offX += q[1] - r[0];
                    offY += q[2] - r[1];
                    off += r[2];
                    n++;
                }
            }
            if (n < t.size() * 0.7) {
                p.read = "You were on your way somewhere that I can't tell, so it goes back to what it was doing.";
                return null;
            }
            Order o = new Order(++ids, "line", "agent", d.h);
            o.route = along(d.x, d.y, last[1] - first[1], offX / n, offY / n);
            if (o.route.isEmpty()) return null;
            o.x = d.x;
            o.y = d.y;
            p.read = "You were following the foot of the ridge " + (last[1] > first[1] ? "east" : "west") + ", about " + Math.round(off / n / 10) * 10 + " m off it. It goes on that way at " + Math.round(d.h) + " m.";
            return o;
        }
        double w = 1e9, s = 1e9, e = -1e9, nn = -1e9;
        for (double[] q : t) {
            w = Math.min(w, q[1]);
            e = Math.max(e, q[1]);
            s = Math.min(s, q[2]);
            nn = Math.max(nn, q[2]);
        }
        if (e - w > 320 || nn - s > 320 || net > 0.5 * length) {
            p.read = "I can't tell what you were after, so it goes back to what it was doing.";
            return null;
        }
        Area box = new Area("", "", "", w - 20, s - 20, e + 20, nn + 20, 0);
        for (double[] q : t) box.see(q[1], q[2]);
        Order o = new Order(++ids, "box", "agent", d.h);
        o.route = lanes(box.west, box.south, box.east, box.north, d.x, d.y, box);
        o.x = box.x();
        o.y = box.y();
        p.read = "You were searching closely " + where(o.x, o.y) + ", " + Math.round(box.east - box.west) + " by " + Math.round(box.north - box.south) + " m, " + percent(box.coverage()) + " of it seen."
                + (o.route.isEmpty() ? " That is finished." : " It finishes the rest at " + Math.round(d.h) + " m.");
        return o.route.isEmpty() ? null : o;
    }

    /** The nearest point of the ridge: x, y and how far it is. */
    private double[] nearest(double x, double y) {
        double[] best = {0, 0, 1e9};
        for (int i = 1; i < ridge.size(); i++) {
            double[] a = ridge.get(i - 1), b = ridge.get(i);
            double dx = b[0] - a[0], dy = b[1] - a[1], k = Math.max(0, Math.min(1, ((x - a[0]) * dx + (y - a[1]) * dy) / (dx * dx + dy * dy)));
            double px = a[0] + dx * k, py = a[1] + dy * k, far = Math.hypot(x - px, y - py);
            if (far < best[2]) best = new double[]{px, py, far};
        }
        return best;
    }

    private List<double[]> along(double x, double y, double east, double offX, double offY) {
        List<double[]> line = new ArrayList<>(ridge), out = new ArrayList<>();
        line.sort(Comparator.comparingDouble(q -> q[0]));
        if (east < 0) Collections.reverse(line);
        double[] from = {x, y};
        double left = 400;
        for (double[] q : line) {
            if (east > 0 ? q[0] + offX <= x + 5 : q[0] + offX >= x - 5) continue;
            double dx = q[0] + offX - from[0], dy = q[1] + offY - from[1], far = Math.hypot(dx, dy), go = Math.min(far, left);
            from = new double[]{from[0] + dx / far * go, from[1] + dy / far * go};
            out.add(from);
            left -= go;
            if (left <= 0) break;
        }
        return out;
    }

    // ----- What the patterns go by -----

    /** From 0 to 1 over the areas of the sector. */
    @Override
    public double value(String pattern, Area area, Area previous) {
        double low = 1e9, high = -1e9;
        for (Area a : areas.values())
            if (a.sector.equals(area.sector)) {
                double v = raw(pattern, a, previous);
                low = Math.min(low, v);
                high = Math.max(high, v);
            }
        return high - low < 1e-9 ? 0.5 : (raw(pattern, area, previous) - low) / (high - low);
    }

    private double raw(String pattern, Area a, Area previous) {
        return switch (pattern) {
            case "likely" -> a.prior;
            case "edge" -> -nearest(a.x(), a.y())[2];
            case "low" -> -a.height;
            case "high" -> a.height;
            case "clue" -> -Math.hypot(a.x() - clue[0], a.y() - clue[1]);
            case "neighbour" -> previous == null ? 0 : -Math.hypot(a.x() - previous.x(), a.y() - previous.y());
            default -> 0;
        };
    }

    // ----- What is shown -----

    static String name(Drone d) {
        return "Drone " + d.number;
    }

    private static String capital(String s) {
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static String percent(double v) {
        return Math.round(v * 100) + "%";
    }

    static String clock(double t) {
        return String.format("%d:%02d", (int) t / 60, (int) t % 60);
    }

    private String where(double x, double y) {
        for (Area a : areas.values()) if (x >= a.west && x <= a.east && y >= a.south && y <= a.north) return "at " + a.name;
        return nearest(x, y)[2] < 60 ? "on the ridge" : "outside the areas";
    }

    private void say(String seat, String who, String text) {
        feed.add(new Line(time, seat, who, text));
    }

    public synchronized double time() { return time; }
    public synchronized List<Drone> drones() { return new ArrayList<>(drones); }
    public Drone helicopter() { return helicopter; }
    public synchronized List<Choice> choices() { return new ArrayList<>(choices); }
    public synchronized List<Area> begun() { return new ArrayList<>(begun); }
    public Collection<Area> areas() { return areas.values(); }
    public synchronized Seat seatOf(String id) { return seat(id); }
    public synchronized List<Area> openAreas(String sector) { return open(sector); }
    public synchronized int openCalls() { return calls.size(); }
    public synchronized String pilotDrone() { return pilotDrone; }
    public Ground ground() { return ground; }

    private String doing(Drone d) {
        if (d.hand) return "flown by you";
        if (d.chargeUntil >= 0) return "charging, " + Math.max(1, Math.round(d.chargeUntil - time)) + " s left";
        if (d.returning) return "going to charge";
        if (d.doing == null) return "waiting";
        String what = switch (d.doing.kind) {
            case "search" -> d.doing.area.name;
            case "relay" -> "relay " + where(d.doing.x, d.doing.y);
            case "look" -> "closer look at picture " + d.doing.picture.id;
            case "box" -> "finishing your close search";
            default -> "carrying on along the ridge";
        };
        return d.waiting ? what + ", waiting for a link" : what;
    }

    private static Map<String, Object> item(String kind, String text, String state) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("kind", kind);
        m.put("text", text);
        m.put("state", state);
        return m;
    }

    /** What the agent has written down of the operator's plan. */
    private List<Map<String, Object>> record(Seat s) {
        List<Map<String, Object>> out = new ArrayList<>();
        Plan p = s.plan;
        if (p == null) return out;
        for (Order o : p.orders) {
            if (!"search".equals(o.kind)) continue;
            Drone with = drones.stream().filter(d -> d.doing == o || d.queue.contains(o)).findFirst().orElse(null);
            out.add(item("order", o.area.name + (with == null ? "" : ", " + name(with)), o.status));
        }
        if (relayable(s.id)) {
            boolean needs = p.orders.stream().anyMatch(o -> o.open() && o.area != null && o.area.shadow);
            Drone relay = in(s.id).stream().filter(Drone::relaying).findFirst().orElse(null);
            if (needs || p.relay != null && p.relay.open())
                out.add(item("condition", relay == null ? "Needs a relay over the ridge: there is none" : name(relay) + " keeps the link over the ridge, battery " + percent(relay.battery), relay == null ? "failed" : relay.battery < RELAY_LOW + 0.05 ? "risk" : "holds"));
            if (p.intent.isTold()) out.add(item("intent", "You go " + Intent.PATTERNS.get(p.intent.best()) + ", as you told me", "told"));
            else if (p.intent.picks() > 0) out.add(item("intent", p.intent.usable() ? "You seem to go " + Intent.PATTERNS.get(p.intent.best()) + " (" + percent(p.intent.sure()) + " sure)" : "I can't tell yet how you choose the areas", p.intent.usable() ? "read" : "doubt"));
        }
        if ("pilot".equals(s.id) && !p.read.isEmpty()) out.add(item("intent", p.read, "read"));
        if ("analyst".equals(s.id))
            for (Picture q : pictures) if (q.asked) out.add(item("promise", "A closer look at picture " + q.id + ", for you", "looking".equals(q.status) ? "waiting" : "done"));
        for (String n : p.notes) out.add(item("note", "You said: " + n, "told"));
        return out;
    }

    /** What the operator needs to know to take a seat. */
    private Map<String, Object> briefing(Seat s) {
        Map<String, Object> m = new LinkedHashMap<>();
        List<String> now = new ArrayList<>(), changed = new ArrayList<>(), next = new ArrayList<>(), watch = new ArrayList<>();
        double since = s.lastVisit >= 0 ? s.lastVisit : time - 180;
        if (relayable(s.id)) {
            List<Area> all = areas.values().stream().filter(a -> a.sector.equals(s.id)).toList();
            now.add(all.stream().filter(a -> a.coverage() >= DONE).count() + " of " + all.size() + " areas searched.");
            for (Drone d : in(s.id)) now.add(name(d) + ": " + doing(d) + ", battery " + percent(d.battery) + ".");
            boolean plan = carriesPlan(s);
            String by = plan && "infer".equals(keepUp) && s.plan.intent.usable() ? s.plan.intent.best() : "likely";
            List<Area> open = new ArrayList<>(open(s.id));
            Area previous = plan ? lastPick(s.plan) : null, a = Intent.next(by, open, previous, this);
            if (a != null) {
                open.remove(a);
                Area b = Intent.next(by, open, a, this);
                next.add(a.name + (b == null ? "" : ", then " + b.name) + ": " + ("likely".equals(by) ? "the likeliest first." : "your plan, " + Intent.PATTERNS.get(by) + "."));
            } else next.add("Every area is searched or ordered.");
            for (Drone d : in(s.id)) {
                if (d.relaying()) watch.add(name(d) + " holds the link over the ridge, for about " + Math.max(0, Math.round((d.battery - RELAY_LOW) * ENDURANCE / 60)) + " more minutes.");
                else if (d.battery < 0.3 && !d.away()) watch.add(name(d) + " must charge soon.");
                if (!d.linked && !d.away()) watch.add(name(d) + " has no link.");
            }
        } else if ("analyst".equals(s.id)) {
            now.add(pictures.stream().filter(p -> "new".equals(p.status)).count() + " pictures to judge, " + pictures.stream().filter(p -> "looking".equals(p.status)).count() + " waiting for a closer look, "
                    + pictures.stream().filter(p -> "dismissed".equals(p.status)).count() + " set aside.");
            next.add("Below 35% I set a picture aside, from 75% I ask you, and between them I ask for a closer look.");
        } else {
            Drone d = drone(pilotDrone);
            now.add(name(d) + ": " + doing(d) + ", " + Math.round(d.h) + " m up, battery " + percent(d.battery) + ".");
            next.add(d.doing == null ? "It has nothing to do." : "Left alone it goes on with " + doing(d) + ".");
            if (d.relaying()) watch.add("Others depend on it for their link.");
            watch.add(d.linked ? "It has a link." : "It has no link here.");
        }
        for (Line l : feed) if (l.at >= since && (s.id.equals(l.seat) || "pilot".equals(s.id) && l.text.startsWith(name(drone(pilotDrone)) + " "))) changed.add(clock(l.at) + "  " + l.text);
        if (changed.size() > 5) changed = new ArrayList<>(changed.subList(changed.size() - 5, changed.size()));
        for (Call c : calls) if (c.seat.equals(s.id)) watch.add("Waiting for you: " + c.text);
        m.put("now", now);
        m.put("changed", changed);
        m.put("next", next);
        m.put("watch", watch);
        return m;
    }

    private String summary(Seat s) {
        if ("analyst".equals(s.id)) {
            long n = pictures.stream().filter(p -> "new".equals(p.status) || "looking".equals(p.status)).count();
            return n == 0 ? pictures.isEmpty() ? "No pictures yet" : pictures.size() + (pictures.size() == 1 ? " picture" : " pictures") + " so far, none waiting" : n + (n == 1 ? " picture" : " pictures") + " in hand";
        }
        if ("pilot".equals(s.id)) {
            if ("agent".equals(s.holder)) return carriesPlan(s) ? s.plan.read : "Every drone flies itself";
            return name(drone(pilotDrone)) + ("operator".equals(s.holder) ? " is in your hands" : "");
        }
        List<Area> all = areas.values().stream().filter(a -> a.sector.equals(s.id)).toList();
        return percent(all.stream().mapToDouble(Area::coverage).average().orElse(0)) + " seen, " + in(s.id).size() + " drones";
    }

    public synchronized Map<String, Object> state() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("time", time);
        m.put("keepUp", keepUp);
        m.put("calling", calling);
        m.put("operatorSeat", operatorSeat);
        m.put("pilotDrone", pilotDrone);
        m.put("over", overAt < 0 ? null : overAt);
        m.put("patterns", Intent.PATTERNS);
        m.put("walkers", Map.of("reached", hidden.stream().filter(h -> "walker".equals(h.kind) && h.reached).count(), "all", hidden.stream().filter(h -> "walker".equals(h.kind)).count()));
        List<Object> list = new ArrayList<>();
        for (Seat s : seats.values()) {
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("id", s.id);
            o.put("name", s.name);
            o.put("holder", s.holder);
            o.put("since", s.since);
            o.put("summary", summary(s));
            o.put("carries", carriesPlan(s));
            o.put("finished", s.plan != null && s.plan.finished);
            o.put("record", record(s));
            if (s.plan != null) {
                o.put("best", s.plan.intent.best());
                o.put("sure", s.plan.intent.sure());
                o.put("usable", s.plan.intent.usable());
                o.put("belief", s.plan.intent.belief());
            }
            if ("briefing".equals(s.holder)) o.put("brief", briefing(s));
            list.add(o);
        }
        m.put("seats", list);
        List<Object> ds = new ArrayList<>();
        for (Drone d : drones) ds.add(drone(d));
        m.put("drones", ds);
        if (helicopter != null) m.put("helicopter", Map.of("id", helicopter.id, "x", helicopter.x, "y", helicopter.y, "h", helicopter.h, "heading", helicopter.heading, "away", heading != null || !helicopter.path.isEmpty()));
        List<Object> as = new ArrayList<>();
        for (Area a : areas.values()) {
            StringBuilder seen = new StringBuilder();
            for (boolean b : a.seen) seen.append(b ? '1' : '0');
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("id", a.id);
            o.put("name", a.name);
            o.put("sector", a.sector);
            o.put("box", List.of(a.west, a.south, a.east, a.north));
            o.put("likely", a.prior);
            o.put("shadow", a.shadow);
            o.put("across", a.across);
            o.put("seen", seen.toString());
            o.put("coverage", a.coverage());
            as.add(o);
        }
        m.put("areas", as);
        List<Object> ps = new ArrayList<>();
        for (Picture p : pictures) {
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("id", p.id);
            o.put("x", p.x);
            o.put("y", p.y);
            o.put("at", p.at);
            o.put("drone", p.drone);
            o.put("score", p.score);
            o.put("near", p.near);
            o.put("status", p.status);
            o.put("where", where(p.x, p.y));
            o.put("shape", p.of.kind);          // for drawing the picture; the page never says it in words
            ps.add(o);
        }
        m.put("pictures", ps);
        List<Object> cs = new ArrayList<>();
        for (Call c : calls) cs.add(Map.of("id", c.id, "kind", c.kind, "seat", c.seat, "text", c.text, "why", c.why, "at", c.at,
                "options", c.options.stream().map(o -> Map.of("label", o.label, "effect", o.effect)).toList()));
        m.put("calls", cs);
        List<Object> ls = new ArrayList<>();
        for (Line l : feed.subList(Math.max(0, feed.size() - 40), feed.size())) {
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("at", l.at);
            o.put("seat", l.seat);
            o.put("who", l.who);
            o.put("text", l.text);
            ls.add(o);
        }
        m.put("feed", ls);
        m.put("base", base);
        m.put("clue", clue);
        m.put("ridge", ridge);
        m.put("centre", Map.of("lat", ground.lat, "lng", ground.lng));
        return m;
    }

    private Map<String, Object> drone(Drone d) {
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("id", d.id);
        o.put("name", name(d));
        o.put("sector", d.sector);
        o.put("x", d.x);
        o.put("y", d.y);
        o.put("h", d.h);
        o.put("vx", d.waiting ? 0 : d.vx);
        o.put("vy", d.waiting ? 0 : d.vy);
        o.put("heading", d.heading);
        o.put("battery", d.battery);
        o.put("linked", d.linked);
        o.put("relay", d.relaying());
        o.put("away", d.away());
        o.put("hand", d.hand);
        o.put("doing", doing(d));
        o.put("path", d.path.stream().toList());
        o.put("orders", d.queue.stream().filter(q -> q.area != null).map(q -> Map.of("area", q.area.id, "by", q.by)).toList());
        o.put("order", d.doing == null || d.doing.area == null ? null : Map.of("area", d.doing.area.id, "by", d.doing.by));
        o.put("track", d.track.stream().map(t -> List.of(Math.round(t[1]), Math.round(t[2]))).toList());
        return o;
    }

    // ----- Reading the scenario -----

    private static double num(Object o, double otherwise) {
        return o instanceof Number n ? n.doubleValue() : otherwise;
    }

    private static List<?> list(Object o) {
        return o instanceof List<?> l ? l : List.of();
    }

    private static double[] point(Object o) {
        List<?> l = list(o);
        return l.size() < 2 ? new double[2] : new double[]{num(l.get(0), 0), num(l.get(1), 0)};
    }

    private static String one(List<String> all, Object asked, String otherwise) {
        return asked != null && all.contains(String.valueOf(asked)) ? String.valueOf(asked) : otherwise;
    }
}

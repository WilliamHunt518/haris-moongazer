package server.vehicles;

import server.model.Coordinate;
import server.model.task.Task;
import tool.GsonUtils;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Recording a path and flying it, worked from a three-position switch on the remote with HARIS talking the pilot through it, so
 * that nobody touches the laptop between take-off and landing (docs/real-vehicles.md, "From the remote").
 *
 * <p>Away from the pilot records, the middle is the pilot flying, towards the pilot has HARIS fly the path, or do the task the
 * drone has been given (Job). The laptop is used once, on the ground, to start it. The rules that keep it safe:
 * <ul>
 *   <li>A position counts only when it was reached from the middle, and the middle only once it has been seen for a moment. So a
 *       switch that was left over, knocked right across, or flicked too fast for the link does nothing but say so.</li>
 *   <li>Leaving "fly" gives the drone back to the pilot. The adapter does that by itself, without waiting for HARIS.</li>
 *   <li>The flight mode switch always wins. After a take-over, or anything else that breaks a path off, nothing starts again
 *       until the switch has been in the middle.</li>
 *   <li>It ends when the drone is disarmed: the next flight has to be started on the laptop.</li>
 * </ul>
 * Only the gateway calls this, holding its lock.
 */
final class GuidedFlight {

    enum Step { LEARN, CHECK, TAKE_OFF, READY, RECORDING, TO_START, HANDING_OVER, FLYING, HOLDING, MIDDLE_FIRST }

    enum Position { RECORD, MIDDLE, FLY }

    static final int MOVED = 300, NEAR = 150;    // microseconds; NEAR as in the adapter
    static final long SETTLED_MS = 1000;                     // the drone must be ready and still for this long
    static final long SWITCH_MS = 300;                       // a position counts after this long; reports come every quarter of a second
    static final long PATIENCE_MS = 45000;                   // "fly" lapses if the drone isn't ready for it in this time
    static final long HANDOVER_MS = 5000;                    // no answer to a hand-over within this: it is refused
    static final long STEADY_MS = 1500;                      // held by HARIS this long before the path starts
    static final long AGAIN_MS = 6000;                       // before a direction that has changed is said again
    static final long REST_MS = 2000;                        // before the switches' resting places are taken
    static final long STUCK_MS = 15000;                      // finding the switch gets nowhere: it was moved the wrong way first
    static final long BACK_MS = 3000;                        // SD has left "fly" and HARIS still has the drone: giving it back takes about a second
    static final long QUIET_MS = 2000;                       // the adapter itself stops reporting after 2.5 s without a position
    static final double STILL = 0.6;                         // m/s
    static final double NEAR_START = 2.8;                    // metres; the gateway's own limit is 3
    static final double RECORD_NEAR = 5;                     // metres from the start point put on the map
    static final double AIRBORNE = 1;                        // metres
    private static final int LINES = 12;

    /** The remote's switch: its channel, and what it reads away from the pilot, in the middle and towards them. */
    record Switch(int channel, int record, int middle, int fly) {
        Position at(int value) {
            return Math.abs(value - fly) <= NEAR ? Position.FLY : Math.abs(value - record) <= NEAR ? Position.RECORD : Math.abs(value - middle) <= NEAR ? Position.MIDDLE : null;
        }
    }

    /**
     * What "fly" does when it isn't a path flown with the remote: an ordinary task, such as a patrol, or a plotted path, which
     * is worked out from where the drone is at the moment HARIS takes it. One of the two is null.
     */
    record Job(Task task, Supplier<FlownPath> plotted) { }

    private final VehicleGateway gateway;
    final String vehicle, name;
    final double speed;
    private Job job;                            // what to fly instead of a flown path; null for a flown path
    private FlownPath path;                     // what to fly; null while it still has to be recorded
    private final Coordinate from;              // where to start recording, if the person put that on the map
    private final Consumer<FlownPath> kept;     // called with a finished recording, to save it
    private final Runnable whenFlown;
    private Switch sw;
    private final File switches;

    private Step step;
    private boolean flown, wasArmed, over, noGps, strayed;
    private String noTask = "";                 // told that there is nothing to fly: once is enough, however often SD moves
    private long heardAt;                       // the last report from the drone; 0 before the first
    private boolean quiet, harisHadIt;          // none for a few seconds, and who had the drone then
    private String prompt = "", detail = "", spoken = "";
    private long spokenAt;
    private final List<Map<String, Object>> lines = new ArrayList<>();
    private int lineId;
    // The switch as it settles
    private Position position, raw;
    private long rawSince;
    private long readySince, stepSince, steadySince;
    private long sinceLast, notBack;            // ms since the report before this one, and how long the drone hasn't been given back
    private int asked;
    private double saidMetres;
    // Finding the switch
    private List<Integer> rest;
    private int found, away, towards, candidate;             // the channel (0: none yet), its two ends, and what is being held now
    private long candidateSince;
    private long foundAt;
    private int middleAt;                                    // a wrong start: where the real middle is, until SD has been put there
    private static final Position[] CHECKS = {Position.FLY, Position.RECORD, Position.MIDDLE};
    private int checked;                                     // how many of these the person has confirmed on the page

    GuidedFlight(VehicleGateway gateway, String vehicle, String name, File switches, boolean learn, FlownPath path, Job job, Coordinate from, double speed,
                 Consumer<FlownPath> kept, Runnable whenFlown, int askedBefore, int lineBefore) {
        this.gateway = gateway;
        this.vehicle = vehicle;
        this.name = name;
        this.switches = switches;
        this.path = path;
        this.job = job;
        this.from = from;
        this.speed = speed;
        this.kept = kept;
        this.whenFlown = whenFlown;
        this.asked = askedBefore;
        this.lineId = lineBefore;
        this.sw = readSwitch(switches, name);
        go(learn ? Step.LEARN : Step.TAKE_OFF);
    }

    int asked() { return asked; }
    int lastLine() { return lineId; }
    boolean isOver() { return over; }
    boolean learning() { return step == Step.LEARN || step == Step.CHECK; }

    /** An ordinary task rather than a path. */
    boolean ordinary() { return job != null && job.task != null; }

    private boolean plotted() { return job != null && job.plotted != null; }

    /** "HARIS fly ..." */
    private String what() { return ordinary() ? job.task.getId() : plotted() ? "the plotted path" : "the path"; }

    // ----- What the page and the adapter are told -----

    Map<String, Object> describe() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("vehicle", vehicle);
        m.put("name", name);
        m.put("step", over ? "OVER" : step.name());
        m.put("path", path == null ? null : path.id);
        m.put("task", ordinary() ? job.task.getId() : null);
        boolean silent = quiet && !over;
        m.put("prompt", silent ? written(quietWords()) : prompt.isEmpty() ? null : written(prompt));
        m.put("detail", silent ? harisHadIt ? "It may be in Brake by now, and then the sticks do nothing until SG has moved." : "HARIS says when it hears the drone again." : detail.isEmpty() ? null : detail);
        m.put("quiet", silent);
        m.put("switch", sw == null ? null : Map.of("channel", sw.channel));
        m.put("position", position == null ? null : position.name());
        m.put("check", step == Step.CHECK && !over ? Map.of("position", CHECKS[checked].name(), "there", position == CHECKS[checked]) : null);
        m.put("lines", new ArrayList<>(lines));
        return m;
    }

    /** For the adapter: which switch counts, and a hand-over to carry out if one has just been asked for. */
    Map<String, Object> forAdapter() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("listen", true);
        if (sw != null && !learning()) m.put("switch", Map.of("channel", sw.channel, "on", sw.fly));
        if (step == Step.HANDING_OVER) m.put("handover", asked);
        return m;
    }

    // ----- Talking -----

    /** A spoken line as it is shown: letters that are spelt out aloud are put back together. */
    private static String written(String words) {
        String s = words.replaceAll("\\bS ([DG])\\b", "S$1");
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private void say(String text, boolean urgent) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", ++lineId);
        m.put("text", text);
        m.put("urgent", urgent);
        lines.add(m);
        while (lines.size() > LINES) lines.remove(0);
        spoken = text;
        spokenAt = gateway.clock();
        gateway.guidedSaid(vehicle, text);
    }

    /** Shows what the pilot does next, and says it when it changes. Directions change all the time, so those wait a little. */
    private void ask(String text, String more, boolean direction) {
        prompt = text;
        detail = more == null ? "" : more;
        if (text.equals(spoken) || (direction && gateway.clock() - spokenAt < AGAIN_MS && spoken.startsWith("the start is"))) return;
        say(text, false);
    }

    private void go(Step next) {
        step = next;
        stepSince = gateway.clock();
        readySince = 0;
        spoken = "";
        notBack = 0;
    }

    void end(String why) {
        if (over) return;
        over = true;
        prompt = why;
        detail = "";
    }

    // ----- Each report from the drone -----

    /** Now and then, also while nothing comes from the drone: what was true at the last report may not be any more. */
    void listen() {
        if (over || learning() || quiet || heardAt == 0 || gateway.clock() - heardAt < QUIET_MS) return;
        quiet = true;
        say(quietWords(), true);
    }

    private String quietWords() {
        return harisHadIt ? "the link has gone quiet. The drone may fly on for a few seconds before it stops by itself. To take it back, S G: middle, then back"
                : "the laptop has lost the link. You have the drone";
    }

    void report(VehicleGateway.Link l, Map<?, ?> body) {
        if (over) return;
        sinceLast = heardAt == 0 ? 0 : gateway.clock() - heardAt;
        heardAt = gateway.clock();
        harisHadIt = "haris".equals(l.agent.getControl());
        if (quiet) {
            quiet = false;
            say("the link is back", true);
        }
        Map<?, ?> remote = body.get("remote") instanceof Map<?, ?> r ? r : null;
        boolean armed = !"landed".equals(l.agent.getFlightState());
        if (remote == null || remote.get("age") == null) {       // it has only just been asked for them
            if (gateway.clock() - stepSince > 3000) {
                prompt = "Waiting to hear the remote's switches from " + name;
                detail = "The remote must be on and linked to the drone, and the drone on its battery.";
            }
            return;
        }
        List<Integer> channels = new ArrayList<>();
        if (remote.get("channels") instanceof List<?> list) for (Object o : list) channels.add(o instanceof Number n ? n.intValue() : 0);
        boolean heard = SafetyPolicy.num(remote, "age", 99) < 1.5;
        if (step == Step.LEARN) {
            if (heard) learn(channels, remote.get("used") instanceof Map<?, ?> u ? u : null, armed);
            return;
        }
        if (step == Step.CHECK && armed) {
            end("Finding the switch is for the ground, with the motors off. Nothing was kept");
            say("land and disarm first", true);
            return;
        }
        if (heard && sw != null && sw.channel <= channels.size()) readSwitch(channels.get(sw.channel - 1));
        if (step == Step.CHECK) return;                          // the person answers on the page (confirm)
        if (wasArmed && !armed) {
            if (step == Step.RECORDING) stopRecording();
            end("Landed. " + (l.lowBattery ? "Fit a fresh pack before the next flight" : path != null && !plotted() && !flown ? "The path is kept, but it is best flown without landing in between" : "This flight from the remote is over"));
            return;
        }
        wasArmed |= armed;
        if (position == null) {
            prompt = "Waiting to hear where SD is";
            return;
        }
        if (l.lowBattery && step != Step.FLYING && step != Step.HANDING_OVER) {
            low(l, remote);
            return;
        }
        switch (step) {
            case TAKE_OFF, READY -> free(l, remote);
            case RECORDING -> recording(l);
            case TO_START -> toStart(l, remote);
            case HANDING_OVER -> handingOver(l, remote);
            case FLYING -> flying(l, remote);
            case HOLDING, MIDDLE_FIRST -> waitForMiddle(l, remote);
            default -> { }
        }
    }

    /** A position counts once the switch has stayed there for a moment; in between two positions nothing changes. */
    private void readSwitch(int value) {
        Position now = value < 800 || value > 2200 ? null : sw.at(value);
        long t = gateway.clock();
        if (now != raw) {
            raw = now;
            rawSince = t;
        }
        if (raw != null && t - rawSince >= SWITCH_MS) position = raw;
    }

    private void middleFirst(String shown, String said, boolean urgent) {
        go(Step.MIDDLE_FIRST);
        prompt = shown;
        detail = "Nothing starts until SD has been in the middle.";
        say(said, urgent);
    }

    private static boolean up(VehicleGateway.Link l) {
        return !"landed".equals(l.agent.getFlightState()) && l.agent.getAltitude() >= AIRBORNE;
    }

    /** What stops the drone from being ready for HARIS; null if nothing does. */
    private String notYet(VehicleGateway.Link l, Map<?, ?> remote) {
        if ("haris".equals(l.agent.getControl())) return "take it back with S G: middle, then back";
        if (!up(l)) return "take off and hold in Loiter";
        if (braking(remote)) return BRAKING;
        if (!Boolean.TRUE.equals(remote.get("ready"))) return "switch to Loiter";
        // The adapter wants its own reading of a metre, which can come a moment later
        if (remote.get("notReady") instanceof String low && low.startsWith("not in the air")) return "take off and hold in Loiter";
        if (remote.get("notReady") instanceof String why) return "not ready, " + why;
        return null;
    }

    /** True once the drone has been still for a moment. */
    private boolean settled(VehicleGateway.Link l) {
        long now = gateway.clock();
        if (l.speed > STILL) readySince = 0;
        else if (readySince == 0) readySince = now;
        return readySince != 0 && now - readySince >= SETTLED_MS;
    }

    /** The battery failsafe has gone off: the drone lands itself, and nothing more is offered on this pack. */
    private void low(VehicleGateway.Link l, Map<?, ?> remote) {
        if (step == Step.RECORDING) say(stopRecording(), true);
        if (step != Step.MIDDLE_FIRST) go(Step.MIDDLE_FIRST);
        boolean itself = remote.get("mode") instanceof String mode && (mode.equals("LAND") || mode.equals("RTL"));
        prompt = itself ? "the battery is low, and the drone is landing by itself" : "the battery is low. Land now";
        detail = (itself ? "To steer it clear of something, take over with SG: middle, then back. " : "") + "HARIS won't fly it on this pack.";
        if (!prompt.equals(spoken)) say(prompt, true);
    }

    /** The switch is in the middle and the pilot flies: on the ground, or between two paths. */
    private void free(VehicleGateway.Link l, Map<?, ?> remote) {
        if (position != Position.MIDDLE) {
            if (!up(l)) middleFirst("Put SD in the middle before you take off", "put S D in the middle", false);
            else if (position == Position.RECORD && ordinary())
                middleFirst("There is nothing to record: " + name + " has " + what() + ". Put SD in the middle", "nothing to record, it has " + what() + ". S D to the middle", false);
            else if (position == Position.RECORD) startRecording();
            else if (path == null && job == null) middleFirst("There is no path to fly yet. Put SD in the middle, then away from you to record one", "no path yet. S D to the middle, then away to record", false);
            else go(Step.TO_START);
            return;
        }
        if (ordinary() && !stillGiven(l)) {
            if (step == Step.READY) go(Step.TAKE_OFF);
            String text = job.task.getStatus() == Task.STATUS_DONE ? what() + " is done. You can land" : "it has no task now. You can land";
            if (text.equals(noTask)) spoken = text;
            noTask = text;
            ask(text,
                    "To fly another one, press Stop, give it a task and press Start again.", false);
            return;
        }
        noTask = "";
        String todo = ordinary() ? "SD towards you has HARIS fly " + what() : "SD away from you records" + (path == null && job == null ? "" : ", towards you has HARIS fly " + what());
        if (step == Step.READY) {
            if (braking(remote)) {
                ask(BRAKING, STICKS_DEAD, false);
                return;
            }
            prompt = todo;
            detail = up(l) && from != null && path == null && l.agent.getCoordinate().getDistance(from) > RECORD_NEAR
                    ? "The start you marked is " + towards(l, from) + ", seen from the drone's nose." : "The middle is you flying.";
            return;
        }
        String why = notYet(l, remote);
        if (why != null) {
            readySince = 0;
            ask(why, "Leave SD in the middle until HARIS says \"ready\".", false);
        } else if (settled(l)) {
            go(Step.READY);
            String start = from != null && path == null && l.agent.getCoordinate().getDistance(from) > RECORD_NEAR ? "The start is " + towards(l, from) + ". " : "";
            say("ready. " + start + (ordinary() ? "S D towards you to fly " + what() : "S D away to record" + (path == null && job == null ? "" : ", towards to fly")), false);
        }
    }

    private void startRecording() {
        try {
            gateway.record(vehicle);
            saidMetres = 0;
            strayed = false;
            go(Step.RECORDING);
            prompt = "Recording. Fly the path slowly, then put SD in the middle";
            say("recording", true);
        } catch (VehicleGateway.Refused e) {
            middleFirst(e.getMessage() + ". Put SD in the middle", "not recording, " + e.getMessage(), true);
        }
    }

    private void recording(VehicleGateway.Link l) {
        if (l.recording == null) {                       // stopped on the page
            middleFirst("Recording stopped on the laptop. Put SD in the middle", "recording stopped", false);
            return;
        }
        double metres = l.recording.points.isEmpty() ? 0 : l.recording.length();
        detail = String.format("%.0f m so far. For a loop, finish where you began.", metres);
        String outside = strayed ? null : gateway.outside(l);
        if (outside != null) {
            strayed = true;
            say("this is " + outside.replace("the geofence", "the fence") + ". HARIS won't fly a path that goes here", true);
        }
        if (metres >= saidMetres + 10) {
            saidMetres = Math.floor(metres / 10) * 10;
            say(String.format("%.0f metres", saidMetres), false);
        }
        if (position == Position.RECORD) return;
        String result = stopRecording();
        if (position == Position.MIDDLE) {
            go(Step.READY);
            say(result, true);
        } else {
            middleFirst(result + ". Put SD in the middle, then towards you to fly it", result + ". To fly it, S D to the middle first", true);
        }
    }

    /** Ends the recording, keeps it if there is anything to keep, and returns what to say about it. */
    private String stopRecording() {
        try {
            FlownPath f = gateway.stopRecording(vehicle);
            kept.accept(f);
            path = f;
            job = null;
            flown = false;
            String problem = gateway.pathProblem(f);
            if (problem != null) path = null;            // kept on the page, but not offered
            if (problem != null) return String.format("recorded, %.0f metres, but HARIS won't fly it: ", f.length()) + problem;
            return String.format("recorded, %.0f metres", f.length()) + (f.open() > VehicleGateway.ENDS_APART ? String.format(". It ends %.0f metres from its start", f.open()) : "");
        } catch (VehicleGateway.Refused | RuntimeException e) {
            String why = String.valueOf(e.getMessage());
            return Character.toLowerCase(why.charAt(0)) + why.substring(1);
        }
    }

    /** "Fly" has been chosen: as soon as the drone is at the start and still, HARIS takes it. Until then it says what is missing. */
    private void toStart(VehicleGateway.Link l, Map<?, ?> remote) {
        if (position == Position.MIDDLE) {
            go(Step.READY);
            return;
        }
        if (position == Position.RECORD) {
            middleFirst("Put SD in the middle first", "S D to the middle first", false);
            return;
        }
        if (gateway.clock() - stepSince > PATIENCE_MS) {
            middleFirst("Waited too long for the start. Put SD in the middle, then towards you again", "gave up waiting. S D to the middle, then try again", true);
            return;
        }
        String why = notYet(l, remote);
        boolean direction = false;
        if (ordinary() && !stillGiven(l)) {
            middleFirst(name + " no longer has " + what() + ". Give it a task on the laptop, then press Start again", what() + " is no longer its task. Nothing to fly", true);
            return;
        }
        if (why == null && plotted()) path = job.plotted.get();         // from here
        if (why == null && !ordinary()) {
            Coordinate start = path.waypoints().get(0).at();
            if (l.agent.getCoordinate().getDistance(start) > NEAR_START) {
                why = "the start is " + towards(l, start);
                direction = true;
            }
        }
        if (why == null && !Boolean.TRUE.equals(remote.get("throttleMiddle"))) why = "put the throttle stick in the middle";
        if (why == null) {
            String refused = ordinary() ? gateway.refuseTask(vehicle) : gateway.refusePath(vehicle, path, speed);
            if (refused != null && !refused.startsWith("hand it over")) why = "can't fly it, " + refused;
        }
        if (why != null) {
            readySince = 0;
            ask(why, "HARIS takes the drone as soon as it is there and still. SD to the middle calls it off." + (direction ? " Seen from the drone's nose." : ""), direction);
        } else if (settled(l)) {
            asked++;
            go(Step.HANDING_OVER);
            prompt = "Handing over to HARIS";
            detail = "Leave the throttle stick in the middle.";
        } else {
            prompt = "Hold it still";
        }
    }

    private void handingOver(VehicleGateway.Link l, Map<?, ?> remote) {
        long now = gateway.clock();
        boolean haris = "haris".equals(l.agent.getControl()) && !l.needsHandover;
        if (position != Position.FLY) {                  // changed their mind: the adapter gives it back
            steadySince = 0;
            go(haris ? Step.HOLDING : Step.MIDDLE_FIRST);
            return;
        }
        String why = null;
        if (SafetyPolicy.num(remote, "asked", -1) == asked && remote.get("refused") instanceof String r) why = r;
        else if (haris) {
            if (steadySince == 0) steadySince = now;
            if (now - steadySince < STEADY_MS) return;
            steadySince = 0;
            if (ordinary() && !stillGiven(l)) {
                go(Step.HOLDING);
                prompt = name + " no longer has " + what() + ". SD to the middle gives you the drone";
                say(what() + " is no longer its task, holding. S D to the middle to take it back", true);
                return;
            }
            try {
                if (ordinary()) {
                    gateway.operatorCommand(vehicle, "resume");
                    go(Step.FLYING);
                    prompt = "HARIS is flying " + what();
                    detail = "SD to the middle stops it and gives you the drone. SG does too: middle, then back.";
                    say(what() + " started", true);
                    return;
                }
                if (plotted()) path = job.plotted.get();
                gateway.flyPath(vehicle, path, speed);
                go(Step.FLYING);
                prompt = "HARIS is flying " + (plotted() ? "the plotted path" : "your path");
                detail = "SD to the middle stops it and gives you the drone. SG does too: middle, then back.";
                say("path started" + (!plotted() && gateway.fromEarlierFlight(vehicle, path) ? ". It is from an earlier flight, so it may be a few metres out" : ""), true);
            } catch (VehicleGateway.Refused e) {
                go(Step.HOLDING);
                prompt = e.getMessage() + ". SD to the middle gives you the drone";
                say("path not started, " + e.getMessage().replaceFirst("^Not started: ", "") + ". S D to the middle to take it back", true);
            }
            return;
        } else {
            steadySince = 0;
            if (now - stepSince > HANDOVER_MS) why = "the drone didn't change over";
        }
        if (why != null)
            middleFirst("The hand-over was refused: " + why + ". Put SD in the middle, then try again", "hand-over refused, " + why + ". S D to the middle, then try again", true);
    }

    private boolean stillGiven(VehicleGateway.Link l) {
        return job.task.getId().equals(l.agent.getAllocatedTaskId()) && job.task.getStatus() != Task.STATUS_DONE;
    }

    /** An ordinary task goes on until it is done, someone takes the drone, or HARIS itself lets it go. */
    private void flyingTask(VehicleGateway.Link l, Map<?, ?> remote) {
        boolean pilot = "pilot".equals(l.agent.getControl()), away = position != Position.FLY;
        String why = job.task.getStatus() == Task.STATUS_DONE ? "done" : l.lowBattery ? "stopped, the battery is low" : pilot ? away ? "stopped, you took it back" : "stopped, you took over"
                : !stillGiven(l) ? l.batteryNote.isEmpty() ? "stopped, it is no longer its task" : "not flown, the battery won't last for it"
                : l.override != null || l.awaitGo ? "stopped on the laptop" : VehicleGateway.brokenOff(l) != null ? "stopped, " + VehicleGateway.brokenOff(l) : null;
        if (why == null) return;
        if (!pilot && VehicleGateway.brokenOff(l) != null) {
            try {
                gateway.operatorCommand(vehicle, "hold");            // the next stretch of the route would set it off again
            } catch (VehicleGateway.Refused e) {
                // it is no longer in the mission: nothing to hold
            }
            if (withoutGps(what() + " " + why)) return;
        }
        if (why.equals("done")) whenFlown.run();
        go(pilot ? Step.MIDDLE_FIRST : Step.HOLDING);
        if (pilot && braking(remote)) return;            // nobody took over: waitForMiddle says what to do
        if (l.lowBattery) {
            low(l, remote);
            return;
        }
        prompt = what() + " " + why + (away ? "" : ". Put SD in the middle" + (pilot ? "" : " to take the drone back"));
        detail = "";
        say(what() + " " + why + (pilot ? "" : ", holding") + (away ? "" : ". S D to the middle" + (pilot ? "" : " to take it back")), true);
    }

    private void flying(VehicleGateway.Link l, Map<?, ?> remote) {
        // After a dropout the new mode and the switch's move arrive together: let the switch settle before saying who did what
        if ("pilot".equals(l.agent.getControl()) && raw != null && raw != position) return;
        if (ordinary()) {
            flyingTask(l, remote);
            return;
        }
        if (l.path != null) return;
        boolean pilot = "pilot".equals(l.agent.getControl()), away = position != Position.FLY;
        String note = pilot && away ? l.pathNote.replace("you took over", "you took it back") : l.pathNote;
        if (note.startsWith("Path finished")) {
            flown = true;
            whenFlown.run();
            go(Step.HOLDING);
            prompt = "Path finished. SD to the middle gives you the drone";
            detail = "Throttle stick in the middle first.";
            say("path finished, holding. S D to the middle to take it back", true);
        } else {
            if (l.lowBattery) {
                low(l, remote);
                return;
            }
            if (!pilot && withoutGps(note.replaceFirst("^Path", "path"))) return;
            go(pilot ? Step.MIDDLE_FIRST : Step.HOLDING);
            if (braking(remote)) return;                 // nobody took over: waitForMiddle says what to do
            prompt = note + (away ? "" : ". Put SD in the middle");
            detail = "";
            say("path stopped, " + note.replaceFirst("^Path stopped: ", "") + (away ? "" : ". S D to the middle"), true);
        }
    }

    /** Stopped because of the GPS: SD's middle would mean Loiter, which needs one, so the pilot is sent to SG's middle. */
    private boolean withoutGps(String stopped) {
        if (!stopped.contains("GPS")) return false;
        go(Step.HOLDING);
        noGps = true;
        String text = stopped + ". Take over with S G, to the middle, and fly it by hand";
        prompt = text;
        detail = NO_GPS;
        say(text, true);
        return true;
    }

    private static final String NO_GPS = "SG in the middle keeps the height by itself but drifts, and needs no GPS. SD's middle means Loiter, which does.";
    private static final String BRAKING = "it stopped by itself. Take it back with S G: middle, then back";
    private static final String STICKS_DEAD = "The drone is in Brake, for example because it lost the laptop. The sticks do nothing until SG has moved.";

    private static boolean braking(Map<?, ?> remote) {
        return "BRAKE".equals(remote.get("mode"));
    }

    /** Until the switch is in the middle and the pilot has the drone. */
    private void waitForMiddle(VehicleGateway.Link l, Map<?, ?> remote) {
        boolean pilot = "pilot".equals(l.agent.getControl());
        if (pilot) noGps = false;
        if (noGps) return;                               // the last thing said stands
        if (braking(remote)) ask(BRAKING, STICKS_DEAD, false);
        else if (Boolean.TRUE.equals(remote.get("waitsForThrottle"))) {
            notBack = 0;                                 // it comes back once the stick is right: count from then
            ask("put the throttle stick in the middle, then you have it", "HARIS holds it still until then, because the drone would drop with the stick down.", false);
        }
        else if (pilot && position == Position.MIDDLE) go(up(l) ? Step.READY : Step.TAKE_OFF);
        else if (pilot || position == Position.FLY) notBack = 0;
        // Only time with the drone in hearing counts: in a dropout it can't be given back, and nobody can tell whether it was
        else if (sinceLast < 1000 && SafetyPolicy.num(remote, "age", 99) < 1 && (notBack += sinceLast) >= BACK_MS)
            ask("take it back with S G: middle, then back", null, false);
    }

    /** Where a place is from the drone, in terms of the stick: the drone's own forward and right. */
    private static String towards(VehicleGateway.Link l, Coordinate to) {
        Coordinate at = l.agent.getCoordinate();
        double north = (to.getLatitude() - at.getLatitude()) * 111320, east = (to.getLongitude() - at.getLongitude()) * 111320 * Math.cos(Math.toRadians(at.getLatitude()));
        double h = Math.toRadians(l.agent.getHeading()), ahead = north * Math.cos(h) + east * Math.sin(h), right = east * Math.cos(h) - north * Math.sin(h);
        List<String> parts = new ArrayList<>();
        if (Math.abs(ahead) >= 1) parts.add(metres(ahead) + (ahead > 0 ? " forward" : " back"));
        if (Math.abs(right) >= 1) parts.add(metres(right) + (right > 0 ? " right" : " left"));
        return parts.isEmpty() ? "right here" : String.join(", ", parts);
    }

    private static String metres(double d) {
        long m = Math.round(Math.abs(d));
        return m + (m == 1 ? " metre" : " metres");
    }

    // ----- Finding the switch -----

    /** Middle, away, towards, one after the other. Only on the ground with the motors off: the wrong switch may do anything. */
    private void learn(List<Integer> channels, Map<?, ?> used, boolean armed) {
        if (armed) {
            end("Finding the switch is for the ground, with the motors off");
            say("land and disarm first", true);
            return;
        }
        if (used == null) {
            prompt = "Asking the drone what its switches do";
            detail = "";
            return;
        }
        String leave = "Leave SF alone: it arms the motors.";
        if (rest == null) {
            if (gateway.clock() - stepSince < REST_MS) return;       // the first reports can be from before the switch was put there
            rest = new ArrayList<>(channels);
            ask("move S D from the middle to away from you", "It has to start in the middle. " + leave, false);
            return;
        }
        if (middleAt != 0) {                                     // it started in the wrong place: wait for the middle, then begin again
            int at = found <= channels.size() ? channels.get(found - 1) : 0;
            if (Math.abs(at - middleAt) > NEAR) candidateSince = gateway.clock();
            else if (gateway.clock() - candidateSince >= SETTLED_MS) startOver();
            return;
        }
        int channel = found;
        for (int i = 0; found == 0 && i < Math.min(rest.size(), channels.size()); i++)
            if (channels.get(i) >= 800 && rest.get(i) >= 800 && Math.abs(channels.get(i) - rest.get(i)) > MOVED) channel = i + 1;
        if (channel == 0) return;
        int value = channel <= channels.size() ? channels.get(channel - 1) : 0, middle = rest.get(channel - 1);
        if (value < 800 || Math.abs(value - candidate) > 30) {   // still on its way
            candidate = value;
            candidateSince = gateway.clock();
            return;
        }
        if (gateway.clock() - candidateSince < SWITCH_MS) return;
        if (found == 0) {
            Object does = used.get(String.valueOf(channel));
            if (does != null) {
                rest = null;
                spoken = "";
                say("not that one, " + does, true);
                return;
            }
            found = channel;
            away = value;
            foundAt = gateway.clock();
            ask("now towards you, all the way", "Channel " + found + ". " + leave, false);
        } else if (towards == 0) {
            if (Math.abs(value - away) > MOVED && Math.abs(value - middle) > MOVED) {
                if ((away > middle) == (value > middle)) {       // both ends on one side: "middle" was really an end
                    middleAt = Math.abs(away - middle) < Math.abs(value - middle) ? away : value;
                    candidateSince = gateway.clock();
                    ask("S D didn't start in the middle. Put it in the middle, and wait", "Then it starts again. " + leave, false);
                    return;
                }
                towards = value;
                ask("and back to the middle", null, false);
            } else if (gateway.clock() - foundAt > STUCK_MS) {
                middleAt = middle;
                candidateSince = gateway.clock();
                ask("let's start again. Put S D in the middle, and wait", leave, false);
            }
        } else if (Math.abs(value - middle) <= NEAR) {
            sw = new Switch(found, away, middle, towards);
            position = raw = null;
            checked = 0;
            go(Step.CHECK);
            askCheck();
        }
    }

    private void startOver() {
        rest = null;
        found = away = towards = candidate = middleAt = 0;
        sw = null;
        position = raw = null;
        spoken = "";
        go(Step.LEARN);
    }

    private void askCheck() {
        ask(switch (CHECKS[checked]) {
            case FLY -> "check it. S D towards you, then press yes on the page";
            case RECORD -> "S D away from you, then press yes";
            case MIDDLE -> "S D in the middle, then press yes";
        }, "Nothing is kept until all three are right. Leave SF alone: it arms the motors.", false);
    }

    /** The person has looked at the switch and at what the page says it is. Kept only once all three positions have been confirmed. */
    void confirm(String shown, boolean right) throws VehicleGateway.Refused {
        if (over || step != Step.CHECK) throw new VehicleGateway.Refused(409, "There is no switch to check at the moment");
        if (!right) {
            middleAt = sw.middle;                   // starts again from the middle
            candidateSince = gateway.clock();
            step = Step.LEARN;
            ask("then again from the start. Put S D in the middle, and wait", "Leave SF alone: it arms the motors.", false);
            return;
        }
        if (!CHECKS[checked].name().equals(shown) || position != CHECKS[checked])
            throw new VehicleGateway.Refused(409, "The switch isn't there. Move it as the page says, then press again");
        if (++checked < CHECKS.length) {
            askCheck();
            return;
        }
        try {
            writeSwitch(switches, name, sw);
            end("SD found and checked, on channel " + sw.channel + ". Away records, the middle is you, towards flies");
            say("S D found", true);
        } catch (IOException e) {
            end("The switch couldn't be saved: " + e.getMessage());
        }
    }

    static Switch readSwitch(File file, String name) {
        try {
            if (file.isFile() && GsonUtils.fromJson(Files.readString(file.toPath(), StandardCharsets.UTF_8)) instanceof Map<?, ?> all && all.get(name) instanceof Map<?, ?> m) {
                int channel = (int) SafetyPolicy.num(m, "channel", 0);
                int record = (int) SafetyPolicy.num(m, "record", 0), middle = (int) SafetyPolicy.num(m, "middle", 0), fly = (int) SafetyPolicy.num(m, "fly", 0);
                // One whose middle isn't between its ends counts as not known, whoever wrote it
                if (channel >= 5 && channel <= 16 && Math.abs(record - middle) > MOVED && Math.abs(fly - middle) > MOVED && (record > middle) != (fly > middle))
                    return new Switch(channel, record, middle, fly);
            }
        } catch (IOException | RuntimeException e) {
            // as if none had been found yet
        }
        return null;
    }

    private static void writeSwitch(File file, String name, Switch s) throws IOException {
        Map<Object, Object> all = new LinkedHashMap<>();
        if (file.isFile()) {
            try {
                if (GsonUtils.fromJson(Files.readString(file.toPath(), StandardCharsets.UTF_8)) instanceof Map<?, ?> m) all.putAll(m);
            } catch (RuntimeException e) {
                // a damaged file is replaced
            }
        }
        all.put(name, Map.of("channel", s.channel, "record", s.record, "middle", s.middle, "fly", s.fly));
        Files.createDirectories(file.getAbsoluteFile().getParentFile().toPath());
        Files.writeString(file.toPath(), GsonUtils.toJson(all), StandardCharsets.UTF_8);
    }
}

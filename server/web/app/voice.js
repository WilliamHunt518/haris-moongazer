/* Spoken readouts, so that the pilot can keep their eyes on the drone. Shared by the test flight page and the Mission page.
 *
 * The browser's own voice: nothing is sent anywhere. Every line is "<drone's name>, <fact>", and is said when the fact changes,
 * not while it stays the same. A page gives HarisVoice.status() what it knows about a drone each time it hears; anything else
 * a page wants said goes through HarisVoice.say(). When several pages are open, one speaks: the Mission page before the others.
 */
var HarisVoice = (function () {
    "use strict";
    var MODES = {ALT_HOLD: "Alt Hold", STABILIZE: "Stabilize", LOITER: "Loiter", LAND: "landing", RTL: "returning to launch", SMART_RTL: "returning to launch",
        BRAKE: "Brake", GUIDED: "Guided", AUTO: "Auto", POSHOLD: "Position hold", ACRO: "Acro", AUTOTUNE: "Auto tune"};
    var STEP = 10;              // the battery is said each time it falls past another ten percent
    var MEASURE = [60, 4];      // seconds flown and percent used before a time left is worth saying
    var AGAIN = 60;             // seconds between reminders while waiting for GPS on the ground
    var KEY = "haris-voice";    // the on/off choice, kept in this browser
    var DIAL = "haris-voice-dial", LOUD = "haris-voice-volume";    // the remote's channel that sets the volume, and the volume last set
    var FLOOR = 0.5;            // an urgent line is never quieter than this, whatever the dial says
    var volume = 1, dial = null, finding = null, heard = null, told = {at: 0, volume: 1};
    var who = null, drones = {}, rank = 0, me = String(Math.random()).slice(2), louder = {}, channel = null, listeners = [];

    function available() { return !!window.speechSynthesis; }

    function on() {
        try { return window.localStorage.getItem(KEY) === "on"; } catch (e) { return false; }
    }

    function setOn(yes) {
        try { window.localStorage.setItem(KEY, yes ? "on" : "off"); } catch (e) { /* private window: it lasts as long as the page */ }
        if (!yes && available()) window.speechSynthesis.cancel();
        if (yes) { pick(); claim(); }
    }

    /** A British voice that lives on this computer, if there is one; then any British one; then any English one. */
    function pick() {
        if (!available()) return;
        var all = window.speechSynthesis.getVoices() || [], gb = function (v) { return /^en[-_]GB/i.test(v.lang); }, en = function (v) { return /^en/i.test(v.lang); };
        who = all.filter(function (v) { return gb(v) && v.localService; })[0] || all.filter(gb)[0]
            || all.filter(function (v) { return en(v) && v.localService; })[0] || all.filter(en)[0] || null;
        listeners.forEach(function (f) { f(); });
    }

    /** A line about the voice for the page to show under its tick box. */
    function note() {
        if (!available()) return "This browser has no voice, so the page can't speak. Chrome and Edge on Windows have one.";
        var all = window.speechSynthesis.getVoices() || [], gb = who && /^en[-_]GB/i.test(who.lang);
        var text = "This uses the laptop's own voice, so it works without the internet. Turn the laptop's volume up. It is a help, not a warning system: the remote's own alarms come first.";
        if (gb) text += " Voice: " + who.name + (who.localService ? "." : ", which may need the internet.");
        else if (all.length) text += " This laptop has no British English voice" + (who ? ", so it uses " + who.name : "")
            + ". To add one on Windows: Settings, Time and language, Speech, Add voices, English (United Kingdom).";
        if (silenced()) text += " Another HARIS page that is open is doing the speaking.";
        return text;
    }

    // One page speaks. Each page that has the readouts on says so every two seconds; a page that has heard, in the last five,
    // from one that ranks higher (or the same and started first) keeps quiet.
    function claim() {
        if (channel && on()) channel.postMessage({rank: rank, id: me});
    }

    function silenced() {
        var now = Date.now();
        return Object.keys(louder).some(function (id) { return now - louder[id] < 5000; });
    }

    function listen() {
        if (channel || !window.BroadcastChannel) return;
        channel = new BroadcastChannel(KEY);
        channel.onmessage = function (e) {
            var m = e.data || {};
            if (m.id && m.id !== me && (m.rank > rank || (m.rank === rank && m.id < me))) louder[m.id] = Date.now();
        };
        setInterval(claim, 2000);
        claim();
    }

    /** Says it, if the readouts are on and no other page is the speaker. An urgent line is said now: what was waiting is dropped. */
    function say(text, urgent, loud) {
        if (!text || !on() || !available() || silenced()) return false;
        if (urgent) window.speechSynthesis.cancel();
        var u = new SpeechSynthesisUtterance(text);
        if (who) u.voice = who;
        u.lang = who ? who.lang : "en-GB";
        u.rate = 1.05; u.volume = urgent || loud ? Math.max(volume, FLOOR) : volume;
        window.speechSynthesis.speak(u);
        return true;
    }

    function mode(name) {
        return MODES[name] || String(name || "unknown").replace(/_/g, " ").toLowerCase();
    }

    function span(seconds) {
        var m = Math.round(seconds / 60);
        return seconds < 45 ? "under a minute" : seconds < 90 ? "about a minute" : "about " + m + " minutes";
    }

    /** A reason in a few words: the drone's and HARIS's own sentences are cut to their first clause and lose their labels. */
    function brief(why) {
        return String(why || "").replace(/^PreArm: /i, "").replace(/^(not ready|can't hand over yet)[:,] */i, "").split(/[.:;(]/)[0].replace(/\bGPS\b/g, "G P S").trim();
    }

    /** HARIS's own remark about a drone, as a spoken line: why it stopped short, or what the drone refused. */
    function remark(text) {
        return String(text).replace(/^Mission cut short: next waypoint is /, "stopped short, the next point is ")
            .replace(/^Vehicle (\w+) command \d+: ?/, "command $1, ").split(/[.;(]/)[0].replace(/\bGPS\b/g, "G P S").replace(/[, ]+$/, "").trim();
    }

    /** Seconds until the battery reaches the share at which the drone lands by itself, from how fast it has fallen in this
     *  flight. Null until enough has been flown and used for the figure to mean something, or if that share isn't known. */
    function timeLeft(d, now, at) {
        var f = d.flight;
        if (!f || now.landsAt == null || now.battery == null) return null;
        var flown = (at - f.at) / 1000, used = f.battery - now.battery;
        if (flown < MEASURE[0] || used < MEASURE[1]) return null;
        return Math.max(0, (now.battery - now.landsAt) / (used / flown));
    }

    /** What changed since the last report, most important first, as [words, urgent]. The first report is only remembered. */
    function changes(d, was, now, at) {
        var out = [], add = function (text, urgent) { out.push([text, !!urgent]); };
        if (!was) return out;
        if (now.quiet && !was.quiet && was.armed) add("link lost", true);
        if (!now.quiet && was.quiet && was.armed) add("link back", true);
        if (now.quiet) return out;

        // The battery, when it matters most
        if (now.low && !was.low) add("battery low, landing itself", true);
        var left = now.armed ? timeLeft(d, now, at) : null;
        var step = null;
        if (now.battery != null && was.battery != null && now.battery < was.battery)
            for (var b = 100 - STEP; b > 0; b -= STEP) if (now.battery < b && was.battery >= b) step = b;
        // Said once a flight, and not beside a battery line that gives the same time
        if (left != null && left < 60 && !d.lastMinute && !now.low && step == null) { d.lastMinute = true; add("under a minute of battery", true); }

        // Who is flying it
        var handed = now.control !== was.control && (now.control === "haris" || was.control === "haris");
        if (handed) add(now.control === "haris" ? "HARIS flying" : now.armed ? "you have control" : "HARIS has let go", now.control !== "haris" && now.armed);
        if (was.waiting && !now.waiting && now.control !== "haris") add("hand-over not taken" + (now.notReady ? ", " + brief(now.notReady) : ""));
        if (now.message && now.message !== was.message) add(remark(now.message));

        // What the pilot did. A mode that HARIS chose, or that a hand-over brought, is covered by the lines above
        if (now.armed !== was.armed) {
            add(now.armed ? "armed" : "disarmed");
            d.flight = now.armed && now.battery != null ? {at: at, battery: now.battery} : null;
            d.lastMinute = false;
        }
        if (now.mode !== was.mode && now.mode && !handed && now.control !== "haris") add(mode(now.mode));

        if (step != null && !(now.low && !was.low)) {
            var low = now.landsAt != null ? now.battery <= now.landsAt + STEP : step <= 30;
            add((low ? "battery low, " : "battery ") + step + " percent" + (left != null ? ", " + span(left) : ""), left != null && left < 60 && !d.lastMinute);
            if (left != null && left < 90) d.lastMinute = true;
        }
        if (!now.armed) onTheGround(d, was, now, at).forEach(function (t) { add(t); });
        return out;
    }

    /** While it waits on the ground: what it is waiting for, said when that changes, GPS again each minute, then "ready to arm". */
    function onTheGround(d, was, now, at) {
        var out = [];
        (now.complaints || []).forEach(function (c) { if ((was.complaints || []).indexOf(c) < 0) out.push("not ready, " + brief(c)); });
        if (now.gps === false && (was.gps !== false || was.armed || at - d.waiting > AGAIN * 1000)) {
            d.waiting = at;
            out.push("G P S configuring, " + now.satellites + " satellite" + (now.satellites === 1 ? "" : "s"));
        }
        if (now.gps === true && was.gps === false) out.push("G P S ready");
        if (now.ready && !was.ready) out.push("ready to arm");
        return out;
    }

    /** Takes what a page knows about one drone now, and says what has changed since it last told. The fields, all optional:
     *  quiet (not heard just now), armed, mode, battery and landsAt (percent), low (it is landing on a low battery),
     *  gps (true, false or unknown), satellites, complaints (the drone's own reasons not to arm), ready (to arm),
     *  control ("haris" or "pilot"), waiting (a hand-over has been asked for), notReady (why it can't be handed over),
     *  and message (HARIS's own remark about it). Paths and tasks are for the page to say, with say(). Returns what it said. */
    function status(name, now) {
        var d = drones[name] = drones[name] || {was: null, flight: null, waiting: 0, lastMinute: false};
        if (now.quiet && d.was) ["armed", "mode", "battery", "gps", "ready", "complaints", "control", "low", "message", "waiting"].forEach(function (k) { now[k] = d.was[k]; });
        var out = changes(d, d.was, now, Date.now());
        d.was = now;
        out.forEach(function (line) { say(name + ", " + line[0], line[1]); });
        return out.map(function (line) { return name + ", " + line[0]; });
    }

    /** Where things stand, in one breath: said when the readouts are turned on. */
    function summary(name) {
        var w = (drones[name] || {}).was;
        if (!w || w.quiet) return name + ", not heard yet";
        return name + ", " + (w.control === "haris" ? "HARIS flying" : (w.armed ? "armed, " : "disarmed, ") + mode(w.mode)) + (w.battery == null ? "" : ", battery " + w.battery + " percent")
            + (!w.armed && w.gps === false ? ", G P S configuring" : !w.armed && w.ready ? ", ready to arm" : "");
    }

    // ----- A dial on the remote as the volume -----
    // The pages pass on the remote's channels as the drone hears them (microseconds, channel 1 first), a few times a second.
    // The dial is found by turning it: the one channel that sweeps from end to end through the values between, which a switch
    // doesn't. Its place is kept in this browser, as is the volume, so a dial or a link that goes missing changes nothing.

    function keep(key, value) {
        try { if (value == null) window.localStorage.removeItem(key); else window.localStorage.setItem(key, String(value)); } catch (e) { /* lasts as long as the page */ }
    }

    function kept(key) {
        try { var v = window.localStorage.getItem(key); return v == null || v === "" || isNaN(Number(v)) ? null : Number(v); } catch (e) { return null; }
    }

    function fresh() { return heard != null && Date.now() - heard < 3000; }

    /** Starts looking for the dial: turn it slowly from one end to the other within half a minute. */
    function findDial() {
        finding = {until: Date.now() + 30000, seen: {}, failed: null};
        listeners.forEach(function (f) { f(); });
    }

    function forgetDial() {
        dial = finding = null;
        keep(DIAL, null);
        listeners.forEach(function (f) { f(); });
    }

    /** Takes the remote's channels (or nothing, when none are heard) and sets the volume from the dial. */
    function channels(list) {
        var now = Date.now(), ok = function (v) { return v >= 800 && v <= 2200; };
        if (!list || !list.length) return;
        heard = now;
        if (finding && !finding.failed) {
            var found = [];
            for (var n = 5; n <= Math.min(16, list.length); n++) {
                if (!ok(list[n - 1])) continue;
                var s = finding.seen[n] = finding.seen[n] || {};
                s[Math.round(list[n - 1] / 25)] = true;
                var values = Object.keys(s).map(Number), lo = Math.min.apply(null, values), hi = Math.max.apply(null, values);
                var between = values.filter(function (v) { return v > lo + 3 && v < hi - 3; }).length;
                if ((hi - lo) * 25 >= 600 && between >= 2) found.push(n);
            }
            if (found.length === 1) { dial = found[0]; keep(DIAL, dial); finding = null; told.at = 0; say("Volume dial found"); }
            else if (found.length > 1) finding.failed = "More than one thing moved. Press the button again and turn only the dial.";
            else if (now > finding.until) finding.failed = "Nothing swept from end to end in half a minute. If the dial is turned and nothing happens here, it has no channel on the remote yet.";
            listeners.forEach(function (f) { f(); });
        }
        if (dial == null || finding || !ok(list[dial - 1])) return;         // no dial, or its channel is missing: the last volume stands
        var v = Math.round(Math.max(0, Math.min(1, (list[dial - 1] - 1000) / 1000)) * 20) / 20;
        if (v !== volume) { volume = v; keep(LOUD, v); told.at = now; listeners.forEach(function (f) { f(); }); }
        // Once the dial has been still for a second after a real change, the new volume is said, at that volume
        else if (told.at && now - told.at >= 1000) {
            if (Math.abs(volume - told.volume) >= 0.1) { say(volume ? "Volume " + Math.round(volume * 100) + " percent" : "Volume off. Link and battery warnings are still said", false, true); told.volume = volume; }
            told.at = 0;
        }
    }

    /** A line about the volume for the page to show, and what its button should say. */
    function dialNote() {
        var loud = "Volume " + Math.round(volume * 100) + "%";
        if (finding && finding.failed) return finding.failed;
        if (finding) return fresh() ? "Turn the dial slowly from one end to the other, and nothing else." : "Waiting to hear the remote through a drone: switch on a drone and the remote.";
        if (dial == null) return loud + ". To set it from a dial on the remote, such as S2, press Find the volume dial with a drone and the remote switched on.";
        return loud + ", from the dial on channel " + dial + " of the remote" + (fresh() ? "" : " (not heard just now, so the last volume stands)")
            + ". At zero the link and battery warnings are still said.";
    }

    /** The volume line and its buttons, for a page to place under its tick box. */
    function dialControls() {
        var p = document.createElement("p"), text = document.createElement("span"), find = document.createElement("button"), drop = document.createElement("button");
        find.type = drop.type = "button";
        drop.textContent = "Stop using the dial";
        find.style.marginLeft = drop.style.marginLeft = "8px";
        find.onclick = findDial;
        drop.onclick = function () { forgetDial(); volume = 1; keep(LOUD, 1); draw(); };
        var draw = function () {
            text.textContent = dialNote();
            find.textContent = dial == null ? "Find the volume dial" : "Find it again";
            find.disabled = !!finding && !finding.failed;
            drop.hidden = dial == null;
        };
        listeners.push(draw);
        setInterval(draw, 1000);
        p.appendChild(text); p.appendChild(find); p.appendChild(drop);
        draw();
        return p;
    }

    /** Called once by each page. A higher rank speaks when several pages are open; changed() is called when the voice is known. */
    function start(options) {
        rank = (options && options.rank) || 0;
        if (options && options.changed) listeners.push(options.changed);
        listen();
        dial = kept(DIAL);
        volume = kept(LOUD) == null ? 1 : Math.max(0, Math.min(1, kept(LOUD)));
        told.volume = volume;
        if (available()) { pick(); window.speechSynthesis.addEventListener("voiceschanged", pick); }
    }

    return {start: start, available: available, on: on, setOn: setOn, say: say, status: status, summary: summary, note: note, silenced: silenced,
        channels: channels, findDial: findDial, dialControls: dialControls, dialNote: dialNote, volume: function () { return volume; },
        forget: function (name) { delete drones[name]; }};
})();

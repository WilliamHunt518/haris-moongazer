/*
 * A drone that HARIS only listens to (watch.html?board=...): what it last reported over its radio link, large enough to read
 * outdoors, and its track. Opened from the Drones page for a drone that is not in a mission; needs no mission and no hand-over.
 *
 * It reads GET /fleet, which tools/vehicles/fleet.py fills, and sends nothing. See docs/real-vehicles.md.
 */
(function () {
    "use strict";

    var $ = function (id) { return document.getElementById(id); };
    var board = new URLSearchParams(location.search).get("board");
    var FIXES = {2: "2D position only", 3: "3D position", 4: "3D position (DGPS)", 5: "3D position (RTK float)", 6: "3D position (RTK)"};
    var track = [], origin = null, drawn = "";

    function tile(name, value, note, bad) {
        var box = document.createElement("div"), dt = document.createElement("dt"), dd = document.createElement("dd"), small = document.createElement("span");
        dt.textContent = name;
        dd.textContent = value;
        small.textContent = note || "";
        dd.append(small);
        box.className = bad ? "bad" : "";
        box.append(dt, dd);
        return [box];
    }

    function el(tag, cls, text) {
        var e = document.createElement(tag);
        if (cls) e.className = cls;
        if (text != null) e.textContent = text;
        [].slice.call(arguments, 3).forEach(function (c) { if (c) e.append(c); });
        return e;
    }

    function clock(seconds) {
        return seconds == null ? "–" : Math.floor(seconds / 60) + ":" + ("0" + Math.round(seconds % 60)).slice(-2);
    }

    var shown = {};
    function once(id, data, make) {
        var key = JSON.stringify(data);
        if (shown[id] === key) return;
        shown[id] = key;
        $(id).replaceChildren.apply($(id), [].concat(make()));
    }

    /** The list for the ground, the line for the air, and what flew before. All worked out by the helper (test_flight.py). */
    function testFlight(d, k) {
        var t = d.testFlight || {}, armed = !!(k && k.armed);
        $("wa-before").hidden = armed;
        once("wa-go", t.go, function () {
            return (t.go || []).map(function (r) {
                var li = el("li", r.ok === false ? "open" : r.ok ? "done" : "", null, el("span", "", r.ok === false ? "○" : r.ok ? "✓" : "·"), el("strong", "", r.what));
                if (r.note) li.append(el("span", "", " " + r.note));
                return li;
            });
        });
        var mine = $("wa-weather").checked && $("wa-stop").checked;
        $("wa-wait").textContent = t.wait || (mine ? "Nothing that HARIS can see is in the way. You arm and fly it with the remote; HARIS only watches."
            : "Nothing that HARIS can see is in the way. Tick the two boxes above when they are true.");
        $("wa-wait").className = t.wait ? "fl-trouble" : "fl-done";
        if (document.activeElement !== $("wa-goal") && $("wa-goal").value !== (t.goal || "") && !$("wa-goal").dataset.typed) $("wa-goal").value = t.goal || "";
        $("wa-said").hidden = !t.said;
        if (t.said) { $("wa-said").textContent = t.said[0]; $("wa-said").className = "wa-said " + t.said[1]; }
        once("wa-earlier", t.earlier, function () {
            if (!(t.earlier || []).length) return el("p", "fl-small", "None yet.");
            var table = el("table", "wa-flights"), head = el("tr");
            ["When", "For", "In the air", "Highest", "Most tilt", "Farthest", "Battery used", "Mostly"].forEach(function (h) { head.append(el("th", "", h)); });
            table.append(head);
            t.earlier.forEach(function (f) {
                var tr = el("tr");
                [f.began.slice(0, 16), f.goal || "–", clock(f.airSeconds), f.highest == null ? "–" : f.highest.toFixed(1) + " m", f.mostTilt == null ? "–" : Math.round(f.mostTilt) + "°",
                    f.farthest == null ? "–" : f.farthest.toFixed(1) + " m", f.batteryUsed == null ? "–" : f.batteryUsed + "%", f.mostlySaid || "stayed on the ground"].forEach(function (v) { tr.append(el("td", "", v)); });
                table.append(tr);
            });
            return table;
        });
    }

    var camera = {src: null, pc: null};

    /** The drone's camera, if an address is kept for it. With none, the whole panel is left out. */
    function showCamera(src) {
        src = src ? String(src).split("${host}").join(location.hostname) : null;
        if (document.activeElement !== $("wa-camera-src") && !$("wa-camera-src").dataset.typed) $("wa-camera-src").value = src || "";
        if (src === camera.src) return;
        if (camera.pc) try { camera.pc.close(); } catch (e) { /* closed */ }
        camera = {src: src, pc: null};
        $("wa-camera").hidden = !src;
        $("wa-video").replaceChildren();
        if (!src) return;
        if (!/whep|\.(mp4|webm|m3u8)(\?|$)/i.test(src)) {              // an MJPEG stream plays as a picture
            var img = el("img");
            img.src = src; img.alt = "The drone's camera";
            return $("wa-video").append(img);
        }
        var v = el("video");
        v.muted = true; v.autoplay = true; v.playsInline = true; v.controls = true;
        $("wa-video").append(v);
        if (/whep/i.test(src)) whep(v, src); else v.src = src;
    }

    /** WebRTC by WHEP, as HARIS's drone screen does it: one offer, one answer, and again after two seconds if it drops. */
    function whep(video, src) {
        if (camera.src !== src) return;
        var pc = camera.pc = new RTCPeerConnection();
        pc.addTransceiver("video", {direction: "recvonly"});
        pc.ontrack = function (e) { if (e.streams && e.streams[0]) video.srcObject = e.streams[0]; };
        var retry = function () {
            if (camera.src !== src || camera.pc !== pc) return;
            try { pc.close(); } catch (e) { /* closed */ }
            setTimeout(function () { whep(video, src); }, 2000);
        };
        pc.onconnectionstatechange = function () { if (pc.connectionState === "failed" || pc.connectionState === "disconnected") retry(); };
        pc.createOffer().then(function (o) { return pc.setLocalDescription(o); })
            .then(function () { return new Promise(function (res) { setTimeout(res, 1000); }); })
            .then(function () { return fetch(src, {method: "POST", headers: {"Content-Type": "application/sdp"}, body: pc.localDescription.sdp}); })
            .then(function (r) { if (!r.ok) throw new Error("WHEP " + r.status); return r.text(); })
            .then(function (sdp) { return pc.setRemoteDescription({type: "answer", sdp: sdp}); })
            .catch(retry);
    }

    // Spoken readouts, so that the pilot can keep their eyes on the drone. The browser's own voice: nothing is sent anywhere.
    var MODES = {ALT_HOLD: "Alt Hold", STABILIZE: "Stabilize", LOITER: "Loiter", LAND: "Landing", RTL: "Return to launch", SMART_RTL: "Smart return to launch",
        BRAKE: "Brake", GUIDED: "Guided", AUTO: "Auto", POSHOLD: "Position hold", ACRO: "Acro", AUTOTUNE: "Auto tune"};
    var STEP = 10;                                           // the battery is said each time it falls past another ten percent
    var MEASURE = [60, 4];                                   // seconds flown and percent used before a time left is worth saying
    var AGAIN = 30;                                          // seconds between reminders while waiting on the ground
    var voice = {was: null, who: null, flight: null, waiting: 0, lastMinute: false};

    /** A British voice that lives on this computer, if there is one; then any British one; then any English one. */
    function pickVoice() {
        if (!window.speechSynthesis) return;
        var all = window.speechSynthesis.getVoices() || [], gb = function (v) { return /^en[-_]GB/i.test(v.lang); }, en = function (v) { return /^en/i.test(v.lang); };
        voice.who = all.filter(function (v) { return gb(v) && v.localService; })[0] || all.filter(gb)[0]
            || all.filter(function (v) { return en(v) && v.localService; })[0] || all.filter(en)[0] || null;
        var note = "This uses the laptop's own voice, so it works without the internet. Turn the laptop's volume up. It is a help, not a warning system: the remote's own alarms come first.";
        if (voice.who && gb(voice.who)) note += " Voice: " + voice.who.name + (voice.who.localService ? "." : ", which may need the internet.");
        else if (all.length) note += " This laptop has no British English voice" + (voice.who ? ", so it uses " + voice.who.name : "")
            + ". To add one on Windows: Settings, Time and language, Speech, Add voices, English (United Kingdom).";
        $("wa-speak-note").textContent = note;
    }

    function say(text) {
        if (!$("wa-speak").checked || !window.speechSynthesis) return;
        var u = new SpeechSynthesisUtterance(text);
        if (voice.who) u.voice = voice.who;
        u.lang = voice.who ? voice.who.lang : "en-GB";
        u.rate = 1.05; u.volume = 1;
        window.speechSynthesis.speak(u);
    }

    function mode(name) {
        return MODES[name] || String(name || "unknown").replace(/_/g, " ").toLowerCase();
    }

    function span(seconds) {
        var m = Math.round(seconds / 60);
        return seconds < 45 ? "under a minute" : seconds < 90 ? "about a minute" : "about " + m + " minutes";
    }

    /** Seconds until the battery reaches the share at which the drone lands by itself, from how fast it has fallen in this
     *  flight. Null until enough has been flown and used for the figure to mean something, or if that share isn't known. */
    function timeLeft(now, at) {
        var f = voice.flight;
        if (!f || now.landsAt == null || now.battery == null) return null;
        var flown = (at - f.at) / 1000, used = f.battery - now.battery;
        if (flown < MEASURE[0] || used < MEASURE[1]) return null;
        return Math.max(0, (now.battery - now.landsAt) / (used / flown));
    }

    /** What changed since the last report, in the order that matters. The first report is only remembered. */
    function changes(was, now, at) {
        var out = [];
        if (!was) return out;
        if (now.quiet && !was.quiet && was.armed) out.push("Link lost");
        if (!now.quiet && was.quiet && was.armed) out.push("Link back");
        if (now.quiet) return out;
        if (now.armed !== was.armed) {
            out.push(now.armed ? "Armed" : "Disarmed");
            voice.flight = now.armed && now.battery != null ? {at: at, battery: now.battery} : null;
            voice.lastMinute = false;
        }
        if (now.mode !== was.mode && now.mode) out.push(mode(now.mode));
        var left = now.armed ? timeLeft(now, at) : null;
        if (now.battery != null && was.battery != null && now.battery < was.battery) {
            var step = null;
            for (var b = 100 - STEP; b > 0; b -= STEP) if (now.battery < b && was.battery >= b) step = b;
            if (step != null) {
                var low = now.landsAt != null ? now.battery <= now.landsAt + STEP : step <= 30;
                out.push((low ? "Battery low, " : "Battery ") + step + " percent" + (left != null ? ", " + span(left) + " to landing" : ""));
                if (left != null && left < 90) voice.lastMinute = true;
            }
        }
        if (left != null && left < 60 && !voice.lastMinute) { voice.lastMinute = true; out.push("Under a minute of battery before it lands by itself"); }
        if (!now.armed) out = out.concat(onTheGround(was, now, at));
        return out;
    }

    /** While it waits on the ground: what it is waiting for, said when that changes and again every half minute, then "Ready to arm". */
    function onTheGround(was, now, at) {
        var out = [];
        (now.complaints || []).forEach(function (c) { if ((was.complaints || []).indexOf(c) < 0) out.push("The drone says: " + c); });
        if (now.gps === false && (was.gps !== false || was.armed || at - voice.waiting > AGAIN * 1000)) {
            voice.waiting = at;
            out.push("Waiting for G P S on the drone. " + now.satellites + " satellite" + (now.satellites === 1 ? "" : "s") + ". Please wait");
        }
        if (now.gps === true && was.gps === false) out.push("G P S ready");
        if (now.ready && !was.ready) out.push("Ready to arm");
        return out;
    }

    function speak(d, k, quiet) {
        var rows = (d.testFlight || {}).go || [], gps = rows.filter(function (r) { return /^GPS/.test(r.what); })[0];
        var complaints = rows.filter(function (r) { return /^The drone says/.test(r.what); }).map(function (r) { return r.what.replace(/^The drone says: "(PreArm: )?/, "").replace(/"$/, ""); });
        var now = {quiet: quiet, armed: !!(k && k.armed), mode: k && k.mode, battery: k && k.battery != null ? Math.round(k.battery * 100) : null,
            landsAt: d.landsAt != null ? Math.round(d.landsAt * 100) : null, gps: gps ? gps.ok : null, satellites: (k && k.satellites) || 0, complaints: complaints};
        // Ready as far as the drone itself goes: heard, a good position, no complaint of its own. The list of checks is on the screen
        now.ready = !quiet && !now.armed && now.gps === true && !complaints.length;
        if (quiet && voice.was) ["armed", "mode", "battery", "gps", "ready", "complaints"].forEach(function (key) { now[key] = voice.was[key]; });
        changes(voice.was, now, Date.now()).forEach(say);
        voice.was = now;
    }

    // The screen is kept on while this page shows a drone: outdoors nobody touches the laptop, and a dark screen shows nothing.
    // The browser lets go of the lock whenever the tab is hidden, so it is asked for again each time the tab comes back.
    var awake = {lock: null, wanted: false, asking: false};

    function stayAwake(wanted) {
        awake.wanted = wanted;
        if (!wanted) {
            if (awake.lock) awake.lock.release().catch(function () { /* gone already */ });
            awake.lock = null;
            $("wa-awake").textContent = "";
            return;
        }
        if (!navigator.wakeLock) {
            $("wa-awake").textContent = "This browser can't keep the screen on" + (window.isSecureContext ? "" : " for a page opened this way (it allows it on localhost and https only)")
                + ". Set the laptop's screen not to turn off while you fly, or touch it now and then.";
            return;
        }
        if (awake.lock || awake.asking || document.visibilityState !== "visible") return;
        awake.asking = true;
        navigator.wakeLock.request("screen").then(function (lock) {
            awake.lock = lock;
            $("wa-awake").textContent = "The screen is kept on while this page is open and in view.";
            lock.addEventListener("release", function () { if (awake.lock === lock) awake.lock = null; });
            if (!awake.wanted) stayAwake(false);
        }).catch(function (e) {
            $("wa-awake").textContent = "The browser wouldn't keep the screen on (" + (e && e.name === "NotAllowedError" ? "it refuses on low battery or in battery saver" : (e && e.message) || "refused")
                + "). Set the laptop's screen not to turn off while you fly, or touch it now and then.";
        }).then(function () { awake.asking = false; });
    }

    function banner(text) {
        $("wa-banner").textContent = text || "";
        $("wa-banner").hidden = !text;
    }

    /** Metres north and east of the first place it was seen. Good to a few centimetres over a field. */
    function metres(p) {
        var k = Math.PI / 180 * 6371000;
        return [(p[0] - origin[0]) * k, (p[1] - origin[1]) * k * Math.cos(origin[0] * Math.PI / 180)];
    }

    function draw(heading) {
        var canvas = $("wa-track"), dpr = window.devicePixelRatio || 1, W = canvas.clientWidth || 600, H = Math.round(Math.min(W * 0.6, 460));
        if (canvas.width !== W * dpr || canvas.height !== H * dpr) { canvas.width = W * dpr; canvas.height = H * dpr; canvas.style.height = H + "px"; }
        var ctx = canvas.getContext("2d");
        ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
        ctx.clearRect(0, 0, W, H);
        var reach = track.reduce(function (m, p) { return Math.max(m, Math.abs(p[0]), Math.abs(p[1])); }, 4) * 1.25;
        var scale = Math.min(W, H) / 2 / reach, x = function (p) { return W / 2 + p[1] * scale; }, y = function (p) { return H / 2 - p[0] * scale; };
        // Rings every so many metres, so that distance can be read off
        var step = [1, 2, 5, 10, 20, 50, 100, 200, 500].filter(function (s) { return reach / s <= 5; })[0] || 1000;
        ctx.strokeStyle = "#c9d3dc"; ctx.fillStyle = "#5b6b78"; ctx.lineWidth = 1; ctx.font = "12px sans-serif";
        for (var r = step; r * scale < Math.max(W, H); r += step) {
            ctx.beginPath(); ctx.arc(W / 2, H / 2, r * scale, 0, 2 * Math.PI); ctx.stroke();
            if (r * scale < H / 2 - 4) ctx.fillText(r + " m", W / 2 + 4, H / 2 - r * scale - 3);
        }
        ctx.fillText("N", W / 2 - 4, 14);
        ctx.fillStyle = "#0d2a40"; ctx.beginPath(); ctx.arc(W / 2, H / 2, 3, 0, 2 * Math.PI); ctx.fill();
        if (!track.length) return;
        ctx.strokeStyle = "#0d2a40"; ctx.lineWidth = 2; ctx.beginPath();
        track.forEach(function (p, i) { if (i) ctx.lineTo(x(p), y(p)); else ctx.moveTo(x(p), y(p)); });
        ctx.stroke();
        var last = track[track.length - 1], a = (heading || 0) * Math.PI / 180;
        ctx.save(); ctx.translate(x(last), y(last)); ctx.rotate(a);
        ctx.fillStyle = "#e8590c"; ctx.beginPath(); ctx.moveTo(0, -11); ctx.lineTo(7, 8); ctx.lineTo(0, 4); ctx.lineTo(-7, 8); ctx.closePath(); ctx.fill();
        ctx.restore();
    }

    function show(r) {
        var s = r.state || {};
        var d = (s.drones || []).filter(function (x) { return x.board === board; })[0];
        var k = (s.links || []).filter(function (x) { return x.board === board; })[0];
        if (d) { $("wa-name").textContent = d.name; document.title = d.name + " · test flight · HARIS"; }
        if (!r.running) return banner("The drone helper isn't running on this computer, so nothing is arriving. Start it, then this page carries on.");
        if (!board || !d) return banner("This drone isn't on this computer's list. Open it from the Drones page.");
        var quiet = !k || k.heard == null || k.heard > 5;
        banner(!k ? "Nothing has been heard from " + d.name + " on any radio link since the helper started. Is it switched on, and is its radio link listed on the Drones page?"
            : quiet ? "Nothing heard from " + d.name + " for " + Math.round(k.heard || 0) + " seconds. What is shown below is the last that arrived." : "");
        speak(d, k, quiet);
        stayAwake(true);
        testFlight(d, k);
        showCamera(d.camera);
        $("wa-who").textContent = k && k.control === "haris" ? "HARIS is flying this drone in a mission. Move the mode switch on the remote to take it back."
            : "HARIS is only listening to this drone. It sends it nothing, and the pilot flies it with the remote.";
        if (!k) return;
        var pos = k.signal && k.signal.position, key = JSON.stringify([k.alt, k.mode, k.armed, k.battery, k.fix, k.satellites, k.heading, Math.round(k.heard || 0), k.control, k.steady, k.drift, k.flying]);
        if (pos) {
            origin = origin || pos;
            var m = metres(pos), last = track[track.length - 1];
            if (!last || Math.hypot(m[0] - last[0], m[1] - last[1]) > 0.3) track.push(m);
            if (track.length > 5000) track.splice(0, 1000);
        }
        if (key !== drawn) {
            drawn = key;
            var st = k.steady || {};
            $("wa-tiles").replaceChildren.apply($("wa-tiles"), [].concat(
                tile("Height", k.alt == null ? "–" : (Math.round(k.alt * 10) / 10) + " m", "above where it took off"),
                tile("Tilt", st.tilt == null ? "–" : Math.round(st.tilt) + "°", st.tiltMost == null ? "not arriving" : "most in the last 5 s: " + Math.round(st.tiltMost) + "°", st.tiltMost > 30),
                tile("Mode", k.mode || "?", k.armed ? "armed" : "disarmed", false),
                tile("Battery", k.battery == null ? "–" : Math.round(k.battery * 100) + "%", "", k.battery != null && k.battery < 0.3),
                tile("GPS", String(k.satellites || 0), "satellites, " + (FIXES[k.fix] || "no position yet") + (k.hdop != null && k.hdop < 50 ? ", spread " + k.hdop.toFixed(1) + (k.hdop <= 1.5 ? " (good)" : " (poor)") : ""), !(k.fix >= 3)),
                tile("Heading", k.heading == null ? "–" : Math.round(k.heading) + "°", "0° is north"),
                tile("Drift", k.drift == null ? "–" : k.drift.toFixed(1) + " m", "from where it was armed"),
                tile("Flying for", clock(k.flying), k.armed ? "since it was armed" : "not armed"),
                tile("Last heard", quiet ? Math.round(k.heard || 0) + " s ago" : "now", "on " + k.address, quiet),
                tile("Who is flying", k.control === "haris" ? "HARIS" : "The pilot", k.control === "haris" ? "the mode switch takes it back" : "with the remote")));
        }
        $("wa-position").textContent = pos ? "Position now: " + pos[0].toFixed(6) + ", " + pos[1].toFixed(6) + ". Shown on this screen only: it isn't kept with the flight or in the details lines." : "";
        $("wa-track-note").textContent = pos ? "" : "No position yet: the track starts when the drone has a 3D GPS position.";
        draw(k.heading);
    }

    (function poll() {
        fetch("fleet", {cache: "no-store"}).then(function (r) { return r.json(); }).then(show).catch(function () {
            banner("HARIS isn't answering.");
        }).then(function () { setTimeout(poll, 700); });
    })();
    window.addEventListener("resize", function () { draw(); });
    document.addEventListener("visibilitychange", function () { if (document.visibilityState === "visible" && awake.wanted) stayAwake(true); });
    if (window.speechSynthesis) { pickVoice(); window.speechSynthesis.addEventListener("voiceschanged", pickVoice); }
    if (!window.speechSynthesis) { $("wa-speak").disabled = true; $("wa-speak-note").textContent = "This browser has no voice, so the page can't speak. Chrome and Edge on Windows have one."; }
    $("wa-speak").addEventListener("change", function () {
        var w = voice.was;
        if (this.checked) {
            pickVoice();
            say("Readouts on. " + (!w || w.quiet ? "Nothing heard from the drone yet." : (w.armed ? "Armed, " : "Disarmed, ") + mode(w.mode) + (w.battery == null ? "." : ", battery " + w.battery + " percent.")
                + (!w.armed && w.gps === false ? " Waiting for G P S on the drone." : !w.armed && w.ready ? " Ready to arm." : "")));
            voice.waiting = Date.now();
        }
        else if (window.speechSynthesis) window.speechSynthesis.cancel();
    });
    $("wa-goal").addEventListener("input", function () { $("wa-goal").dataset.typed = "1"; });
    $("wa-camera-src").addEventListener("input", function () { $("wa-camera-src").dataset.typed = "1"; });
    $("wa-camera-src").addEventListener("change", function () {
        delete $("wa-camera-src").dataset.typed;
        fetch("fleet/action", {method: "POST", headers: {"Content-Type": "application/json", "X-HARIS-Fleet": "1"},
            body: JSON.stringify({type: "camera", board: board, src: $("wa-camera-src").value.trim()})});
    });
    $("wa-goal").addEventListener("change", function () {
        fetch("fleet/action", {method: "POST", headers: {"Content-Type": "application/json", "X-HARIS-Fleet": "1"},
            body: JSON.stringify({type: "flightGoal", board: board, goal: $("wa-goal").value})});
    });
})();

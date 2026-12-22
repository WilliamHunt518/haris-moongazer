/*
 * Signal page (range.html): how well the radio reaches a real drone, on a phone.
 *
 * tools/vehicles/range_walk.py on the laptop works out the state of the link and records range walks; this page shows
 * them (GET /range, once a second) and starts, marks and stops a walk (POST /range/action). It asks only for the samples
 * it doesn't have yet, so a phone that was out of touch catches up when it comes back. See docs/real-vehicles.md.
 */
(function () {
    "use strict";

    var $ = function (id) { return document.getElementById(id); };
    var chosen = null;              // address of the radio shown
    var walk = null, samples = [];  // the walk, and all its samples: [seconds, contact, metres, down, up, received]
    var last = null, answered = 0;  // the latest answer, and when it came
    var wasLost = false, drawnKey = "";

    var STATES = {
        good: ["good", "In contact", ""],
        weak: ["weak", "Weak signal", "Getting close to the limit."],
        lost: ["bad", "Drone lost", "The laptop hears the remote, but nothing comes from the drone."],
        silent: ["bad", "Nothing arriving", "Either the drone is out of range, or the laptop has lost the remote."],
        noRadio: ["bad", "Laptop lost the remote", "This isn't the drone's range. Check the Bluetooth or cable between the laptop and the remote."],
        waiting: ["", "No drone yet", "The remote is on. Switch the drone on."],
        nothing: ["", "Nothing heard yet", "Switch on the remote and the drone, and check the radio on the laptop's Drones page."],
        off: ["", "Radio not open", "The laptop can't open this radio, or is just starting. Its Drones page says more."]
    };

    function shown(n, unit) { return n == null ? "–" : n + (unit || ""); }
    function clock(s) { s = Math.round(s); return Math.floor(s / 60) + ":" + String(s % 60).padStart(2, "0"); }
    function inContact(state) { return state === "good" || state === "weak"; }

    function act(action) {
        return fetch("range/action", {
            method: "POST", headers: {"Content-Type": "application/json", "X-HARIS-Fleet": "1"}, body: JSON.stringify(action)
        });
    }

    function press(button, action) {
        button.disabled = true;
        act(action).then(function (r) { if (!r.ok) throw new Error(); if (navigator.vibrate) navigator.vibrate(40); })
            .catch(function () { $("rg-why").textContent = "That button press didn't reach the laptop. Try again."; })
            .then(function () { setTimeout(function () { button.disabled = false; render(); }, 1500); });
    }

    // ---------------------------------------------------------------------------------------------------------
    // The phone's own position, for when the remote moves and the drone stays. Browsers give it only to secure pages.

    var watching = null, placeProblem = "", place = null, placedAt = 0;
    function moving() { return document.querySelector("[name=moving]:checked").value; }

    function watchPlace(on) {
        if (on && watching == null && window.isSecureContext && navigator.geolocation) {
            watching = navigator.geolocation.watchPosition(function (p) {
                placeProblem = p.coords.accuracy > 30 ? "The phone's position is only good to " + Math.round(p.coords.accuracy) + " m so far." : "";
                place = p.coords;
                placedAt = Date.now();
            }, function (e) { place = null; placeProblem = "The phone won't give its position: " + e.message; },
            {enableHighAccuracy: true, maximumAge: 1000});
        } else if (!on && watching != null) {
            navigator.geolocation.clearWatch(watching);
            watching = place = null;
        }
        // Repeated, because a phone that stands still may not report its position again
        if (watching != null && place && Date.now() - placedAt < 60000)
            act({type: "phone", lat: place.latitude, lng: place.longitude}).catch(function () { /* the banner shows it */ });
    }

    // ---------------------------------------------------------------------------------------------------------
    // Showing it

    function current() {
        var links = (last && last.links) || [];
        return links.find(function (l) { return l.address === chosen; }) || links[0] || null;
    }

    function chain(phone, laptop, drone) {
        var key = [phone, laptop, drone].join();
        if ($("rg-chain").dataset.key === key) return;
        $("rg-chain").dataset.key = key;
        $("rg-chain").replaceChildren.apply($("rg-chain"), [["Phone", ""], ["Laptop", phone], ["Remote", laptop], ["Drone", drone]].map(function (x) {
            var li = document.createElement("li");
            li.className = x[1];
            li.textContent = x[0];
            if (x[1]) li.setAttribute("aria-label", x[0] + ": " + ({good: "reached", weak: "weak", bad: "not reached", off: "not known"}[x[1]]));
            return li;
        }));
    }

    function banner(kind, word, why) {
        $("rg-state").className = "rg-state " + kind;
        if ($("rg-word").textContent !== word) $("rg-word").textContent = word;
        if ($("rg-why").textContent !== why) $("rg-why").textContent = why;
    }

    function render() {
        var link = current(), away = Date.now() - answered > 4000, on = !away && last && last.running;
        var active = walk && walk.active, state = on && link ? link.contact : null;

        if (away) {
            banner("bad", "Phone lost the laptop", (active ? "The laptop is still recording. " : "") + "The phone and laptop have to be on the same network.");
            chain("bad", "off", "off");
        } else if (!last.running) {
            banner("", "Helper not running", "Start tools/vehicles/fleet.py on the laptop.");
            chain("good", "off", "off");
        } else if (!link) {
            banner("", "No radio yet", "Add the remote's radio on the laptop's Drones page.");
            chain("good", "off", "off");
        } else {
            var s = STATES[state] || STATES.off, why = s[2];
            if (inContact(state) && link.down == null && link.up == null)
                why = "No signal strength from the radio. In the remote's mLRS settings, set Tx Snd RadioStat to 1 Hz.";
            if (link.armed) why = "The drone is ARMED. Disarm it and take the props off before a range walk.";
            banner(s[0], s[1], why);
            chain("good", inContact(state) || state === "lost" || state === "waiting" ? "good" : state === "noRadio" || state === "silent" ? "bad" : "off",
                inContact(state) ? state : state === "lost" || state === "silent" ? "bad" : "off");
        }

        var lost = state === "lost" || state === "silent";
        if (lost && !wasLost && navigator.vibrate) navigator.vibrate([300, 150, 300]);
        if (state) wasLost = lost;

        var heard = inContact(state) ? link : {};
        $("rg-down").textContent = shown(heard.down, " dBm");
        $("rg-up").textContent = shown(heard.up, " dBm");
        $("rg-received").textContent = shown(heard.received, "%");
        $("rg-gps").textContent = inContact(state) ? (link.placed ? link.satellites + " sats" : "No fix") + " · " + (link.battery == null ? "–" : Math.round(link.battery * 100) + "%") : "–";

        var now = samples[samples.length - 1], d = active && !away && now ? now[2] : null;
        var before = d == null && active && !away ? lastDistance() : null;
        $("rg-distance-label").textContent = !active ? "Distance (start a walk to measure it)" : before != null ? "Last known distance" :
            walk.moving === "remote" ? "From the drone" : "From the start";
        $("rg-distance").textContent = d != null ? Math.round(d) + " m" : before != null ? Math.round(before) + " m" : "–";

        $("rg-begin").hidden = !!active;
        if (!active) {
            $("rg-start").disabled = !inContact(state) || !!link.armed;
            $("rg-start").textContent = walk ? "Start a new walk" : "Start walk";
            $("rg-hint").textContent = last && last.note || hint(link, state);
        }
        renderWalk(active);
    }

    function hint(link, state) {
        if (!inContact(state)) return "You can start once the drone is in contact.";
        if (moving() === "remote") {
            if (!window.isSecureContext) return "This address doesn't let the phone share its position, so there will be no distances, only signal over time. " +
                "To get them, see \"Signal on your phone\" in docs/real-vehicles.md.";
            return placeProblem || (last.phone ? "Stand next to the drone, then press Start." : "Waiting for the phone's position. Allow it if the phone asks.");
        }
        return link.placed ? "Put the drone next to the remote, then press Start. Distance is measured from there."
            : "The drone has no GPS fix yet. Wait for it, or distances will be missing at first.";
    }

    function lastDistance() {
        for (var i = samples.length - 1; i >= 0; i--) if (samples[i][2] != null) return samples[i][2];
        return null;
    }

    function result() {
        if (!walk) return "";
        var m = function (d) { return d == null ? "an unknown distance" : Math.round(d) + " m"; }, bits = [];
        if (!walk.losses.length) bits.push(walk.furthest == null ? "Not lost so far. No distances yet." : "Not lost so far. In contact out to " + m(walk.furthest) + ".");
        walk.losses.slice(0, 5).forEach(function (l) {
            bits.push("Lost at " + m(l.at) + (l.until == null ? (walk.active ? ", not back yet." : ", and not back by the end.")
                : ", back" + (l.back == null ? "" : " at " + m(l.back)) + " after " + Math.round(l.until - l.since) + " s."));
        });
        if (walk.losses.length > 5) bits.push("And " + (walk.losses.length - 5) + " more times.");
        if (walk.losses.length && walk.furthest != null) bits.push("Furthest contact: " + m(walk.furthest) + ".");
        if (!walk.active) bits = bits.map(function (b) { return b.replace("Not lost so far", "Never lost"); });
        return bits.join(" ");
    }

    function renderWalk(active) {
        $("rg-walk").hidden = !walk;
        if (!walk) return;
        var end = samples.length ? samples[samples.length - 1][0] : 0;
        $("rg-title").textContent = (active ? "Recording " : "Walk with ") + walk.name + " · " + clock(end);
        $("rg-result").textContent = result();
        $("rg-buttons").hidden = !active;
        $("rg-mark").textContent = walk.marks.length ? "Mark this spot (" + walk.marks.length + ")" : "Mark this spot";
        $("rg-file").textContent = "Saved on the laptop: local-data/drones/range-walks/" + walk.file;
        var key = [walk.id, samples.length, walk.losses.length, $("rg-chart").clientWidth].join();
        if (key !== drawnKey) { drawnKey = key; draw(); }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Signal against distance (or against time, when there are no distances): the average in each step

    function nice(x) {
        var p = Math.pow(10, Math.floor(Math.log10(x)));
        return [1, 2, 5, 10].map(function (k) { return k * p; }).find(function (k) { return k >= x; });
    }

    function average(list) {
        list = list.filter(function (v) { return v != null; });
        return list.length ? list.reduce(function (a, b) { return a + b; }, 0) / list.length : null;
    }

    function draw() {
        var W = $("rg-chart").clientWidth, H = 240, L = 40, R = 12, T = 24, B = 34;
        var far = samples.some(function (s) { return s[2] != null; });
        var points = samples.filter(function (s) { return inContact(s[1]) && (s[3] != null || s[4] != null) && (!far || s[2] != null); });
        if (!W || points.length < 2) { $("rg-chart").replaceChildren(); $("rg-table").replaceChildren(); return; }
        var X = function (s) { return far ? s[2] : s[0] / 60; };
        var losses = walk.losses.map(function (l) { return far ? l.at : l.since / 60; }).filter(function (v) { return v != null; });
        var most = Math.max.apply(null, points.map(X).concat(losses, far ? 10 : 0.5));
        var bin = nice(most / 30), bins = [];
        points.forEach(function (s) { var i = Math.floor(X(s) / bin); (bins[i] = bins[i] || []).push(s); });
        bins = bins.map(function (list, i) {
            return {x: (i + 0.5) * bin, from: i * bin, down: average(list.map(function (s) { return s[3]; })), up: average(list.map(function (s) { return s[4]; })),
                received: average(list.map(function (s) { return s[5]; }))};
        }).filter(Boolean);

        var values = bins.map(function (b) { return b.down; }).concat(bins.map(function (b) { return b.up; }), last.weakDbm).filter(function (v) { return v != null; });
        var lo = Math.floor(Math.min.apply(null, values) / 10) * 10, hi = Math.ceil(Math.max.apply(null, values) / 10) * 10, end = most * 1.04;
        var x = function (v) { return L + v / end * (W - L - R); }, y = function (v) { return T + (hi - v) / (hi - lo) * (H - T - B); };
        var NS = "http://www.w3.org/2000/svg", svg = document.createElementNS(NS, "svg");
        function add(tag, attrs, text) {
            var e = document.createElementNS(NS, tag);
            Object.keys(attrs).forEach(function (k) { e.setAttribute(k, attrs[k]); });
            if (text != null) e.textContent = text;
            svg.appendChild(e);
            return e;
        }
        svg.setAttribute("viewBox", "0 0 " + W + " " + H);
        svg.setAttribute("role", "img");
        svg.setAttribute("aria-label", "Signal strength against " + (far ? "distance" : "time") + ". The table below has the numbers.");
        for (var v = lo; v <= hi; v += 10) {
            add("line", {class: "grid", x1: L, x2: W - R, y1: y(v), y2: y(v)});
            add("text", {x: L - 6, y: y(v) + 4, "text-anchor": "end"}, v);
        }
        var step = nice(end / 5);
        for (var t = 0; t <= end; t += step) add("text", {x: x(t), y: H - B + 18, "text-anchor": "middle"}, +t.toFixed(2));
        add("text", {x: W - R, y: H - 2, "text-anchor": "end"}, far ? "metres" : "minutes");
        add("text", {x: 0, y: 12}, "dBm");
        add("line", {class: "weak", x1: L, x2: W - R, y1: y(last.weakDbm), y2: y(last.weakDbm)});
        add("text", {x: W - R - 4, y: y(last.weakDbm) - 5, "text-anchor": "end"}, "weak below this line");
        ["down", "up"].forEach(function (k) {
            var pen = false, path = "", before = null;
            bins.forEach(function (b) {
                if (before != null && losses.some(function (l) { return !far && l >= before && l <= b.x; })) pen = false;      // a gap where it was lost
                if (b[k] != null) path += (pen ? "L" : "M") + x(b.x).toFixed(1) + " " + y(b[k]).toFixed(1);
                pen = b[k] != null;
                before = b.x;
            });
            add("path", {class: k, d: path});
        });
        losses.forEach(function (l, i) {
            add("line", {class: "lost", x1: x(l), x2: x(l), y1: T, y2: H - B});
            if (!i) add("text", {class: "lostlabel", x: x(l) + (x(l) > W / 2 ? -5 : 5), y: T - 6, "text-anchor": x(l) > W / 2 ? "end" : "start"}, losses.length > 1 ? "lost (" + losses.length + " times)" : "lost");
        });

        var cursor = add("line", {class: "cursor", x1: 0, x2: 0, y1: T, y2: H - B, visibility: "hidden"});
        var read = document.createElement("div");
        read.className = "rg-read";
        read.textContent = "Tap the chart to read a value.";
        function dbm(v) { return v == null ? "–" : Math.round(v) + " dBm"; }
        svg.addEventListener("pointermove", point);
        svg.addEventListener("pointerdown", point);
        function point(e) {
            var at = (e.clientX - svg.getBoundingClientRect().left - L) / (W - L - R) * end;
            var b = bins.reduce(function (a, c) { return Math.abs(c.x - at) < Math.abs(a.x - at) ? c : a; });
            cursor.setAttribute("x1", x(b.x)); cursor.setAttribute("x2", x(b.x)); cursor.setAttribute("visibility", "visible");
            read.textContent = "At " + span(b) + ": drone to remote " + dbm(b.down) + ", remote to drone " + dbm(b.up);
        }
        function span(b) { return +b.from.toFixed(2) + "–" + +(b.from + bin).toFixed(2) + (far ? " m" : " min"); }

        var legend = document.createElement("div");
        legend.className = "rg-legend";
        [["down", "Drone to remote (telemetry)"], ["up", "Remote to drone (your sticks)"]].forEach(function (k) {
            var s = document.createElement("span"), i = document.createElement("i");
            i.className = k[0];
            s.append(i, k[1]);
            legend.append(s);
        });
        $("rg-chart").replaceChildren(legend, svg, read);

        var rows = [[far ? "Distance" : "Time", "Drone to remote", "Remote to drone", "Arriving"]].concat(bins.map(function (b) {
            return [span(b), dbm(b.down), dbm(b.up), b.received == null ? "–" : Math.round(b.received) + "%"];
        }));
        $("rg-table").replaceChildren.apply($("rg-table"), rows.map(function (r, i) {
            var tr = document.createElement("tr");
            r.forEach(function (c) { var td = document.createElement(i ? "td" : "th"); td.textContent = c; tr.append(td); });
            return tr;
        }));
    }

    // ---------------------------------------------------------------------------------------------------------
    // Asking the laptop

    function take(r) {
        last = r;
        answered = Date.now();
        var links = r.links || [], select = $("rg-link");
        var options = links.map(function (l) { return [l.address, l.name ? l.name + " (" + l.address + ")" : l.address]; });
        if (select.dataset.key !== JSON.stringify(options)) {
            select.dataset.key = JSON.stringify(options);
            select.replaceChildren.apply(select, options.map(function (o) { return new Option(o[1], o[0], false, o[0] === chosen); }));
        }
        select.hidden = links.length < 2;
        if (r.walk) {
            // An answer can overlap with what is already here, if the one before it came late
            samples = (walk && walk.id === r.walk.id ? samples.slice(0, r.walk.from) : []).concat(r.walk.samples);
            if (!walk || walk.id !== r.walk.id) chosen = r.walk.active ? r.walk.address : chosen;
            walk = r.walk;
        } else if (r.running) {
            walk = null;
            samples = [];
        }
    }

    function poll() {
        var stop = new AbortController(), timer = setTimeout(function () { stop.abort(); }, 3000);
        fetch("range?walk=" + (walk ? walk.id : "") + "&have=" + samples.length, {cache: "no-store", signal: stop.signal}).then(function (r) {
            return r.json().then(function (j) { if (!r.ok) throw new Error(j.error); take(j); });
        }).catch(function () { /* render() shows how old the last answer is */ }).then(function () {
            clearTimeout(timer);
            watchPlace((walk && walk.active ? walk.moving : moving()) === "remote");
            render();
            setTimeout(poll, 1000);
        });
    }

    $("rg-link").addEventListener("change", function () { chosen = this.value; render(); });
    $("rg-start").addEventListener("click", function () { press(this, {type: "walkStart", address: current().address, moving: moving()}); });
    $("rg-mark").addEventListener("click", function () { press(this, {type: "walkMark", walk: walk.id}); });
    $("rg-stop").addEventListener("click", function () { press(this, {type: "walkStop", walk: walk.id}); });
    document.querySelectorAll("[name=moving]").forEach(function (r) { r.addEventListener("change", render); });
    window.addEventListener("resize", render);

    // Keep the screen on, where the browser allows it (secure pages only)
    var awake = null;
    function keepAwake() {
        if (!navigator.wakeLock || document.hidden || awake) return;
        navigator.wakeLock.request("screen").then(function (l) {
            awake = l;
            l.addEventListener("release", function () { awake = null; });
        }).catch(function () { /* not now */ });
    }
    document.addEventListener("visibilitychange", keepAwake);
    document.addEventListener("pointerdown", keepAwake);
    keepAwake();
    poll();
})();

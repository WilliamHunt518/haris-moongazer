/*
 * Recorded flights (recordings.html): choose a flight that was kept and watch it again.
 *
 * The server plays it (server.controller.ReplayController): this page asks five times a second where the vehicles are, draws
 * them over their ways, and sends play, pause, the moment and the speed. A 3D companion that is connected is shown the same
 * moment, and its view from one vehicle can be shown here. Nothing on this page reaches a drone. See docs/recorded-flights.md.
 */
(function () {
    "use strict";

    var COLOURS = ["#1c5a85", "#c25e00", "#2f7d10", "#8a3fa0", "#a32020", "#0f7b7b", "#6b5b00", "#55606b"];
    var SPEEDS = [0.25, 0.5, 1, 2, 5, 10, 30];
    var $ = function (id) { return document.getElementById(id); };
    var flights = [], now = {}, tracks = null, dragging = false, lookedAt = 0, pictureUrl = null, fetching = false;

    function ask(method, path, body) {
        return fetch(path, {method: method, headers: body ? {"Content-Type": "application/json"} : {}, body: body ? JSON.stringify(body) : undefined})
            .then(function (r) {
                return r.json().catch(function () { return {}; }).then(function (j) {
                    if (!r.ok) throw new Error(j.error || "HARIS said " + r.status);
                    return j;
                });
            });
    }

    function el(tag, attrs) {
        var e = document.createElement(tag);
        Object.keys(attrs || {}).forEach(function (k) { if (k === "class") e.className = attrs[k]; else e.setAttribute(k, attrs[k]); });
        for (var i = 2; i < arguments.length; i++) if (arguments[i] != null) e.append(arguments[i]);
        return e;
    }

    function clock(s) {
        s = Math.max(0, Math.floor(s));
        var h = Math.floor(s / 3600), m = Math.floor(s % 3600 / 60), sec = ("0" + s % 60).slice(-2);
        return h ? h + ":" + ("0" + m).slice(-2) + ":" + sec : m + ":" + sec;
    }

    function length(m) {
        return m >= 1000 ? (m / 1000).toFixed(1) + " km" : Math.round(m) + " m";
    }

    var KINDS = {"mission": "Mission", "example": "Example", "path flown with the remote": "Path flown with the remote", "path from the drone's log": "Path from the drone's log",
        "drone log": "From the drone's own log"};

    function about(f) {
        var when = f.source === "example" ? "" : new Date(f.started).toLocaleString([], {day: "numeric", month: "short", year: "numeric", hour: "2-digit", minute: "2-digit"}) + " · ";
        return when + clock(f.duration) + " · " + (f.vehicles === 1 ? "1 vehicle" : f.vehicles + " vehicles");
    }

    // ----- The list -----

    function drawList() {
        var list = $("rc-flights");
        list.replaceChildren();
        if (!flights.length) list.append(el("li", {class: "none"}, "No flights yet. Run a mission for more than ten seconds and it appears here."));
        flights.forEach(function (f) {
            var b = el("button", {type: "button", "aria-current": String(f.id === now.open)},
                el("strong", {}, f.name),
                el("span", {}, about(f)),
                el("span", {class: "rc-pill" + (f.real ? " real" : "")}, f.real ? "Real drone · " + (KINDS[f.source] || f.source) : KINDS[f.source] || f.source));
            b.addEventListener("click", function () { open(f.id); });
            list.append(el("li", {}, b));
        });
    }

    function refreshList() {
        return ask("GET", "recordings").then(function (r) {
            flights = r.flights;
            show(r.now);
            drawList();
        }).catch(trouble);
    }

    function trouble(e) {
        $("rc-banner").hidden = false;
        $("rc-banner").textContent = e && e.message ? e.message : String(e);
    }

    function open(id) {
        $("rc-banner").hidden = true;
        ask("POST", "recordings/open", {id: id}).then(function (s) {
            tracks = null;
            show(s);
            drawList();
        }).catch(trouble);
    }

    function set(change) {
        return ask("POST", "recordings/set", change).then(show).catch(trouble);
    }

    // ----- What is open -----

    function show(s) {
        var was = now.open;
        now = s || {};
        var c = now.companion || {};
        $("rc-companion").textContent = c.connected ? "3D view: " + c.name + " is showing " + (now.open ? "this flight" : "the mission") : "3D view: not running";
        $("rc-companion").className = "rc-chip" + (c.connected ? " on" : "");
        if (now.flying && !now.open) trouble(now.flying + " is in the air. The 3D view stays with it until it has landed, so no flight can be watched now.");
        $("rc-player").hidden = !now.open;
        $("rc-none").hidden = !!now.open;
        if (was !== now.open) {
            tracks = null;
            drawList();
        }
        if (!now.open) return;
        if (!tracks || tracks.open !== now.open) {
            if (!fetching) {
                fetching = true;
                ask("GET", "recordings/tracks").then(function (t) { tracks = t; fillAgents(); draw(); }).catch(function () {}).then(function () { fetching = false; });
            }
        }
        $("rc-name").textContent = now.name;
        $("rc-about").textContent = (KINDS[now.source] || now.source) + " · " + about({source: now.source, started: now.started, duration: now.duration, vehicles: tracks ? tracks.tracks.length : now.vehicles.length})
            + (now.terrain ? "" : " · no 3D place for it yet, so the ground is flat");
        $("rc-play").textContent = now.playing ? "Pause" : "Play";
        $("rc-play").setAttribute("aria-label", now.playing ? "Pause" : "Play");
        if (!dragging) {
            $("rc-time").max = now.duration;
            $("rc-time").value = now.t;
        }
        $("rc-clock").textContent = clock(dragging ? +$("rc-time").value : now.t) + " / " + clock(now.duration);
        if (document.activeElement !== $("rc-speed")) $("rc-speed").value = String(now.speed);
        draw();
        look();
    }

    function fillAgents() {
        var chosen = $("rc-agent").value;
        $("rc-agent").replaceChildren();
        tracks.tracks.forEach(function (k) { $("rc-agent").append(el("option", {value: k.id}, k.id)); });
        if (tracks.tracks.some(function (k) { return k.id === chosen; })) $("rc-agent").value = chosen;
        follow();
    }

    // Which vehicle the companion's window should stay with: the one chosen here, unless the box is unticked
    function follow() {
        var want = $("rc-follow").checked ? $("rc-agent").value : "";
        if (now.open && (now.follow || "") !== want) set({follow: want});
    }

    // ----- The drawing: metres from the middle, north at the top -----

    var view = null;

    function fit(canvas) {
        var ratio = window.devicePixelRatio || 1, w = canvas.clientWidth, h = canvas.clientHeight;
        if (canvas.width !== Math.round(w * ratio) || canvas.height !== Math.round(h * ratio)) {
            canvas.width = Math.round(w * ratio);
            canvas.height = Math.round(h * ratio);
        }
        var g = canvas.getContext("2d");
        g.setTransform(ratio, 0, 0, ratio, 0, 0);
        return {g: g, w: w, h: h};
    }

    function draw() {
        var canvas = $("rc-plot");
        if (!tracks || !canvas.clientWidth) return;
        var c = fit(canvas), g = c.g;
        var lat0 = tracks.centre ? tracks.centre.lat : tracks.tracks[0].points[0][1], lng0 = tracks.centre ? tracks.centre.lng : tracks.tracks[0].points[0][2];
        var east = function (lng) { return (lng - lng0) * 111320 * Math.cos(lat0 * Math.PI / 180); }, north = function (lat) { return (lat - lat0) * 111320; };
        var x0 = Infinity, x1 = -Infinity, y0 = Infinity, y1 = -Infinity;
        tracks.tracks.forEach(function (k) {
            k.points.forEach(function (p) {
                x0 = Math.min(x0, east(p[2])); x1 = Math.max(x1, east(p[2]));
                y0 = Math.min(y0, north(p[1])); y1 = Math.max(y1, north(p[1]));
            });
        });
        var pad = 44, span = Math.max(x1 - x0, 20), rise = Math.max(y1 - y0, 20);
        var scale = Math.min((c.w - 2 * pad) / span, (c.h - 2 * pad) / rise);
        var X = function (lng) { return c.w / 2 + (east(lng) - (x0 + x1) / 2) * scale; }, Y = function (lat) { return c.h / 2 - (north(lat) - (y0 + y1) / 2) * scale; };
        view = {X: X, Y: Y};
        g.clearRect(0, 0, c.w, c.h);
        ground(canvas, g, c, X, Y, [lat0, lng0, x0, x1, y0, y1].join());

        // A scale bar of a round length, and north
        var bar = [1, 2, 5, 10, 20, 50, 100, 200, 500, 1000, 2000, 5000, 10000].filter(function (m) { return m * scale <= c.w / 4; }).pop() || 1;
        g.strokeStyle = g.fillStyle = "#5a6b76";
        g.lineWidth = 2;
        g.beginPath(); g.moveTo(14, c.h - 14); g.lineTo(14 + bar * scale, c.h - 14); g.stroke();
        g.font = "12px system-ui, sans-serif";
        g.fillText(length(bar), 14, c.h - 20);
        g.fillText("N", c.w - 22, 30);
        g.beginPath(); g.moveTo(c.w - 18, 6); g.lineTo(c.w - 22, 16); g.lineTo(c.w - 14, 16); g.fill();

        tracks.tracks.forEach(function (k, i) {
            var colour = COLOURS[i % COLOURS.length];
            // The whole way faintly, and the part already flown in full
            [[Infinity, .28, 2], [now.t, 1, 3]].forEach(function (pass) {
                g.globalAlpha = pass[1];
                g.strokeStyle = colour;
                g.lineWidth = pass[2];
                g.lineJoin = "round";
                g.beginPath();
                var any = false;
                k.points.forEach(function (p) {
                    if (p[0] > pass[0]) return;
                    if (any) g.lineTo(X(p[2]), Y(p[1])); else g.moveTo(X(p[2]), Y(p[1]));
                    any = true;
                });
                var v = pass[0] === Infinity ? null : (now.vehicles || []).filter(function (v) { return v.id === k.id; })[0];
                if (v && any) g.lineTo(X(v.lng), Y(v.lat));
                g.stroke();
            });
            g.globalAlpha = 1;
        });
        (now.vehicles || []).forEach(function (v) {
            var i = tracks.tracks.map(function (k) { return k.id; }).indexOf(v.id), colour = COLOURS[Math.max(0, i) % COLOURS.length];
            var x = X(v.lng), y = Y(v.lat), a = v.heading * Math.PI / 180;
            g.save();
            g.translate(x, y);
            g.rotate(a);
            g.fillStyle = colour;
            g.strokeStyle = "#fff";
            g.lineWidth = 2;
            g.beginPath(); g.moveTo(0, -11); g.lineTo(7, 8); g.lineTo(0, 4); g.lineTo(-7, 8); g.closePath();
            g.stroke(); g.fill();
            g.restore();
            var label = v.id + (v.kind === "air" ? " · " + Math.round(v.height) + " m" : "");
            g.font = "600 12px system-ui, sans-serif";
            g.lineWidth = 3;
            g.strokeStyle = "rgba(255,255,255,.9)";
            g.strokeText(label, x + 12, y + 4);
            g.fillStyle = "#17262f";
            g.fillText(label, x + 12, y + 4);
        });
    }

    // The place under the ways, when the flight has one: water, buildings, roads and tracks from its terrain file, drawn once
    var place = {file: null, features: null}, drawn = {key: null, canvas: document.createElement("canvas")};

    function ground(canvas, g, c, X, Y, extent) {
        if (place.file !== (now.terrain || null)) {
            place = {file: now.terrain || null, features: null};
            drawn.key = null;
            var file = place.file;
            if (file) fetch(file).then(function (r) { return r.ok ? r.json() : null; }).then(function (j) {
                if (j && place.file === file) { place.features = j.features || []; draw(); }
            }).catch(function () {});
        }
        if (!place.features) return;
        var key = [place.file, canvas.width, canvas.height, extent].join();
        if (drawn.key !== key) {
            drawn.key = key;
            drawn.canvas.width = canvas.width;
            drawn.canvas.height = canvas.height;
            var b = drawn.canvas.getContext("2d"), ratio = canvas.width / c.w;
            b.setTransform(ratio, 0, 0, ratio, 0, 0);
            var ring = function (points) {
                points.forEach(function (p, i) { if (i) b.lineTo(X(p[0]), Y(p[1])); else b.moveTo(X(p[0]), Y(p[1])); });
            };
            var styles = {water: ["#c5dcec", null, 0], building: ["#dcdfe2", null, 0], road: [null, "#ffffff", 3.5], track: ["#e6e2d6", "#d9d2bf", 1.5]};
            ["water", "building", "track", "road"].forEach(function (kind) {
                var style = styles[kind];
                place.features.forEach(function (f) {
                    if (!f.geometry || (f.properties || {})["class"] !== kind) return;
                    var t = f.geometry.type, parts = t === "LineString" ? [f.geometry.coordinates] : t === "Polygon" ? f.geometry.coordinates
                        : t === "MultiPolygon" ? [].concat.apply([], f.geometry.coordinates) : [];
                    b.beginPath();
                    parts.forEach(ring);
                    if (t === "LineString") {
                        if (!style[1]) return;
                        b.strokeStyle = style[1];
                        b.lineWidth = style[2];
                        b.lineCap = b.lineJoin = "round";
                        b.stroke();
                    } else if (style[0]) {
                        b.fillStyle = style[0];
                        b.fill("evenodd");
                    }
                });
            });
            b.fillStyle = "#5a6b76";
            b.font = "11px system-ui, sans-serif";
            b.textAlign = "right";
            b.fillText("Map data \u00a9 OpenStreetMap contributors", c.w - 10, c.h - 10);
        }
        g.save();
        g.setTransform(1, 0, 0, 1, 0, 0);
        g.drawImage(drawn.canvas, 0, 0);
        g.restore();
    }

    // A click on a way moves to the moment that vehicle was nearest to there
    $("rc-plot").addEventListener("click", function (e) {
        if (!tracks || !view) return;
        var box = e.target.getBoundingClientRect(), x = e.clientX - box.left, y = e.clientY - box.top, best = null;
        tracks.tracks.forEach(function (k) {
            k.points.forEach(function (p) {
                var d = Math.hypot(view.X(p[2]) - x, view.Y(p[1]) - y);
                if (d < 24 && (!best || d < best.d)) best = {d: d, t: p[0], id: k.id};
            });
        });
        if (best) {
            $("rc-agent").value = best.id;
            set({t: best.t}).then(follow);
        }
    });

    // ----- The 3D view from one vehicle -----

    function look() {
        var c = now.companion || {}, picture = $("rc-picture"), note = $("rc-nopicture");
        if (!now.open || !c.connected) {
            picture.hidden = true;
            note.textContent = "Start Eardstapa (unreal\\start-eardstapa.bat) to see this flight in 3D, in its window and here.";
            return;
        }
        if (Date.now() - lookedAt < 180 || !$("rc-agent").value) return;
        lookedAt = Date.now();
        var agent = $("rc-agent").value;
        ask("POST", "recordings/look", {agent: agent, view: $("rc-camera").value, mode: $("rc-mode").value, tilt: 25}).then(function (r) {
            if (!r.camera) {
                note.textContent = picture.hidden ? "Waiting for the first picture from " + c.name + "…" : "";
                return;
            }
            return fetch("companion/cameras/" + encodeURIComponent(agent), {cache: "no-store"}).then(function (f) { return f.ok ? f.blob() : null; }).then(function (blob) {
                if (!blob) return;
                var url = URL.createObjectURL(blob);
                picture.onload = function () { if (pictureUrl) URL.revokeObjectURL(pictureUrl); pictureUrl = url; };
                picture.src = url;
                picture.hidden = false;
                note.textContent = "";
            });
        }).catch(function () {});
    }

    // ----- Controls -----

    SPEEDS.forEach(function (s) { $("rc-speed").append(el("option", {value: String(s)}, "×" + s)); });
    $("rc-speed").value = "1";
    $("rc-play").addEventListener("click", function () { set({playing: !now.playing}); });
    $("rc-speed").addEventListener("change", function () { set({speed: +$("rc-speed").value}); });
    $("rc-agent").addEventListener("change", follow);
    $("rc-follow").addEventListener("change", follow);
    $("rc-close").addEventListener("click", function () { ask("POST", "recordings/close").then(show).catch(trouble); });
    $("rc-time").addEventListener("input", function () {
        dragging = true;
        $("rc-clock").textContent = clock(+$("rc-time").value) + " / " + clock(now.duration || 0);
        set({t: +$("rc-time").value});
    });
    $("rc-time").addEventListener("change", function () { dragging = false; });
    document.addEventListener("keydown", function (e) {
        if (!now.open || /^(INPUT|SELECT|BUTTON|TEXTAREA)$/.test(e.target.tagName) && e.target.id !== "rc-time") return;
        if (e.key === " ") { e.preventDefault(); set({playing: !now.playing}); }
        else if (e.key === "ArrowLeft" || e.key === "ArrowRight") { e.preventDefault(); set({t: Math.max(0, now.t + (e.key === "ArrowLeft" ? -5 : 5))}); }
    });
    window.addEventListener("resize", draw);

    refreshList();
    setInterval(function () {
        if (document.hidden) return;
        ask("GET", "recordings/now").then(show).catch(function () { $("rc-companion").textContent = "HARIS isn't answering"; $("rc-companion").className = "rc-chip"; });
    }, 200);
    setInterval(function () { if (!document.hidden) refreshList(); }, 10000);
})();

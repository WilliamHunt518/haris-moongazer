/*
 * Weather for real flying: gusts and rain at the hub, the rain radar round it, and a warning when either is over the
 * limit. On the Mission page (sandbox.html?field=1) it adds a "Weather" card to the panel of app/field.js and says each
 * new warning aloud through app/voice.js, once. In the deployment window (deploy.html) it adds one line to the strip,
 * so that the weather shows on every tab.
 *
 * It only warns. The server (GET /weather, server.vehicles.Weather) fetches and judges; this page shows the answer. When
 * there is no data, or it is old, the card says so and how old, and never shows green. See docs/real-vehicles.md.
 *
 * Plain script, no framework, in the style of app/field.js.
 */
(function () {
    "use strict";
    var strip = document.querySelector(".dp-strip"), field = false;
    try { field = !!new URLSearchParams(window.location.search).get("field"); } catch (e) { /* old browser */ }
    if (!strip && !field) return;

    var EVERY = 10000, AGAIN = 10 * 60000;          // a warning that has been gone this long is said again when it returns
    var MARKS = {good: "✓", careful: "!", warn: "⚠", unknown: "?"};
    var now = null, reached = false, drawn = {}, said = {}, wasUnknown = null;
    var frame = null, playing = null, pictures = {}, overlay = null, before = null;

    function $(id) { return document.getElementById(id); }

    function el(tag, attrs) {
        var e = document.createElement(tag);
        Object.keys(attrs || {}).forEach(function (k) {
            if (k === "onclick") e.addEventListener("click", attrs[k]);
            else if (attrs[k] != null && attrs[k] !== false) e.setAttribute(k, attrs[k] === true ? "" : attrs[k]);
        });
        [].slice.call(arguments, 2).forEach(function add(c) {
            if (Array.isArray(c)) c.forEach(add);
            else if (c != null && c !== false) e.append(c);
        });
        return e;
    }

    function redraw(id, data, make) {
        var key = JSON.stringify(data);
        if (drawn[id] === key || !$(id)) return;
        drawn[id] = key;
        $(id).replaceChildren.apply($(id), [].concat(make()).filter(Boolean));
    }

    function clock(seconds) { return new Date(seconds * 1000).toLocaleTimeString("en-GB", {hour: "2-digit", minute: "2-digit"}); }

    function ago(seconds) {
        var m = Math.max(0, Math.round((now.now - seconds) / 60));
        return m < 1 ? "just now" : m < 90 ? m + " min ago" : Math.round(m / 60) + " hours ago";
    }

    /** {level, line, more}: the weather in one line, and why when it isn't known. */
    function verdict() {
        if (!reached) return {level: "unknown", line: "No weather data: HARIS isn't answering"};
        var f = now.forecast, r = now.radar, hour = f.hours[0], first = !f.fetched && !f.error && !r.time && !r.error;
        if (first) return {level: "unknown", line: "Looking up the weather"};
        var top = now.warnings.filter(function (w) { return w.level === "warn"; })[0] || now.warnings[0];
        var why = [];
        if (!f.known) why.push(f.fetched ? "The last forecast is from " + ago(f.fetched) + ", too old to use" + (f.error ? " (" + f.error + ")" : "") + "."
            : f.error ? "No forecast yet: " + f.error + "." : "The forecast is on its way.");
        if (!r.known) why.push(r.time && r.covered === false ? "No rain radar reaches here."
            : r.time ? "The last radar picture is from " + ago(r.time) + ", too old to use" + (r.error ? " (" + r.error + ")" : "") + "."
            : r.error ? "No radar yet: " + r.error + "." : "The radar is on its way.");
        var line = now.missing || "";
        if (top) line = top.text + (now.missing ? ". " + now.missing : "");
        else if (now.missing) line += f.known ? ". Gusts " + hour.gust + " mph this hour" : r.known ? ". " + rainWords(r) : "";
        else line = "Within your limits: gusts " + hour.gust + " mph this hour, " + rainWords(r).toLowerCase();
        return {level: now.level, line: line, more: why.join(" ") + (why.length ? " Judge the wind and the sky yourself." : "")};
    }

    function rainWords(r) {
        return r.km == null ? "No rain within " + r.reach + " km" : "Rain " + Math.max(1, Math.round(r.km)) + " km to the " + r.direction;
    }

    function pretend() { return now && now.pretend ? el("span", {class: "wx-pretend"}, "PRETEND WEATHER") : null; }

    // ----- One line in the strip of the deployment window -----

    function chip() {
        if (!$("wx-chip")) {
            strip.appendChild(el("button", {type: "button", id: "wx-chip", title: "Open the weather on the Mission tab", onclick: function () {
                $("dp-tab-mission").click();
                try {
                    var card = $("dp-frame-mission").contentDocument.getElementById("wx-card");
                    card.open = true;
                    card.scrollIntoView({block: "start"});
                } catch (e) { /* still loading */ }
            }}));
        }
        var v = verdict();
        $("wx-chip").hidden = !now || !now.active;
        $("wx-chip").className = "wx-" + v.level;
        redraw("wx-chip", [v, !!(now && now.pretend)], function () { return [el("b", {}, MARKS[v.level] + " Weather"), " " + v.line, pretend()]; });
    }

    // ----- The card on the Mission page -----

    function build() {
        if ($("wx-card")) return true;
        var where = $("fm-where");
        if (!where) return false;
        where.before(el("details", {id: "wx-card", class: "fm-card"},
            el("summary", {id: "wx-line"}),
            el("div", {id: "wx-why"}),
            el("div", {id: "wx-warnings"}),
            el("div", {id: "wx-hours"}),
            el("div", {id: "wx-radar"},
                el("h4", {}, "Rain radar"),
                el("canvas", {id: "wx-canvas", width: 560, height: 560, role: "img", "aria-label": "Rain within 60 km of the hub"}),
                el("p", {id: "wx-when", class: "fm-small"}),
                el("div", {class: "fm-buttons"},
                    el("button", {type: "button", id: "wx-play", onclick: play}, "Play the last 2 hours"),
                    el("button", {type: "button", id: "wx-map", onclick: onTheMap}, "Show the rain on the big map"))),
            el("div", {class: "wx-limits"},
                "Gusts: fine up to ", el("input", {id: "wx-good", type: "number", min: 1, max: 60, step: 1, "aria-label": "Gusts are fine up to, miles an hour"}),
                " mph, too much above ", el("input", {id: "wx-max", type: "number", min: 1, max: 60, step: 1, "aria-label": "Gusts are too much above, miles an hour"}), " mph ",
                el("button", {type: "button", onclick: saveLimits}, "Set"), el("span", {id: "wx-set", role: "status"})),
            el("p", {class: "fm-small"}, "This is for the area, not a reading from where you stand, so what you feel outside comes first. HARIS only warns: it doesn't stop a flight."),
            el("p", {class: "fm-small", id: "wx-credit"})));
        $("wx-card").addEventListener("toggle", draw);
        return true;
    }

    function saveLimits() {
        fetch("weather/limits", {method: "POST", headers: {"Content-Type": "application/json", "X-HARIS-Mission": "1"},
            body: JSON.stringify({gustGood: Number($("wx-good").value), gustMax: Number($("wx-max").value)})}).then(function (r) {
            return r.json().then(function (j) {
                $("wx-set").textContent = r.ok ? " Saved on this computer." : " " + (j.error || "That didn't work.");
                if (r.ok) { drawn.limits = null; refresh(); }
            });
        }).catch(function () { $("wx-set").textContent = " HARIS isn't answering."; });
    }

    function link(href, text) { return el("a", {href: href, target: "_blank", rel: "noopener"}, text); }

    function card() {
        if (!build()) return;
        var c = $("wx-card"), v = verdict();
        c.hidden = !now || !now.active;
        if (c.hidden) return;
        c.className = "fm-card wx-" + v.level;
        redraw("wx-line", [v.level, v.line, !!now.pretend], function () { return [el("b", {}, MARKS[v.level] + " Weather. "), v.line, pretend()]; });
        redraw("wx-why", v.more, function () { return v.more ? el("p", {class: "fm-small fm-bad"}, v.more) : null; });
        // The rest is what the last answer said: not to be shown as if it were current when HARIS has stopped answering
        ["wx-warnings", "wx-hours", "wx-radar"].forEach(function (id) { $(id).hidden = !reached; });
        if (!reached) return;
        var others = now.warnings.filter(function (w) { return v.line.indexOf(w.text) !== 0; });          // the first is the headline
        redraw("wx-warnings", others, function () {
            return others.length ? el("ul", {class: "fm-plan"}, others.map(function (w) { return el("li", {class: w.level === "warn" ? "fm-bad" : "fm-note-line"}, w.text); })) : null;
        });
        var f = now.forecast;
        redraw("wx-hours", [f.hours, f.known && ago(f.fetched), f.run], function () {
            if (!f.hours.length) return null;
            return [el("table", {class: "wx-table"},
                el("thead", {}, el("tr", {}, ["From", "Gusts", "Wind", "Rain"].map(function (h) { return el("th", {scope: "col"}, h); }))),
                el("tbody", {}, f.hours.slice(0, 8).map(function (h, i) {
                    return el("tr", {}, el("th", {scope: "row"}, i ? clock(h.start) : "Now"), el("td", {class: "wx-" + h.gustLevel}, el("b", {}, h.gust + " mph"), " " + MARKS[h.gustLevel]),
                        el("td", {}, h.wind == null ? "–" : h.wind + (h.fromWords ? " from " + h.fromWords : "")), el("td", {class: "wx-" + h.rainLevel}, h.rain ? h.rain + " mm" + (h.rainLevel === "good" ? "" : " " + MARKS[h.rainLevel]) : "dry"));
                }))),
                el("p", {class: "fm-small"}, "Fetched " + ago(f.fetched) + (f.run ? ", from the model run of " + clock(f.run) : "") + ". Gusts at 10 m above open ground.")];
        });
        if (drawn.limits !== JSON.stringify(now.limits) && document.activeElement !== $("wx-good") && document.activeElement !== $("wx-max")) {
            drawn.limits = JSON.stringify(now.limits);
            $("wx-good").value = now.limits.gustGood;
            $("wx-max").value = now.limits.gustMax;
        }
        redraw("wx-credit", [f.source], function () {
            return ["Wind and rain forecast: ", link("https://open-meteo.com/", "Open-Meteo"), " (CC BY 4.0)", f.source ? ", " + f.source + (/Met Office/.test(f.source) ? " (CC BY-SA 4.0)" : "") : "",
                ". Radar: ", link("https://www.rainviewer.com/", "RainViewer"), "."];
        });
        draw();
    }

    // ----- The radar picture: the server passes on RainViewer's tiles, at zoom 7 at the most -----

    var Z = 7, SIDE = 512;

    function picture(time, z, x, y, then) {
        var key = [time, z, x, y].join("/"), p = pictures[key];
        if (!p || (p.failed && Date.now() - p.failed > 60000)) {
            p = pictures[key] = {image: new Image(), ready: false, then: []};
            p.image.onload = function () { p.ready = true; p.then.forEach(function (f) { f(p.image); }); p.then = []; };
            p.image.onerror = function () { p.failed = Date.now(); p.then.forEach(function (f) { f(null); }); p.then = []; };
            p.image.src = "weather/radar/" + key + ".png";
        }
        if (then) { if (p.ready) then(p.image); else if (p.failed) then(null); else p.then.push(then); }
        return p.ready ? p.image : null;
    }

    function world(p, z) {
        var n = SIDE * Math.pow(2, z), s = Math.sin(p.lat * Math.PI / 180);
        return {x: (p.lng + 180) / 360 * n, y: (0.5 - Math.log((1 + s) / (1 - s)) / (4 * Math.PI)) * n, km: n / (40075.017 * Math.cos(p.lat * Math.PI / 180))};
    }

    function draw() {
        var c = $("wx-canvas");
        if (!c || !$("wx-card").open || !reached) return;
        var r = now.radar, times = r.frames || [], show = playing != null && times[frame] ? times[frame] : r.known ? r.time : null;
        $("wx-canvas").hidden = $("wx-play").hidden = $("wx-map").hidden = !r.known;
        if (!r.known) { stop(); hideOverlay(); $("wx-when").textContent = "No radar picture to show."; return; }
        var x = c.getContext("2d"), size = c.width, reach = r.reach, w = world(now.hub, Z), scale = size / 2 / (reach * w.km), missing = false;
        x.fillStyle = "#eef3f5";
        x.fillRect(0, 0, size, size);
        var left = w.x - size / 2 / scale, top = w.y - size / 2 / scale, n = Math.pow(2, Z);
        for (var tx = Math.floor(left / SIDE); tx * SIDE < left + size / scale; tx++)
            for (var ty = Math.floor(top / SIDE); ty * SIDE < top + size / scale; ty++) {
                if (ty < 0 || ty >= n) continue;
                var im = picture(show, Z, (tx % n + n) % n, ty, null);
                if (im) x.drawImage(im, (tx * SIDE - left) * scale, (ty * SIDE - top) * scale, SIDE * scale, SIDE * scale);
                else { missing = true; picture(show, Z, (tx % n + n) % n, ty, function (got) { if (got) draw(); }); }
            }
        x.strokeStyle = "rgba(13,42,64,.45)"; x.fillStyle = "#0d2a40"; x.lineWidth = 2; x.font = "600 22px sans-serif"; x.textAlign = "center";
        [20, 40, 60].forEach(function (km) {
            x.beginPath(); x.arc(size / 2, size / 2, km * w.km * scale - 1, 0, 7); x.stroke();
            x.fillText(km + " km", size / 2, size / 2 + km * w.km * scale - 10);
        });
        x.fillText("N", size / 2, 26);
        x.beginPath(); x.arc(size / 2, size / 2, 9, 0, 7); x.fillStyle = "#e07b00"; x.fill(); x.lineWidth = 3; x.strokeStyle = "#fff"; x.stroke();
        $("wx-when").textContent = (missing ? "Loading the picture for " : "Radar at ") + clock(show) + ", " + ago(show) + ". You are the orange dot. "
            + "Pale brown: drizzle, or not reaching the ground. Blue: rain. Yellow and red: heavy.";
    }

    function stop() {
        if (playing != null) clearInterval(playing);
        playing = null;
        if ($("wx-play")) $("wx-play").textContent = "Play the last 2 hours";
    }

    function play() {
        if (playing != null) { stop(); return draw(); }
        frame = 0;
        $("wx-play").textContent = "Stop";
        playing = setInterval(function () {
            if (!now || ++frame >= now.radar.frames.length) stop();      // one time through, then back to the latest
            draw();
        }, 600);
        draw();
    }

    // On the big map: the same tiles, stretched when the map is closer than zoom 7. Zooms out to see the rain and goes back after
    function RainLayer(time) { this.time = time; this.tileSize = new google.maps.Size(256, 256); this.maxZoom = 22; this.name = "Rain"; }
    RainLayer.prototype.getTile = function (at, zoom, doc) {
        var cv = doc.createElement("canvas"), z = Math.min(zoom, Z), k = Math.pow(2, zoom - z), n = Math.pow(2, z);
        cv.width = cv.height = 256;
        cv.style.opacity = 0.6;
        var x = Math.floor(at.x / k), y = Math.floor(at.y / k);
        if (y >= 0 && y < n) picture(this.time, z, (x % n + n) % n, y, function (im) {
            if (im) cv.getContext("2d").drawImage(im, (at.x / k - x) * SIDE, (at.y / k - y) * SIDE, SIDE / k, SIDE / k, 0, 0, 256, 256);
        });
        return cv;
    };
    RainLayer.prototype.releaseTile = function () {};

    function bigMap() { return window.simulator && simulator.views && simulator.views.map && simulator.views.map.map; }

    function hideOverlay() {
        var map = bigMap();
        if (!overlay || !map) return;
        for (var i = map.overlayMapTypes.getLength() - 1; i >= 0; i--) if (map.overlayMapTypes.getAt(i) === overlay) map.overlayMapTypes.removeAt(i);
        overlay = null;
        if (before) { map.setCenter(before.centre); map.setZoom(before.zoom); }
        before = null;
        $("wx-map").textContent = "Show the rain on the big map";
    }

    function onTheMap() {
        var map = bigMap();
        if (overlay) return hideOverlay();
        if (!map || !now.radar.known) return;
        before = {centre: map.getCenter(), zoom: map.getZoom()};
        overlay = new RainLayer(now.radar.time);
        map.overlayMapTypes.push(overlay);
        map.setCenter(now.hub);
        map.setZoom(9);
        $("wx-map").textContent = "Back to the mission";
    }

    /** A new radar picture has come while the rain is on the big map. */
    function freshen() {
        var map = bigMap();
        if (!overlay || !map || !now.radar.known || overlay.time === now.radar.time) return;
        for (var i = 0; i < map.overlayMapTypes.getLength(); i++)
            if (map.overlayMapTypes.getAt(i) === overlay) map.overlayMapTypes.setAt(i, overlay = new RainLayer(now.radar.time));
    }

    // ----- Aloud: each warning once while it lasts, "Weather, gusts 24 miles an hour, above your limit" -----

    function speak() {
        var V = window.HarisVoice;
        if (!V || !now || !now.active || !V.on()) return;
        var at = Date.now(), unknown = !reached || now.level === "unknown" || !!now.missing;
        (reached ? now.warnings : []).forEach(function (w) {
            var last = said[w.kind + w.level];
            if ((!last || at - last > AGAIN) && !V.say("Weather, " + w.say)) return;     // another page speaks, or none does: not said yet
            said[w.kind + w.level] = at;
        });
        if (wasUnknown === false && unknown) V.say("Weather, no longer up to date");
        if (!unknown || wasUnknown != null) wasUnknown = unknown;
    }

    function refresh() {
        var slow = new Promise(function (ok, no) { setTimeout(no, 8000); });
        return Promise.race([fetch("weather").then(function (r) { if (!r.ok) throw new Error(r.status); return r.json(); }), slow])
            .then(function (j) { now = j; reached = true; if (now.active) now.warnings = now.warnings || []; }, function () { reached = false; })
            .then(function () {
                if (!now) return;
                if (strip) return chip();
                card();
                if (now.active) freshen();
                speak();
                // forget pictures that have dropped off the list
                if (now.active) Object.keys(pictures).forEach(function (k) { if (now.radar.frames.indexOf(Number(k.split("/")[0])) < 0) delete pictures[k]; });
            });
    }

    document.head.appendChild(el("link", {rel: "stylesheet", href: "theme/weather.css"}));
    (function next() { refresh().catch(function () { /* drawn again next time */ }).then(function () { setTimeout(next, now && now.busy || !now || (field && !$("wx-card")) ? 1500 : now.active ? EVERY : 3000); }); })();
})();

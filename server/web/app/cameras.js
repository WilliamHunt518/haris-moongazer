/**
 * The camera wall (cameras.html): the 3D companion's view from several vehicles at once, for a second screen.
 *
 * Each picture asks HARIS for its vehicle's camera twice a second (POST /companion/look) and fetches frames as fast as it
 * shows them (GET /companion/cameras/<id>). It only looks: nothing here can move a vehicle. A vehicle that somebody is flying
 * by hand shows the camera its pilot chose. The layout is remembered on this computer.
 */
(function () {
    "use strict";
    var VIEWS = {nose: "Under the nose", chase: "From behind", cockpit: "Cockpit", down: "Straight down"};
    var MODES = {ordinary: "Ordinary", thermal: "Thermal, white hot", "thermal-black": "Thermal, black hot", night: "Night vision"};
    var KEY = "haris.cameras";
    var wall = document.getElementById("cw-wall"), count = document.getElementById("cw-count"), chip = document.getElementById("cw-companion"), note = document.getElementById("cw-note");
    var data = document.getElementById("cw-data"), distance = document.getElementById("cw-distance");
    var saved = {}, tiles = [], vehicles = [], feeds = HarisFeeds();
    var SIZES = [1, 2, 4, 6, 9, 12];
    try { saved = JSON.parse(localStorage.getItem(KEY)) || {}; } catch (e) { saved = {}; }
    if (!Array.isArray(saved.tiles)) saved.tiles = [];

    function save() {
        saved.count = count.value;
        saved.data = data.checked;
        saved.tiles = tiles.map(function (t) { return {agent: t.agent.value, view: t.view.value, mode: t.mode.value}; }).concat(saved.tiles.slice(tiles.length));
        try { localStorage.setItem(KEY, JSON.stringify(saved)); } catch (e) { /* a private window: it just isn't remembered */ }
    }

    function options(select, pairs, chosen) {
        var before = chosen === undefined ? select.value : chosen;
        select.textContent = "";
        pairs.forEach(function (p) {
            var o = document.createElement("option");
            o.value = p[0]; o.textContent = p[1];
            select.appendChild(o);
        });
        if (pairs.some(function (p) { return p[0] === before; })) select.value = before;
    }

    function tile(i) {
        var was = saved.tiles[i] || {}, el = document.createElement("section"), t = {el: el, wanted: was.agent};
        el.className = "cw-tile is-waiting";
        el.innerHTML = "<canvas width='16' height='9'></canvas><div class='cw-bar'><select class='cw-agent' aria-label='Vehicle'></select>" +
            "<select class='cw-view' aria-label='Camera'></select><select class='cw-mode' aria-label='Picture'></select></div><p class='cw-wait'></p><p class='cw-data' hidden></p>";
        t.canvas = el.querySelector("canvas"); t.agent = el.querySelector(".cw-agent"); t.view = el.querySelector(".cw-view"); t.mode = el.querySelector(".cw-mode"); t.wait = el.querySelector(".cw-wait"); t.data = el.querySelector(".cw-data");
        options(t.view, Object.keys(VIEWS).map(function (k) { return [k, VIEWS[k]]; }), was.view || "nose");
        options(t.mode, Object.keys(MODES).map(function (k) { return [k, MODES[k]]; }), was.mode || "ordinary");
        [t.agent, t.view, t.mode].forEach(function (s) { s.addEventListener("change", function () { t.wanted = t.agent.value; once(); save(); }); });
        wall.appendChild(el);
        return t;
    }

    /** "All" is as many pictures as there are vehicles, in the smallest layout that holds them. */
    function layout() {
        var n = count.value === "all" ? Math.min(12, Math.max(1, vehicles.length)) : +count.value;
        wall.dataset.count = SIZES.filter(function (s) { return s >= n; })[0];
        while (tiles.length > n) tiles.pop().el.remove();
        while (tiles.length < n) tiles.push(tile(tiles.length));
        fill();
        save();
    }

    /** Each picture keeps its vehicle while that vehicle exists; a new picture takes the first one that no other shows. */
    function fill() {
        var ids = vehicles.map(function (v) { return v.id; });
        tiles.forEach(function (t) {
            options(t.agent, vehicles.map(function (v) { return [v.id, v.id]; }), ids.indexOf(t.wanted) >= 0 ? t.wanted : undefined);
        });
        tiles.forEach(function (t) {
            if (ids.indexOf(t.wanted) >= 0 || !ids.length) return;
            var taken = tiles.filter(function (o) { return o !== t && ids.indexOf(o.wanted) >= 0; }).map(function (o) { return o.wanted; });
            t.wanted = t.agent.value = ids.filter(function (id) { return taken.indexOf(id) < 0; })[0] || ids[0];
        });
        once();
    }

    /** A vehicle has one camera, so two pictures of it would be the same picture: one shown elsewhere can't be chosen again. */
    function once() {
        tiles.forEach(function (t) {
            var others = tiles.filter(function (o) { return o !== t; }).map(function (o) { return o.agent.value; });
            Array.prototype.forEach.call(t.agent.options, function (o) { o.disabled = o.value !== t.agent.value && others.indexOf(o.value) >= 0; });
        });
    }

    function json(method, path, body) {
        return fetch(path, {method: method, cache: "no-store", headers: body ? {"Content-Type": "application/json"} : {}, body: body ? JSON.stringify(body) : undefined})
            .then(function (r) { return r.ok ? r.json() : Promise.reject(r.status); });
    }

    function look(t) {
        if (!t.agent.value) { t.wait.textContent = "No vehicles yet. Load a scenario or open a recorded flight."; t.wait.hidden = false; t.el.classList.add("is-waiting"); return; }
        json("POST", "companion/look", {agent: t.agent.value, view: t.view.value, mode: t.mode.value, tilt: t.view.value === "cockpit" ? 5 : 25, small: tiles.length > 1}).then(function (r) {
            t.live = !!r.camera;
            t.el.classList.toggle("is-waiting", !t.live);
            t.wait.hidden = t.live;
            t.wait.textContent = "Waiting for the picture from " + t.agent.value + "…";
        }, function () { t.live = false; t.el.classList.add("is-waiting"); t.wait.hidden = false; t.wait.textContent = "No picture from " + t.agent.value + "."; });
    }

    /** One request brings the new frames of every picture on the wall. */
    function watch() {
        var shown = {};
        tiles.forEach(function (t) {
            var id = t.agent.value;
            if (!id) return;
            shown[id] = true;
            feeds.want(id, function (image, about) {
                if (t.agent.value !== id) return;
                if (t.canvas.width !== image.width || t.canvas.height !== image.height) { t.canvas.width = image.width; t.canvas.height = image.height; }
                t.canvas.getContext("2d").drawImage(image, 0, 0);
                t.data.hidden = !data.checked;
                if (data.checked) t.data.textContent = HarisFeeds.say(about);
            });
        });
        feeds.ids().forEach(function (id) { if (!shown[id]) feeds.drop(id); });
    }

    function tick() {
        json("GET", "companion/wall").then(function (w) {
            chip.textContent = w.connected ? "3D view: " + w.name : "3D view: not running";
            chip.classList.toggle("on", !!w.connected);
            note.hidden = !!w.connected;
            if (!w.connected) note.innerHTML = "These pictures come from Eardstapa, the 3D view. Start it with <code>unreal\\start-eardstapa.bat</code>, and they appear here by themselves.";
            if (JSON.stringify(w.vehicles) !== JSON.stringify(vehicles)) { vehicles = w.vehicles; if (count.value === "all") layout(); else fill(); }
            distance.checked = !!w.byDistance;
            if (w.connected && !document.hidden) { tiles.forEach(look); watch(); }
            else tiles.forEach(function (t) { t.live = false; t.el.classList.add("is-waiting"); t.wait.hidden = true; });
        }, function (status) {
            chip.textContent = "HARIS isn't answering"; chip.classList.remove("on");
            note.hidden = false;
            note.textContent = status === 403 ? "The 3D view isn't part of the online demo. It runs with HARIS on your own computer." : "HARIS isn't answering. This page carries on by itself when it is back.";
        });
    }

    if (["all", "1", "2", "4", "6", "9"].indexOf(String(saved.count)) >= 0) count.value = String(saved.count);
    data.checked = !!saved.data;
    data.addEventListener("change", function () { save(); tiles.forEach(function (t) { t.data.hidden = !data.checked; }); });
    distance.addEventListener("change", function () { json("POST", "companion/link", {byDistance: distance.checked}); });
    count.addEventListener("change", layout);
    document.getElementById("cw-full").addEventListener("click", function () {
        if (document.fullscreenElement) document.exitFullscreen(); else if (wall.requestFullscreen) wall.requestFullscreen();
    });
    window.addEventListener("pagehide", function () { feeds.stop(); });
    layout();
    tick();
    setInterval(tick, 500);
})();

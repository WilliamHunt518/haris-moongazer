/**
 * The hub screen (hub.html): what somebody at the hub would have in front of them.
 *
 * The large picture is from a camera on a mast at the hub, which the 3D companion turns to one vehicle after another, so
 * that it sees as much of the swarm as it can from where it stands; a click on a vehicle keeps it there. Beside it are a
 * small map, one or two feeds that go round the drones' own cameras, and a line for every vehicle. It only looks:
 * nothing here can move a vehicle.
 */
(function () {
    "use strict";
    var AIM_S = 6, FEED_S = 8, KEY = "haris.hub";
    var $ = function (id) { return document.getElementById(id); };
    var feeds = HarisFeeds(), vehicles = [], hub = null, held = null, aimed = null, turn = 0, cycle = [], about = {}, before = {}, saved = {};
    try { saved = JSON.parse(localStorage.getItem(KEY)) || {}; } catch (e) { saved = {}; }

    function json(method, path, body) {
        return fetch(path, {method: method, cache: "no-store", headers: body ? {"Content-Type": "application/json"} : {}, body: body ? JSON.stringify(body) : undefined})
            .then(function (r) { return r.ok ? r.json() : Promise.reject(r.status); });
    }

    function draw(canvas, data) {
        return function (image, a) {
            if (canvas.width !== image.width || canvas.height !== image.height) { canvas.width = image.width; canvas.height = image.height; }
            canvas.getContext("2d").drawImage(image, 0, 0);
            canvas.parentNode.classList.remove("is-waiting");
            about[a.id] = a;
            data.hidden = !$("hb-data").checked;
            if (!data.hidden) data.textContent = HarisFeeds.say(a);
        };
    }

    /** The vehicles the hub's camera goes round: those in the air first, and of those in contact. */
    function inSight() {
        var flying = vehicles.filter(function (v) { return v.kind === "air" && v.contact; });
        return flying.length ? flying : vehicles;
    }

    function aim() {
        var all = inSight();
        if (held && !vehicles.some(function (v) { return v.id === held; })) held = null;
        aimed = held || (all.length ? all[Math.floor(turn / AIM_S) % all.length].id : null);
        var v = vehicles.filter(function (x) { return x.id === aimed; })[0];
        // A long lens for a long way: at 420 m and 30 times, a drone's arms and rotors can be made out
        var zoom = v ? Math.max(1, Math.min(30, Math.hypot(v.distance, v.height) / 15)) : 1;
        $("hb-caption").textContent = aimed ? "The hub's camera · " + (held ? "kept on " : "looking at ") + aimed + (v ? ", " + v.distance + " m away" : "") : "The hub's camera";
        json("POST", "companion/look", {agent: "HUB", aim: aimed || undefined, mode: $("hb-mode").value, view: "nose", tilt: 0, zoom: zoom}).catch(function () { });
        feeds.want("HUB", draw($("hb-camera"), $("hb-camera-data")));
    }

    /** One or two feeds that go round the drones' own cameras, each on a different drone. */
    function drones() {
        var n = +$("hb-feeds").value, box = $("hb-cycle"), all = vehicles.filter(function (v) { return v.kind === "air"; });
        while (cycle.length > n) { var gone = cycle.pop(); gone.el.remove(); if (gone.id) feeds.drop(gone.id); }
        while (cycle.length < n) {
            var el = document.createElement("section");
            el.className = "cw-tile is-waiting";
            el.innerHTML = "<canvas width='16' height='9'></canvas><p class='hb-caption'></p><p class='cw-data' hidden></p>";
            box.appendChild(el);
            cycle.push({el: el, canvas: el.querySelector("canvas"), caption: el.querySelector(".hb-caption"), data: el.querySelector(".cw-data")});
        }
        cycle.forEach(function (c, i) {
            var id = all.length ? all[(Math.floor(turn / FEED_S) * n + i) % all.length].id : null;
            if (id !== c.id) {
                if (c.id && !cycle.some(function (o) { return o !== c && o.id === c.id; })) feeds.drop(c.id);
                c.id = id;
                c.el.classList.add("is-waiting");
            }
            c.caption.textContent = id ? id + " · its camera" : "No drones";
            if (!id) return;
            json("POST", "companion/look", {agent: id, view: "nose", mode: "ordinary", tilt: 25, small: true}).catch(function () { });
            feeds.want(id, draw(c.canvas, c.data));
        });
    }

    function map() {
        var c = $("hb-map"), g = c.getContext("2d"), w = c.width, h = c.height;
        g.clearRect(0, 0, w, h);
        if (!hub) return;
        var far = Math.max(150, Math.max.apply(null, vehicles.map(function (v) { return v.distance; }).concat([0])) * 1.15), scale = Math.min(w, h) / 2 / far;
        var ring = far > 1500 ? 500 : far > 600 ? 250 : 100;
        g.strokeStyle = "rgba(255,255,255,.16)"; g.fillStyle = "rgba(255,255,255,.5)"; g.font = "10px sans-serif";
        for (var r = ring; r < far; r += ring) { g.beginPath(); g.arc(w / 2, h / 2, r * scale, 0, 7); g.stroke(); g.fillText(r + " m", w / 2 + 3, h / 2 - r * scale - 2); }
        g.fillStyle = "#f48f28"; g.fillRect(w / 2 - 4, h / 2 - 4, 8, 8);
        var cos = Math.cos(hub.lat * Math.PI / 180);
        vehicles.forEach(function (v) {
            var x = w / 2 + (v.lng - hub.lng) * 111320 * cos * scale, y = h / 2 - (v.lat - hub.lat) * 111320 * scale, a = v.heading * Math.PI / 180;
            if (v.id === aimed) { g.strokeStyle = "#f48f28"; g.setLineDash([4, 3]); g.beginPath(); g.moveTo(w / 2, h / 2); g.lineTo(x, y); g.stroke(); g.setLineDash([]); }
            g.fillStyle = !v.contact ? "#777" : v.piloted ? "#7dff9a" : v.kind === "air" ? "#fff" : v.kind === "water" ? "#6cc3ff" : "#e0c070";
            g.beginPath(); g.moveTo(x + 7 * Math.sin(a), y - 7 * Math.cos(a)); g.lineTo(x + 4 * Math.sin(a + 2.5), y - 4 * Math.cos(a + 2.5)); g.lineTo(x + 4 * Math.sin(a - 2.5), y - 4 * Math.cos(a - 2.5)); g.fill();
            g.fillStyle = "rgba(255,255,255,.8)"; g.fillText(v.id, x + 7, y + 3);
        });
    }

    function rows() {
        var body = $("hb-rows");
        while (body.rows.length > vehicles.length) body.deleteRow(-1);
        vehicles.forEach(function (v, i) {
            var tr = body.rows[i] || body.insertRow(), a = about[v.id], cells;
            tr.className = (v.id === aimed ? "is-aimed" : "") + (v.contact ? "" : " is-lost");
            tr.dataset.id = v.id;
            cells = [v.id + (v.model ? " <small>" + v.model + "</small>" : v.kind === "air" ? "" : " <small>" + (v.kind === "water" ? "boat" : "ground") + "</small>"),
                !v.contact ? "No contact" : v.piloted ? "Flown by hand" : v.wingman ? "Wingman" : v.task ? v.task : v.working ? "Working" : "Waiting",
                v.distance + " m", Math.round(v.height) + " m", (v.moving === undefined ? "" : v.moving.toFixed(1) + " m/s"),
                "<span class='hb-bar'><i class='" + (v.battery < 0.25 ? "low" : "") + "' style='width:" + Math.round(v.battery * 100) + "%'></i></span>" + Math.round(v.battery * 100) + "%",
                "<span class='hb-bar'><i class='" + (v.link < 0.4 ? "low" : "") + "' style='width:" + Math.round(v.link * 100) + "%'></i></span>" + Math.round(v.link * 100) + "%",
                a && feeds.wants(v.id) ? a.shown.toFixed(0) + "/s, " + Math.round(a.old) + " ms" : ""];
            cells.forEach(function (html, k) { var td = tr.cells[k] || tr.insertCell(); if (td.innerHTML !== html) td.innerHTML = html; });
        });
    }

    function tick() {
        json("GET", "companion/hub").then(function (m) {
            var chip = $("hb-companion"), note = $("hb-note");
            chip.textContent = m.connected ? "3D view: " + m.name : "3D view: not running";
            chip.classList.toggle("on", !!m.connected);
            note.hidden = !!m.connected;
            if (!m.connected) note.innerHTML = "The pictures come from Eardstapa, the 3D view. Start it with <code>unreal\\start-eardstapa.bat</code>. The map and the table work without it.";
            // How fast each one is really moving, from where it was half a second ago in the mission's own time
            m.vehicles.forEach(function (v) {
                var was = before[v.id], dt = was ? m.time - was.time : 0;
                if (dt > 0) v.moving = Math.hypot((v.lat - was.lat) * 111320, (v.lng - was.lng) * 111320 * Math.cos(v.lat * Math.PI / 180)) / dt;
                else if (was) v.moving = was.moving;
                if (!was || dt > 0) before[v.id] = {lat: v.lat, lng: v.lng, time: m.time, moving: v.moving};
            });
            vehicles = m.vehicles; hub = m.hub || null;
            $("hb-distance").checked = !!m.byDistance;
            turn += 0.5;
            if (m.connected && !document.hidden) { aim(); drones(); }
            map(); rows();
        }, function (status) {
            $("hb-companion").textContent = "HARIS isn't answering"; $("hb-companion").classList.remove("on");
            $("hb-note").hidden = false;
            $("hb-note").textContent = status === 403 ? "The 3D view isn't part of the online demo. It runs with HARIS on your own computer." : "HARIS isn't answering. This page carries on by itself when it is back.";
        });
    }

    function save() {
        try { localStorage.setItem(KEY, JSON.stringify({mode: $("hb-mode").value, feeds: $("hb-feeds").value, data: $("hb-data").checked})); } catch (e) { /* a private window */ }
    }

    if (saved.mode) $("hb-mode").value = saved.mode;
    if (saved.feeds !== undefined) $("hb-feeds").value = saved.feeds;
    $("hb-data").checked = !!saved.data;
    ["hb-mode", "hb-feeds", "hb-data"].forEach(function (id) { $(id).addEventListener("change", save); });
    $("hb-distance").addEventListener("change", function () { json("POST", "companion/link", {byDistance: $("hb-distance").checked}); });
    $("hb-rows").addEventListener("click", function (e) {
        var tr = e.target.closest("tr");
        if (tr) { held = held === tr.dataset.id ? null : tr.dataset.id; aim(); rows(); map(); }
    });
    window.addEventListener("pagehide", function () { feeds.stop(); });
    tick();
    setInterval(tick, 500);
})();

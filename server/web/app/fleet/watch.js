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
        if (d) { $("wa-name").textContent = d.name; document.title = d.name + " · HARIS"; }
        if (!r.running) return banner("The drone helper isn't running on this computer, so nothing is arriving. Start it, then this page carries on.");
        if (!board || !d) return banner("This drone isn't on this computer's list. Open it from the Drones page.");
        var quiet = !k || k.heard == null || k.heard > 5;
        banner(!k ? "Nothing has been heard from " + d.name + " on any radio link since the helper started. Is it switched on, and is its radio link listed on the Drones page?"
            : quiet ? "Nothing heard from " + d.name + " for " + Math.round(k.heard || 0) + " seconds. What is shown below is the last that arrived." : "");
        if (!k) return;
        var pos = k.signal && k.signal.position, key = JSON.stringify([k.alt, k.mode, k.armed, k.battery, k.fix, k.satellites, k.heading, Math.round(k.heard || 0), k.control]);
        if (pos) {
            origin = origin || pos;
            var m = metres(pos), last = track[track.length - 1];
            if (!last || Math.hypot(m[0] - last[0], m[1] - last[1]) > 0.3) track.push(m);
            if (track.length > 5000) track.splice(0, 1000);
        }
        if (key !== drawn) {
            drawn = key;
            var away = pos ? Math.round(Math.hypot.apply(null, metres(pos))) : null;
            $("wa-tiles").replaceChildren.apply($("wa-tiles"), [].concat(
                tile("Height", k.alt == null ? "–" : (Math.round(k.alt * 10) / 10) + " m", "above where it took off"),
                tile("Mode", k.mode || "?", k.armed ? "armed" : "disarmed", false),
                tile("Battery", k.battery == null ? "–" : Math.round(k.battery * 100) + "%", "", k.battery != null && k.battery < 0.3),
                tile("GPS", String(k.satellites || 0), "satellites, " + (FIXES[k.fix] || "no position yet"), !(k.fix >= 3)),
                tile("Heading", k.heading == null ? "–" : Math.round(k.heading) + "°", "0° is north"),
                tile("From the start", away == null ? "–" : away + " m", "since this page opened"),
                tile("Last heard", quiet ? Math.round(k.heard || 0) + " s ago" : "now", "on " + k.address, quiet),
                tile("Who is flying", k.control === "haris" ? "HARIS" : "The pilot", k.control === "haris" ? "the mode switch takes it back" : "with the remote")));
        }
        $("wa-track-note").textContent = pos ? "" : "No position yet: the track starts when the drone has a 3D GPS position.";
        draw(k.heading);
    }

    (function poll() {
        fetch("fleet", {cache: "no-store"}).then(function (r) { return r.json(); }).then(show).catch(function () {
            banner("HARIS isn't answering.");
        }).then(function () { setTimeout(poll, 700); });
    })();
    window.addEventListener("resize", function () { draw(); });
})();

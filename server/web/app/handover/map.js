/**
 * The map of a handover mission (docs/handover.md), drawn from the place's own heights, so it needs no map service.
 * Metres from the centre of the place: x east, y north.
 *
 *   var map = HandoverMap(canvas, terrainFeatures, heights);
 *   map.draw(state, {seat, drone, hover, ghosts});       map.at(clientX, clientY) -> {x, y}
 */
(function () {
    "use strict";
    var YOU = "#e78404", AGENT = "#1f6a97", K = 111320;

    window.HandoverMap = function (canvas, features, heights) {
        var g = canvas.getContext("2d"), half = (heights.size - 1) * heights.step / 2, land = relief(heights, features), view = {k: 1, x: 0, y: 0, scale: 1};

        /** Fits the place's square into the canvas; with a point to follow, closer in and around it. */
        function look(follow) {
            var dpr = Math.min(window.devicePixelRatio || 1, 2), w = canvas.clientWidth, h = canvas.clientHeight;
            if (canvas.width !== Math.round(w * dpr) || canvas.height !== Math.round(h * dpr)) { canvas.width = Math.round(w * dpr); canvas.height = Math.round(h * dpr); }
            var k = follow ? w / 700 : Math.max(Math.min(w, h) / (2 * half), Math.min(w / 1560, h / 1520));
            view = {dpr: dpr, w: w, h: h, k: k, x: follow ? follow.x : 90, y: follow ? follow.y : -165};
        }
        function px(x) { return view.w / 2 + (x - view.x) * view.k; }
        function py(y) { return view.h / 2 - (y - view.y) * view.k; }

        function draw(s, o) {
            look(o.follow);
            g.setTransform(view.dpr, 0, 0, view.dpr, 0, 0);
            g.fillStyle = "#7e8b78";
            g.fillRect(0, 0, view.w, view.h);
            g.imageSmoothingQuality = "high";
            g.drawImage(land, px(-half), py(half), 2 * half * view.k, 2 * half * view.k);
            var small = !!o.follow;
            s.areas.forEach(function (a) { area(s, a, o, small); });
            ridge(s, small);
            s.pictures.forEach(function (p) { picture(p, small); });
            hub(s);
            if (o.ghosts) ghosts(s, o.ghosts);
            else {
                s.drones.forEach(function (d) { way(s, d); });
                s.drones.forEach(function (d) { link(s, d); });
                s.drones.forEach(function (d) { drone(s, d, o, small); });
                if (s.helicopter && (s.helicopter.away || s.helicopter.h > 1)) helicopter(s.helicopter);
            }
            scale(small);
        }

        function area(s, a, o, small) {
            var b = a.box, x = px(b[0]), y = py(b[3]), w = (b[2] - b[0]) * view.k, h = (b[3] - b[1]) * view.k, n = a.across, rows = a.seen.length / n;
            g.fillStyle = "rgba(255,255,255,.42)";
            for (var i = 0; i < a.seen.length; i++)
                if (a.seen[i] === "1") {
                    var x0 = Math.round(x + (i % n) * w / n), y0 = Math.round(y + Math.floor(i / n) * h / rows);
                    g.fillRect(x0, y0, Math.round(x + (i % n + 1) * w / n) - x0, Math.round(y + (Math.floor(i / n) + 1) * h / rows) - y0);
                }
            var mine = o.seat && o.seat.id === a.sector, by = null, turn = 0;
            s.drones.forEach(function (d) {
                if (d.order && d.order.area === a.id) by = d.order.by;
                d.orders.forEach(function (q, k) { if (q.area === a.id) { by = q.by; turn = k + 1; } });
            });
            g.lineWidth = by ? 3 : mine ? 1.8 : 1.2;
            g.strokeStyle = by === "operator" ? YOU : by ? AGENT : mine ? "#fff" : "rgba(255,255,255,.65)";
            if (o.hover === a.id) { g.fillStyle = "rgba(231,132,4,.28)"; g.fillRect(x, y, w, h); g.strokeStyle = YOU; }
            g.setLineDash(turn ? [7, 5] : []);
            g.strokeRect(x + 1, y + 1, w - 2, h - 2);
            g.setLineDash([]);
            if (small) return;
            text(a.id, x + 6, y + 15, "600 12px", "#fff");
            if (w > 74) text(a.coverage >= 0.9 ? "searched" : a.coverage > 0 ? Math.round(a.coverage * 100) + "%" : "", x + 28, y + 15, "11px", "#fff");
            if (turn && by === "operator") text("next", x + w - 32, y + h - 6, "600 11px", "#ffd9a3");
            // How likely, as up to five dots
            for (var k = 0, dots = Math.max(1, Math.min(5, Math.round(a.likely / 0.026))); k < dots; k++) { g.fillStyle = "#ffe08a"; g.beginPath(); g.arc(x + 9 + k * 8, y + h - 9, 2.6, 0, 7); g.fill(); }
        }
        function ridge(s, small) {
            g.strokeStyle = "rgba(60,40,20,.75)";
            g.lineWidth = 2;
            g.setLineDash([2, 4]);
            g.beginPath();
            s.ridge.forEach(function (p, i) { g[i ? "lineTo" : "moveTo"](px(p[0]), py(p[1])); });
            g.stroke();
            g.setLineDash([]);
            if (!small) {
                text("Red Tarn", px(-70), py(175), "italic 13px", "#fff", "rgba(20,50,80,.7)");
                text("Striding Edge", px(600), py(70), "italic 13px", "#fff");
                text("Helvellyn", px(-760), py(20), "italic 14px", "#fff");
            }
        }
        function way(s, d) {
            if (!d.path.length || d.away) return;
            g.strokeStyle = d.order && d.order.by === "operator" ? "rgba(231,132,4,.8)" : "rgba(31,106,151,.75)";
            g.lineWidth = 1.6;
            g.beginPath();
            g.moveTo(px(d.x), py(d.y));
            d.path.forEach(function (p) { g.lineTo(px(p[0]), py(p[1])); });
            g.stroke();
        }
        function link(s, d) {
            if (!d.relay) return;
            g.strokeStyle = "rgba(255,255,255,.9)";
            g.lineWidth = 1.4;
            g.setLineDash([3, 5]);
            [[s.base[0], s.base[1]]].concat(s.drones.filter(function (e) { return e.sector === d.sector && e !== d && e.linked && !e.away; }).map(function (e) { return [e.x, e.y]; })).forEach(function (p) {
                g.beginPath(); g.moveTo(px(d.x), py(d.y)); g.lineTo(px(p[0]), py(p[1])); g.stroke();
            });
            g.setLineDash([]);
        }
        function drone(s, d, o, small) {
            var x = px(d.x), y = py(d.y), chosen = o.drone === d.id;
            if (chosen) { g.fillStyle = "rgba(231,132,4,.35)"; g.beginPath(); g.arc(x, y, 17, 0, 7); g.fill(); }
            arrow(x, y, d.heading, d.hand ? YOU : "#fff", d.hand ? 11 : 9, d.linked ? AGENT : "#a32020");
            if (small && !d.hand) return;
            if (d.away && Math.hypot(d.x - s.base[0], d.y - s.base[1]) < 60) return;
            text(d.name.replace("Drone ", ""), x + 11, y + 4, "700 13px", "#fff");
            if (!d.linked && !d.away) text("no link", x + 24, y + 4, "600 12px", "#ffd0d0");
            // Its battery
            g.fillStyle = "rgba(0,0,0,.45)"; g.fillRect(x - 9, y + 13, 18, 3.5);
            g.fillStyle = d.battery < 0.25 ? "#ff7a5c" : "#8fe05a"; g.fillRect(x - 9, y + 13, 18 * d.battery, 3.5);
        }
        function helicopter(h) {
            var x = px(h.x), y = py(h.y);
            g.strokeStyle = "#a32020"; g.lineWidth = 3;
            var a = performance.now() / 60;
            g.beginPath(); g.moveTo(x - 15 * Math.cos(a), y - 15 * Math.sin(a)); g.lineTo(x + 15 * Math.cos(a), y + 15 * Math.sin(a)); g.stroke();
            arrow(x, y, h.heading, "#ffd34d", 11, "#a32020");
            text("Helicopter", x + 16, y + 4, "700 13px", "#fff");
        }
        function picture(p, small) {
            var x = px(p.x), y = py(p.y), c = {confirmed: "#2f7d10", find: YOU, clue: "#7a4fb5", dismissed: "rgba(255,255,255,.6)"}[p.status] || YOU, r = p.status === "dismissed" ? 3 : 7;
            g.fillStyle = c; g.strokeStyle = "#fff"; g.lineWidth = 2;
            g.beginPath(); g.arc(x, y, r, 0, 7); g.fill(); if (r > 3) g.stroke();
            if (r > 3 && !small) text(p.status === "confirmed" ? "walker" : p.status === "clue" ? "rucksack" : "picture " + p.id, x + 11, y + 4, "600 12px", "#fff");
        }
        function hub(s) {
            var x = px(s.base[0]), y = py(s.base[1]);
            g.fillStyle = "#133d5b"; g.strokeStyle = "#fff"; g.lineWidth = 2;
            g.fillRect(x - 8, y - 8, 16, 16); g.strokeRect(x - 8, y - 8, 16, 16);
            text("Base", x + 13, y - 6, "600 12px", "#fff");
        }
        /** The last minute or so again, as a trail that runs to where each drone is now. */
        function ghosts(s, o) {
            s.drones.forEach(function (d) {
                var t = o.tracks[d.id] || [];
                if (o.sector && d.sector !== o.sector || o.drone && o.drone !== d.id || t.length < 2) return;
                var n = Math.max(1, o.part * (t.length - 1)), i = Math.min(t.length - 2, Math.floor(n)), f = Math.min(1, n - i), at = [t[i][0] + (t[i + 1][0] - t[i][0]) * f, t[i][1] + (t[i + 1][1] - t[i][1]) * f];
                g.strokeStyle = "#ffe08a"; g.lineWidth = 3;
                g.beginPath(); g.moveTo(px(t[0][0]), py(t[0][1]));
                for (var k = 1; k <= i; k++) g.lineTo(px(t[k][0]), py(t[k][1]));
                g.lineTo(px(at[0]), py(at[1])); g.stroke();
                arrow(px(at[0]), py(at[1]), Math.atan2(t[i + 1][0] - t[i][0], t[i + 1][1] - t[i][1]) * 180 / Math.PI, "#ffe08a", 10, "#17262f");
                text(d.name, px(at[0]) + 12, py(at[1]) + 4, "700 13px", "#fff");
            });
        }
        function arrow(x, y, heading, colour, size, edge) {
            g.save();
            g.translate(x, y); g.rotate(heading * Math.PI / 180);
            g.beginPath(); g.moveTo(0, -size); g.lineTo(size * 0.75, size * 0.8); g.lineTo(0, size * 0.4); g.lineTo(-size * 0.75, size * 0.8); g.closePath();
            g.lineWidth = 3.5; g.strokeStyle = edge; g.lineJoin = "round"; g.stroke();
            g.fillStyle = colour; g.fill();
            g.restore();
        }
        function text(t, x, y, font, colour, halo) {
            g.font = font + " 'Segoe UI', system-ui, sans-serif";
            g.lineWidth = 3; g.lineJoin = "round";
            g.strokeStyle = halo || "rgba(20,35,45,.75)"; g.strokeText(t, x, y);
            g.fillStyle = colour; g.fillText(t, x, y);
        }
        function scale(small) {
            if (small) return;
            var x = 14, y = view.h - 34, w = 200 * view.k;
            g.strokeStyle = "#fff"; g.lineWidth = 3; g.beginPath(); g.moveTo(x, y); g.lineTo(x + w, y); g.stroke();
            text("200 m", x, y - 7, "12px", "#fff");
        }
        return {
            draw: draw,
            at: function (cx, cy) { var r = canvas.getBoundingClientRect(); return {x: view.x + (cx - r.left - view.w / 2) / view.k, y: view.y - (cy - r.top - view.h / 2) / view.k}; },
            near: function (p, d) { return Math.hypot(p.x - d.x, p.y - d.y) * view.k; }
        };
    };

    /** The hills once, lit from the north-west, with a contour every 50 m and the water. */
    function relief(h, features) {
        var S = 1016, c = document.createElement("canvas"), g, n = h.size, half = (n - 1) * h.step / 2, z = new Float32Array(S * S), a = h.heights;
        c.width = c.height = S;
        g = c.getContext("2d");
        // Smooth between the posts (a quadratic B-spline), or the posts would show as a grid
        function post(i, j) { return a[Math.max(0, Math.min(n - 1, i)) * n + Math.max(0, Math.min(n - 1, j))]; }
        function weights(t) { return [0.5 * (0.5 - t) * (0.5 - t), 0.75 - t * t, 0.5 * (0.5 + t) * (0.5 + t)]; }
        for (var r = 0; r < S; r++) for (var q = 0; q < S; q++) {
            var u = q / (S - 1) * (n - 1), v = r / (S - 1) * (n - 1), j = Math.round(u), i = Math.round(v), wu = weights(u - j), wv = weights(v - i), sum = 0;
            for (var y1 = 0; y1 < 3; y1++) for (var x1 = 0; x1 < 3; x1++) sum += wv[y1] * wu[x1] * post(i + y1 - 1, j + x1 - 1);
            z[r * S + q] = sum / 10;
        }
        var d = g.createImageData(S, S), m = 2 * half / S;
        for (r = 0; r < S; r++) for (q = 0; q < S; q++) {
            var p = r * S + q, e = q < S - 1 ? p + 1 : p, s = r < S - 1 ? p + S : p, gx = (z[e] - z[p]) / m, gy = (z[s] - z[p]) / m;
            var l = Math.max(0.42, Math.min(1.2, 0.86 + (gx + gy) * 0.36)), t = Math.max(0, Math.min(1, (z[p] + 420) / 640));
            var line = Math.floor(z[p] / 50) !== Math.floor(z[e] / 50) || Math.floor(z[p] / 50) !== Math.floor(z[s] / 50) ? 0.86 : 1;
            d.data[p * 4] = (118 + 58 * t) * l * line; d.data[p * 4 + 1] = (142 + 22 * t) * l * line; d.data[p * 4 + 2] = (92 + 52 * t) * l * line; d.data[p * 4 + 3] = 255;
        }
        g.putImageData(d, 0, 0);
        g.fillStyle = "#5b8fb4";
        features.forEach(function (f) {
            if (f.properties["class"] !== "water" || f.geometry.type !== "Polygon") return;
            g.beginPath();
            f.geometry.coordinates[0].forEach(function (w, i) {
                var x = (w[0] - h.centre.lng) * K * Math.cos(h.centre.lat * Math.PI / 180), y = (w[1] - h.centre.lat) * K;
                g[i ? "lineTo" : "moveTo"]((x + half) / m, (half - y) / m);
            });
            g.fill();
        });
        return c;
    }
})();

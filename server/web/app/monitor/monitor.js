/*
 * Fleet monitor (monitor.html): every drone in the mission on one touch-friendly screen, made for a tablet next to
 * the pilot.
 *
 *  - Real drones (vehicle gateway) from GET /vehicles and GET /vehicles/<id> every second: link, who is in control,
 *    flight state, battery, altitude, speed, task, and Hold / Follow tasks / Return home buttons.
 *  - Simulated drones from /state.json every two seconds, so a mixed mission shows everything.
 *  - A north-up map of the geofence, hub, tasks, tracks and drones. Tap a drone on the map to find its card.
 *  - Alerts when a link goes stale or is lost, the pilot takes over, a drone runs low on battery, or a simulated
 *    drone times out. The tablet vibrates for a new alert where it can.
 *  - Hold all and Return all home, each behind a confirm.
 *
 * Read-only apart from the same commands the drone popup and drone screen send. Plain script, no framework, so it
 * runs on older tablet browsers too. See docs/real-vehicles.md.
 */
(function () {
    "use strict";

    var $ = function (id) { return document.getElementById(id); };
    var LOW_BATTERY = 0.25;

    var fleet = {enabled: false, limits: null, vehicles: []};   // GET /vehicles
    var details = {};                                          // id -> GET /vehicles/<id>
    var mission = {agents: [], tasks: [], hub: null, time: null, inProgress: false, name: ""};
    var seen = {};                                             // id -> last state, for alerts
    var alerts = [];
    var focusId = null, focusUntil = 0;
    var serverError = "";

    // ---------------------------------------------------------------------------------------------------------
    // Server

    function getJson(url) {
        return fetch(url, {cache: "no-store"}).then(function (r) {
            return r.json().catch(function () { return {}; }).then(function (body) {
                if (!r.ok) {
                    var e = new Error(body.error || "HTTP " + r.status);
                    e.status = r.status;
                    throw e;
                }
                return body;
            });
        });
    }

    function postJson(url, body) {
        return fetch(url, {method: "POST", headers: {"Content-Type": "application/json"}, body: JSON.stringify(body)})
            .then(function (r) {
                return r.text().then(function (t) {
                    var j = {};
                    try { j = t ? JSON.parse(t) : {}; } catch (e) { /* plain text */ }
                    if (!r.ok) throw new Error(j.error || t || ("HTTP " + r.status));
                    return j;
                });
            });
    }

    function refreshFleet() {
        getJson("/vehicles").then(function (all) {
            fleet = {enabled: !!all.enabled, limits: all.limits || null, vehicles: all.vehicles || []};
            serverError = "";
            var ids = {};
            fleet.vehicles.forEach(function (v) { ids[v.id] = true; });
            Object.keys(details).forEach(function (id) { if (!ids[id]) delete details[id]; });
            return Promise.all(fleet.vehicles.map(function (v) {
                return getJson("/vehicles/" + encodeURIComponent(v.id)).then(function (d) { details[v.id] = d; })
                    .catch(function () { /* keep the last one */ });
            }));
        }).catch(function (e) {
            // 403 on the public online demo: real vehicles are off there, simulated drones still show
            fleet = {enabled: false, limits: null, vehicles: []};
            serverError = e.status === 403 ? "" : "Can't reach HARIS (" + e.message + "). Is the laptop still running it?";
        }).then(render);
    }

    function refreshMission() {
        getJson("/state.json").then(function (s) {
            mission = {
                agents: (s.agents || []).filter(function (a) { return a.type !== "hub" && a.visible !== false; }),
                tasks: (s.tasks || []).map(function (t) { return {id: t.id, lat: t.coordinate.latitude, lng: t.coordinate.longitude}; }),
                hub: s.hubLocation ? {lat: s.hubLocation.latitude, lng: s.hubLocation.longitude} : null,
                time: s.time, inProgress: !!s.inProgress, name: s.gameId || ""
            };
        }).catch(function (e) {
            serverError = "Can't reach HARIS (" + e.message + "). Is the laptop still running it?";
        }).then(render);
    }

    function command(id, type) {
        return postJson("/vehicles/" + encodeURIComponent(id) + "/command", {type: type})
            .then(refreshFleet)
            .catch(function (e) { addAlert(id, "bad", "Command refused: " + e.message); render(); });
    }

    // ---------------------------------------------------------------------------------------------------------
    // One list of drones: real ones first, then simulated ones the gateway doesn't know

    function drones() {
        var list = [];
        var real = {};
        fleet.vehicles.forEach(function (v) {
            real[v.id] = true;
            var d = details[v.id] || {};
            var pos = d.position || {};
            // The server marks a silent link stale or lost as the mission runs; before the mission starts it may
            // not have yet, so judge by the age of the last telemetry too.
            var link = v.link;   // the gateway's defaults: stale after 3 s of silence, lost after 15 s (SafetyPolicy)
            if (v.secondsSinceTelemetry != null && link !== "lost") {
                if (v.secondsSinceTelemetry > 15) link = "lost";
                else if (v.secondsSinceTelemetry > 3) link = "stale";
            }
            list.push({
                id: v.id, real: true, name: v.name || v.id, platform: v.model || v.platform || "",
                link: link, control: v.control, flightState: v.flightState,
                override: (v.command && /^(hold|rth|teleop)$/.test(v.command.type)) ? v.command.type : (d.teleop && d.teleop.active ? "teleop" : null),
                lat: pos.lat, lng: pos.lng, alt: pos.alt, heading: d.heading, speed: d.speed,
                battery: d.battery, task: d.taskId || "", age: v.secondsSinceTelemetry, message: v.message || "",
                track: d.track || []
            });
        });
        mission.agents.forEach(function (a) {
            if (real[a.id] || !a.simulated) return;
            list.push({
                id: a.id, real: false, name: a.id, platform: "Simulated",
                link: a.timedOut ? "lost" : "ok", control: "haris", flightState: a.altitude > 0 ? "flying" : "landed",
                lat: a.coordinate && a.coordinate.latitude, lng: a.coordinate && a.coordinate.longitude,
                alt: a.altitude, heading: a.heading, speed: null, battery: a.battery,   // a.speed is its top speed, not its speed now
                task: a.allocatedTaskId || "", track: []
            });
        });
        return list;
    }

    // ---------------------------------------------------------------------------------------------------------
    // Alerts

    function addAlert(id, level, text) {
        alerts.unshift({at: new Date(), id: id, level: level, text: text});
        alerts = alerts.slice(0, 8);
        if (navigator.vibrate && level !== "ok") try { navigator.vibrate(level === "bad" ? [200, 100, 200] : 150); } catch (e) { /* not allowed yet */ }
    }

    function checkAlerts(list) {
        list.forEach(function (d) {
            var before = seen[d.id];
            var now = {link: d.link, control: d.control, low: d.battery != null && d.battery < LOW_BATTERY};
            seen[d.id] = now;
            if (!before) return;
            if (before.link !== now.link) {
                if (now.link === "lost") addAlert(d.id, "bad", d.real ? "Link lost" : "Timed out");
                else if (now.link === "stale") addAlert(d.id, "warn", "Link is stale");
                else if (before.link !== "ok") addAlert(d.id, "ok", "Link back");
            }
            if (before.control !== now.control) addAlert(d.id, now.control === "pilot" ? "warn" : "ok", now.control === "pilot" ? "Pilot took control" : "HARIS has control again");
            if (!before.low && now.low) addAlert(d.id, "warn", "Battery below " + Math.round(LOW_BATTERY * 100) + "%");
        });
    }

    // ---------------------------------------------------------------------------------------------------------
    // Rendering

    function fmt(n, d, unit) { return n == null || isNaN(n) ? "–" : Number(n).toFixed(d) + (unit || ""); }
    function el(tag, cls, text) { var e = document.createElement(tag); if (cls) e.className = cls; if (text != null) e.textContent = text; return e; }
    function clock(t) {
        if (t == null) return "";
        t = Math.max(0, Math.floor(t));
        var h = Math.floor(t / 3600), m = Math.floor(t / 60) % 60, s = t % 60;
        return (h ? h + ":" + String(m).padStart(2, "0") : m) + ":" + String(s).padStart(2, "0");
    }

    var STATUS = {
        lost: ["bad", "Link lost"], stale: ["warn", "Link stale"],
        pilot: ["warn", "Pilot has it"], teleop: ["warn", "Manual control"], hold: ["info", "Holding"], rth: ["warn", "Returning home"]
    };

    function statusOf(d) {
        if (d.link === "lost") return STATUS.lost;
        if (d.link === "stale") return STATUS.stale;
        if (d.control === "pilot") return STATUS.pilot;
        if (d.override && STATUS[d.override]) return STATUS[d.override];
        if (d.flightState && d.flightState !== "flying") return ["info", d.flightState.charAt(0).toUpperCase() + d.flightState.slice(1)];
        return ["ok", d.task ? "On " + d.task : d.real ? "Following tasks" : "No task"];
    }

    function render() {
        var list = drones();
        checkAlerts(list);

        var realCount = list.filter(function (d) { return d.real; }).length;
        var simCount = list.length - realCount;
        var bits = [];
        if (mission.name) bits.push(mission.name);
        bits.push(realCount && simCount ? realCount + " real, " + simCount + " simulated" : realCount ? realCount + " real" : simCount + " simulated");
        if (mission.time != null) bits.push((mission.inProgress ? "running " : "") + clock(mission.time));
        $("fm-sub").textContent = bits.join(" · ");
        $("fm-all").hidden = !realCount;

        var b = $("fm-banner");
        var msg = serverError || (!list.length ? (fleet.enabled
            ? "No drones yet. Start the mission on the laptop, or connect a real drone."
            : "No drones yet. Load a mission on the laptop, then this page fills in by itself.") : "");
        b.hidden = !msg;
        b.textContent = msg;

        renderAlerts();
        renderCards(list);
        drawMap(list);
    }

    function renderAlerts() {
        $("fm-alerts").hidden = !alerts.length;
        var ol = $("fm-alert-list");
        ol.innerHTML = "";
        alerts.forEach(function (a) {
            var li = el("li", "fm-alert " + a.level);
            li.appendChild(el("time", null, a.at.toLocaleTimeString([], {hour: "2-digit", minute: "2-digit", second: "2-digit"})));
            li.appendChild(el("b", null, a.id));
            li.appendChild(el("span", null, a.text));
            li.addEventListener("click", function () { focus(a.id, true); });
            ol.appendChild(li);
        });
    }

    var cardEls = {};

    function renderCards(list) {
        var host = $("fm-cards");
        var keep = {};
        list.forEach(function (d, i) {
            keep[d.id] = true;
            var c = cardEls[d.id] || makeCard(d);
            cardEls[d.id] = c;
            fillCard(c, d);
            if (host.children[i] !== c) host.insertBefore(c, host.children[i] || null);
        });
        Object.keys(cardEls).forEach(function (id) { if (!keep[id]) { cardEls[id].remove(); delete cardEls[id]; } });
    }

    function makeCard(d) {
        var c = el("article", "fm-card" + (d.real ? " real" : " sim"));
        c.setAttribute("data-id", d.id);
        c.innerHTML =
            "<div class='fm-card-head'><div><div class='fm-card-name'></div><div class='fm-card-plat'></div></div><span class='fm-status'></span></div>" +
            "<div class='fm-figs'>" +
            "<div><span class='fm-lbl'>Battery</span><span class='fm-bat'><i></i></span><b class='v-bat'></b></div>" +
            "<div><span class='fm-lbl'>Altitude</span><b class='v-alt'></b></div>" +
            "<div><span class='fm-lbl'>Speed</span><b class='v-spd'></b></div>" +
            "<div><span class='fm-lbl'>Link</span><b class='v-link'></b></div>" +
            "</div><div class='fm-note'></div>";
        if (d.real) {
            var row = el("div", "fm-card-buttons");
            [["hold", "Hold", "Stop and hover"], ["resume", "Resume", "Follow the tasks HARIS allocates"], ["rth", "Home", "The drone's own return to home (it lands there)"]].forEach(function (b) {
                var btn = el("button", "fm-btn" + (b[0] === "rth" ? " fm-btn-warn" : ""), b[1]);
                btn.type = "button";
                btn.title = b[2];
                btn.setAttribute("data-cmd", b[0]);
                btn.addEventListener("click", function (e) {
                    e.stopPropagation();
                    if (b[0] === "rth") ask("Send " + d.id + " home? It flies back and lands there.", function () { command(d.id, "rth"); });
                    else command(d.id, b[0]);
                });
                row.appendChild(btn);
            });
            var open = el("a", "fm-btn fm-btn-open", "Open ›");
            open.title = "Drone screen: camera, map and manual control";
            open.href = "drone.html?id=" + encodeURIComponent(d.id) + "&from=monitor";
            open.addEventListener("click", function (e) { e.stopPropagation(); });
            row.appendChild(open);
            c.appendChild(row);
        }
        c.addEventListener("click", function () { focus(d.id, false); });
        return c;
    }

    function fillCard(c, d) {
        var st = statusOf(d);
        c.querySelector(".fm-card-name").textContent = d.real && d.name !== d.id ? d.id + " · " + d.name : d.id;
        c.querySelector(".fm-card-plat").textContent = d.platform;
        var s = c.querySelector(".fm-status");
        s.className = "fm-status " + st[0];
        s.textContent = st[1];
        c.classList.toggle("alarm", st[0] === "bad");
        c.classList.toggle("focus", focusId === d.id && Date.now() < focusUntil);
        var bat = d.battery == null ? null : Math.max(0, Math.min(1, d.battery));
        var bar = c.querySelector(".fm-bat i");
        bar.style.width = bat == null ? "0" : Math.round(bat * 100) + "%";
        bar.className = bat != null && bat < LOW_BATTERY ? "low" : "";
        c.querySelector(".v-bat").textContent = bat == null ? "–" : Math.round(bat * 100) + "%";
        c.querySelector(".v-alt").textContent = fmt(d.alt, 0, " m");
        c.querySelector(".v-spd").textContent = fmt(d.speed, 1, " m/s");
        c.querySelector(".v-link").textContent = d.real ? (d.link === "ok" ? "ok" : d.link) + (d.age != null ? " · " + fmt(d.age, 1, " s") : "") : (d.link === "ok" ? "simulated" : "timed out");
        var note = [];
        if (d.task) note.push(/^task/i.test(d.task) ? d.task : "Task " + d.task);
        if (d.real && d.flightState) note.push(d.flightState);
        if (d.message) note.push(d.message);
        c.querySelector(".fm-note").textContent = note.join(" · ");
        c.querySelectorAll("[data-cmd]").forEach(function (b) {
            var cmd = b.getAttribute("data-cmd");
            b.classList.toggle("active", cmd === d.override || (cmd === "resume" && !d.override));
            b.disabled = d.link === "lost" || d.control === "pilot";
        });
    }

    function focus(id, scroll) {
        focusId = id;
        focusUntil = Date.now() + 2500;
        var c = cardEls[id];
        if (c && scroll) c.scrollIntoView({behavior: "smooth", block: "nearest"});
        render();
        setTimeout(render, 2600);
    }

    // ---------------------------------------------------------------------------------------------------------
    // Map: local metres, north up, fitted to the geofence and everything in the mission

    var lastProj = null;

    function drawMap(list) {
        var canvas = $("fm-map");
        var dpr = window.devicePixelRatio || 1;
        var W = canvas.clientWidth, H = canvas.clientHeight;
        if (!W || !H) return;
        if (canvas.width !== Math.round(W * dpr) || canvas.height !== Math.round(H * dpr)) { canvas.width = Math.round(W * dpr); canvas.height = Math.round(H * dpr); }
        var ctx = canvas.getContext("2d");
        ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
        ctx.clearRect(0, 0, W, H);

        var fence = (fleet.limits || {}).geofence || null;
        var pts = [];
        list.forEach(function (d) { if (d.lat != null) pts.push([d.lat, d.lng]); });
        mission.tasks.forEach(function (t) { pts.push([t.lat, t.lng]); });
        if (mission.hub) pts.push([mission.hub.lat, mission.hub.lng]);
        if (fence && fence.polygon) fence.polygon.forEach(function (q) { pts.push([q.lat, q.lng]); });
        var c = fence && fence.centre ? fence.centre : null;
        if (!c && pts.length) {
            var la = pts.map(function (p) { return p[0]; }), ln = pts.map(function (p) { return p[1]; });
            c = {lat: (Math.min.apply(null, la) + Math.max.apply(null, la)) / 2, lng: (Math.min.apply(null, ln) + Math.max.apply(null, ln)) / 2};
        }
        if (!c) { lastProj = null; return; }
        var cosLat = Math.cos(c.lat * Math.PI / 180);
        var toXY = function (lat, lng) { return [(lng - c.lng) * 111320 * cosLat, (lat - c.lat) * 111320]; };
        var ex = 60, ey = 60;
        if (fence && fence.radius) { ex = Math.max(ex, fence.radius); ey = Math.max(ey, fence.radius); }
        pts.forEach(function (p) { var m = toXY(p[0], p[1]); ex = Math.max(ex, Math.abs(m[0])); ey = Math.max(ey, Math.abs(m[1])); });
        var s = Math.min(W / 2 / (ex * 1.12), H / 2 / (ey * 1.12));
        var px = function (lat, lng) { var m = toXY(lat, lng); return [W / 2 + m[0] * s, H / 2 - m[1] * s]; };
        lastProj = px;

        // grid
        var span = Math.max(W, H) / s;
        var step = span > 4000 ? 500 : span > 1600 ? 200 : span > 800 ? 100 : 50;
        ctx.strokeStyle = "#dde5ea"; ctx.lineWidth = 1;
        for (var gx = -Math.ceil(W / 2 / s / step) * step; gx * s < W / 2; gx += step) { ctx.beginPath(); ctx.moveTo(W / 2 + gx * s, 0); ctx.lineTo(W / 2 + gx * s, H); ctx.stroke(); }
        for (var gy = -Math.ceil(H / 2 / s / step) * step; gy * s < H / 2; gy += step) { ctx.beginPath(); ctx.moveTo(0, H / 2 + gy * s); ctx.lineTo(W, H / 2 + gy * s); ctx.stroke(); }

        // geofence
        if (fence) {
            ctx.strokeStyle = "#a32020"; ctx.setLineDash([6, 4]); ctx.lineWidth = 1.5;
            ctx.beginPath();
            if (fence.polygon) fence.polygon.forEach(function (q, i) { var p = px(q.lat, q.lng); if (i) ctx.lineTo(p[0], p[1]); else ctx.moveTo(p[0], p[1]); });
            else if (fence.radius) { var fc = px(fence.centre.lat, fence.centre.lng); ctx.arc(fc[0], fc[1], fence.radius * s, 0, Math.PI * 2); }
            ctx.closePath(); ctx.stroke(); ctx.setLineDash([]);
        }
        // hub
        if (mission.hub) {
            var h = px(mission.hub.lat, mission.hub.lng);
            ctx.fillStyle = "#133d5b"; ctx.fillRect(h[0] - 7, h[1] - 7, 14, 14);
            ctx.fillStyle = "#fff"; ctx.font = "bold 10px sans-serif"; ctx.textAlign = "center"; ctx.fillText("H", h[0], h[1] + 4);
        }
        // tasks
        ctx.font = "12px sans-serif"; ctx.textAlign = "left";
        mission.tasks.forEach(function (t) {
            var p = px(t.lat, t.lng);
            ctx.fillStyle = "#fb9d23aa";
            ctx.beginPath(); ctx.arc(p[0], p[1], 5, 0, Math.PI * 2); ctx.fill();
            ctx.fillStyle = "#5a6b76"; ctx.fillText(t.id, p[0] + 8, p[1] + 4);
        });
        // tracks of real drones
        list.forEach(function (d) {
            if (d.track.length < 2) return;
            ctx.strokeStyle = "#3093c788"; ctx.lineWidth = 2;
            ctx.beginPath();
            d.track.forEach(function (t, i) { var p = px(t[0], t[1]); if (i) ctx.lineTo(p[0], p[1]); else ctx.moveTo(p[0], p[1]); });
            ctx.stroke();
        });
        // drones
        list.forEach(function (d) {
            if (d.lat == null) return;
            var q = px(d.lat, d.lng);
            var col = d.link === "lost" ? "#a32020" : d.control === "pilot" || d.link === "stale" ? "#e78404" : d.real ? "#133d5b" : "#6f8796";
            if (focusId === d.id && Date.now() < focusUntil) {
                ctx.strokeStyle = "#e78404"; ctx.lineWidth = 3;
                ctx.beginPath(); ctx.arc(q[0], q[1], 20, 0, Math.PI * 2); ctx.stroke();
            }
            ctx.save(); ctx.translate(q[0], q[1]); ctx.rotate((d.heading || 0) * Math.PI / 180);
            ctx.fillStyle = col;
            var k = d.real ? 1.25 : 1;
            ctx.beginPath(); ctx.moveTo(0, -12 * k); ctx.lineTo(8 * k, 9 * k); ctx.lineTo(0, 4 * k); ctx.lineTo(-8 * k, 9 * k); ctx.closePath(); ctx.fill();
            ctx.restore();
            ctx.font = (d.real ? "bold " : "") + "12px sans-serif"; ctx.textAlign = "left";
            ctx.lineWidth = 3; ctx.strokeStyle = "#ffffffcc"; ctx.strokeText(d.id, q[0] + 12, q[1] - 8);
            ctx.fillStyle = col; ctx.fillText(d.id, q[0] + 12, q[1] - 8);
        });
        // north and scale
        ctx.fillStyle = "#5a6b76"; ctx.font = "bold 12px sans-serif"; ctx.textAlign = "center";
        ctx.fillText("N ↑", W - 20, 18);
        ctx.fillRect(12, H - 14, step * s, 2);
        ctx.textAlign = "left"; ctx.font = "11px sans-serif";
        ctx.fillText(step + " m", 12, H - 18);
    }

    // Tap a drone on the map to light up its card
    $("fm-map").addEventListener("click", function (e) {
        if (!lastProj) return;
        var r = this.getBoundingClientRect();
        var x = e.clientX - r.left, y = e.clientY - r.top;
        var best = null, bestD = 40;
        drones().forEach(function (d) {
            if (d.lat == null) return;
            var p = lastProj(d.lat, d.lng);
            var dd = Math.hypot(p[0] - x, p[1] - y);
            if (dd < bestD) { bestD = dd; best = d.id; }
        });
        if (best) focus(best, true);
    });

    // ---------------------------------------------------------------------------------------------------------
    // Confirm (an in-page box, not window.confirm, so the page keeps updating behind it)

    var pending = null;
    function ask(text, yes) {
        pending = yes;
        $("fm-confirm-text").textContent = text;
        $("fm-confirm").hidden = false;
        $("fm-confirm-no").focus();
    }
    function closeAsk() { pending = null; $("fm-confirm").hidden = true; }
    $("fm-confirm-no").addEventListener("click", closeAsk);
    $("fm-confirm").addEventListener("click", function (e) { if (e.target === this) closeAsk(); });
    $("fm-confirm-yes").addEventListener("click", function () { var f = pending; closeAsk(); if (f) f(); });
    document.addEventListener("keydown", function (e) { if (e.key === "Escape" && pending) closeAsk(); });

    $("fm-all").addEventListener("click", function (e) {
        var b = e.target.closest("[data-all]");
        if (!b) return;
        var type = b.getAttribute("data-all");
        var ids = fleet.vehicles.filter(function (v) { return v.link !== "lost" && v.control !== "pilot"; }).map(function (v) { return v.id; });
        if (!ids.length) { addAlert("All", "warn", "No drone can take commands right now"); render(); return; }
        ask(type === "rth"
                ? "Send all " + ids.length + " real drones home? Each flies back and lands there."
                : "Hold all " + ids.length + " real drones where they are?",
            function () { ids.forEach(function (id) { command(id, type); }); addAlert("All", "ok", type === "rth" ? "Sent home" : "Holding"); });
    });

    $("fm-alert-clear").addEventListener("click", function () { alerts = []; render(); });

    // ---------------------------------------------------------------------------------------------------------
    // Keep the tablet's screen on while the page is open (only where the browser allows it: localhost or HTTPS)

    var wakeLock = null;
    function keepAwake() {
        if (!("wakeLock" in navigator) || document.hidden || wakeLock) return;
        navigator.wakeLock.request("screen").then(function (l) {
            wakeLock = l;
            l.addEventListener("release", function () { wakeLock = null; });
        }).catch(function () { /* not allowed here */ });
    }
    document.addEventListener("visibilitychange", keepAwake);
    document.addEventListener("pointerdown", keepAwake, {once: true});
    keepAwake();

    window.addEventListener("resize", render);
    refreshFleet();
    refreshMission();
    setInterval(refreshFleet, 1000);
    setInterval(refreshMission, 2000);
})();

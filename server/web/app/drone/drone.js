/*
 * Drone screen (drone.html?id=UAV-1): one real vehicle connected through the vehicle gateway.
 *
 *  - Telemetry, link and control state, a north-up map of the geofence, track and tasks, and the gateway's events,
 *    from GET /vehicles/<id> four times a second.
 *  - The drone's camera feed, if its adapter announced one (WebRTC/WHEP, HLS, MJPEG or a video file).
 *  - Control: follow tasks, hold, return home, or manual control (teleop). In manual control the page sends the
 *    wanted velocity to POST /vehicles/<id>/teleop about 7 times a second WHILE a key, button or stick is held. The
 *    server keeps it for 0.7 s and the drone for 1 s after the last update, so letting go, closing the page or losing
 *    the network stops the drone. The server and the drone both clamp it to the mission's limits.
 *
 * Plain script, no framework, so it works on its own page. See docs/real-vehicles.md.
 */
(function () {
    "use strict";

    var $ = function (id) { return document.getElementById(id); };
    var params = new URLSearchParams(location.search);
    var vehicleId = params.get("id");
    var detail = null;
    var tasks = [], hub = null;
    var lastError = "";

    // ---------------------------------------------------------------------------------------------------------
    // Server

    function getJson(url) {
        return fetch(url, {cache: "no-store"}).then(function (r) {
            return r.json().catch(function () { return {}; }).then(function (body) {
                if (!r.ok) {
                    var e = new Error(body.error || (r.status === 403 ? "Real vehicles are not available here (online demo)" : "HTTP " + r.status));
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
                    if (!r.ok) { var e = new Error(j.error || t || ("HTTP " + r.status)); e.status = r.status; throw e; }
                    return j;
                });
            });
    }

    function banner(text) {
        var b = $("dr-banner");
        b.hidden = !text;
        b.textContent = text || "";
    }

    function refreshList() {
        getJson("/vehicles").then(function (all) {
            var vs = all.vehicles || [];
            var sel = $("dr-select");
            var want = vs.map(function (v) { return v.id; }).join(",");
            if (sel.getAttribute("data-ids") !== want) {
                sel.setAttribute("data-ids", want);
                sel.innerHTML = "";
                vs.forEach(function (v) {
                    var o = document.createElement("option");
                    o.value = v.id;
                    o.textContent = v.id + " · " + v.name;
                    sel.appendChild(o);
                });
            }
            if (!vehicleId && vs.length) choose(vs[0].id);
            sel.value = vehicleId || "";
            if (!all.enabled) banner("The loaded mission doesn't allow real vehicles (scenario key \"realVehicles\").");
            else if (!vs.length) banner("No real drone is connected. Start an adapter (the DJI app, or tools/vehicles/fake_drone.py for testing).");
            else if (vehicleId && !vs.some(function (v) { return v.id === vehicleId; })) banner(vehicleId + " is no longer connected. Pick another drone above.");
            else if (lastError) banner(lastError);
            else banner("");
        }).catch(function (e) { banner(e.message); });
    }

    function refreshDetail() {
        if (!vehicleId) return;
        getJson("/vehicles/" + encodeURIComponent(vehicleId)).then(function (d) {
            detail = d;
            lastError = "";
            render();
        }).catch(function (e) {
            lastError = e.status === 404 ? "" : e.message;
            if (e.status === 404) { detail = null; render(); }
        });
    }

    function refreshMission() {
        getJson("/state.json").then(function (s) {
            tasks = (s.tasks || []).map(function (t) { return {id: t.id, lat: t.coordinate.latitude, lng: t.coordinate.longitude}; });
            hub = s.hubLocation ? {lat: s.hubLocation.latitude, lng: s.hubLocation.longitude} : null;
        }).catch(function () { /* map just shows fewer things */ });
    }

    function choose(id) {
        if (id === vehicleId) return;
        stopTeleopInput();
        vehicleId = id;
        detail = null;
        history.replaceState(null, "", "?id=" + encodeURIComponent(id));
        mountCamera(null);
        refreshDetail();
    }

    $("dr-select").addEventListener("change", function () { choose(this.value); });

    // ---------------------------------------------------------------------------------------------------------
    // Rendering

    function fmt(n, d, unit) { return n == null || isNaN(n) ? "–" : Number(n).toFixed(d) + (unit || ""); }

    function compass(h) {
        if (h == null || isNaN(h)) return "";
        return ["N", "NE", "E", "SE", "S", "SW", "W", "NW"][Math.round(((h % 360) + 360) % 360 / 45) % 8];
    }

    function render() {
        var d = detail;
        if (!d) {
            $("dr-name").textContent = vehicleId ? vehicleId : "Drone screen";
            $("dr-sub").textContent = "Waiting for the drone…";
            return;
        }
        document.title = d.id + " · Drone screen · HARIS";
        $("dr-name").textContent = d.id + " · " + d.name;
        $("dr-sub").textContent = d.model + " · " + d.platform;

        var link = $("dr-link");
        link.textContent = "Link " + d.link;
        link.className = "dr-badge " + (d.link === "ok" ? "ok" : d.link === "stale" ? "warn" : "bad");
        var ctl = $("dr-control");
        ctl.textContent = d.control === "pilot" ? "Pilot has control" : "HARIS has control";
        ctl.className = "dr-badge " + (d.control === "pilot" ? "warn" : "ok");
        $("dr-age").textContent = d.secondsSinceTelemetry < 1 ? "live" : fmt(d.secondsSinceTelemetry, 1, " s ago");

        var p = d.position || {};
        $("hud-alt").textContent = "ALT " + fmt(p.alt, 1, " m");
        $("hud-spd").textContent = "SPD " + fmt(d.speed, 1, " m/s");
        $("hud-hdg").textContent = "HDG " + fmt(d.heading, 0, "° ") + compass(d.heading);
        $("hud-bat").textContent = "BAT " + (d.battery == null ? "–" : Math.round(d.battery * 100) + "%");

        var cmd = d.command || {};
        var cmdText = cmd.type ? "#" + cmd.id + " " + cmd.type + (cmd.waypoints ? " (" + cmd.waypoints.length + (cmd.waypoints.length === 1 ? " waypoint)" : " waypoints)") : "") : "none yet";
        var bat = d.battery == null ? "–" : "<span class='dr-bar'><i style='width:" + Math.round(d.battery * 100) + "%'></i></span>" + Math.round(d.battery * 100) + "%";
        var rows = [
            ["Flight", esc(d.flightState)],
            ["Altitude", fmt(p.alt, 1, " m")],
            ["Speed", fmt(d.speed, 1, " m/s")],
            ["Heading", fmt(d.heading, 0, "° ") + compass(d.heading)],
            ["Battery", bat],
            ["Position", fmt(p.lat, 6) + ", " + fmt(p.lng, 6)],
            ["Task", esc(d.taskId || "none")],
            ["Command", esc(cmdText)],
            ["Link", esc(d.link) + " · " + fmt(d.secondsSinceTelemetry, 1, " s since telemetry")]
        ];
        if (d.message) rows.push(["Note", esc(d.message)]);
        $("dr-tel").innerHTML = rows.map(function (r) { return "<dt>" + r[0] + "</dt><dd>" + r[1] + "</dd>"; }).join("");

        renderControl(d);
        renderEvents(d.events || []);
        drawMap(d);
        var feed = d.feed;
        mountCamera(feed);
    }

    function esc(s) {
        return String(s == null ? "" : s).replace(/[&<>"']/g, function (c) { return "&#" + c.charCodeAt(0) + ";"; });
    }

    function renderControl(d) {
        var mode = d.override === "teleop" ? "teleop" : d.override || "resume";
        var pilot = d.control === "pilot";
        var linkOk = d.link === "ok";
        document.querySelectorAll(".dr-modes button").forEach(function (b) {
            b.classList.toggle("active", b.getAttribute("data-cmd") === mode);
            b.disabled = !linkOk || (pilot && b.getAttribute("data-cmd") === "teleop");
        });
        $("dr-mode").textContent = pilot ? "Pilot has control: HARIS commands are paused"
            : !linkOk ? "Link " + d.link + ": no commands are sent"
            : {resume: "Following the tasks HARIS allocates", hold: "Holding (operator)", rth: "Returning home (operator)", teleop: "Manual control", path: "Repeating a path you have flown"}[mode];
        var teleopOn = mode === "teleop" && !pilot && linkOk;
        $("dr-teleop").hidden = mode !== "teleop";
        $("dr-teleop").classList.toggle("off", !teleopOn);
        var t = d.teleop || {};
        var slider = $("dr-speed");
        if (t.maxSpeed && Number(slider.max) !== t.maxSpeed) {
            slider.max = t.maxSpeed;
            if (Number(slider.value) > t.maxSpeed) slider.value = t.maxSpeed;
            $("dr-speed-val").textContent = Number(slider.value).toFixed(1) + " m/s";
        }
        if (!teleopOn) stopTeleopInput();
        teleop.enabled = teleopOn;
        teleop.maxClimb = t.maxClimb || 2;
        teleop.maxYaw = t.maxYawRate || 45;
        if (mode === "teleop") {
            var st = $("dr-teleop-status");
            if (pilot) setStatus("The pilot has taken over. Manual control is paused until they hand back.", "bad");
            else if (!linkOk) setStatus("Link " + d.link + ": manual control is paused.", "bad");
            else if (teleop.error) setStatus(teleop.error, "bad");
            else if (t.note) setStatus(t.note + ".", "warn");
            else if (teleop.active) setStatus(describeMotion(), "");
            else if (st.className.indexOf("bad") >= 0 || st.textContent === "") setStatus("Hold a control to fly. The drone hovers when you let go.", "");
        }
    }

    function setStatus(text, cls) {
        var st = $("dr-teleop-status");
        st.textContent = text;
        st.className = "dr-teleop-status" + (cls ? " " + cls : "");
    }

    function renderEvents(events) {
        var html = events.slice().reverse().map(function (e) {
            var when = new Date(e.at);
            var hh = when.toTimeString().slice(0, 8);
            var cls = e.code + (e.code === "VLINK" && !/ok$/.test(e.text) ? " VLINK-bad" : "");
            return "<li class='" + esc(cls) + "'><time title='mission time " + esc(e.time) + " s'>" + hh + "</time><span>" + esc(e.text) + "</span></li>";
        }).join("");
        var ol = $("dr-events");
        if (ol.getAttribute("data-html") !== html) { ol.setAttribute("data-html", html); ol.innerHTML = html; }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Map: local metres around the geofence, north up

    function drawMap(d) {
        var canvas = $("dr-map");
        var dpr = window.devicePixelRatio || 1;
        var W = canvas.clientWidth || 440, H = Math.round(W * 300 / 440);
        if (canvas.width !== W * dpr) { canvas.width = W * dpr; canvas.height = H * dpr; }
        var ctx = canvas.getContext("2d");
        ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
        ctx.clearRect(0, 0, W, H);
        var fence = (d.limits || {}).geofence || {};
        var pos = d.position || {};
        var c = fence.centre || (pos.lat != null ? {lat: pos.lat, lng: pos.lng} : null);
        if (!c) return;
        var cosLat = Math.cos(c.lat * Math.PI / 180);
        var toXY = function (lat, lng) { return [(lng - c.lng) * 111320 * cosLat, (lat - c.lat) * 111320]; };
        var extent = fence.radius || 300;
        if (fence.polygon) fence.polygon.forEach(function (q) { var m = toXY(q.lat, q.lng); extent = Math.max(extent, Math.abs(m[0]), Math.abs(m[1])); });
        var s = Math.min(W, H) / 2 / (extent * 1.12);
        var px = function (lat, lng) { var m = toXY(lat, lng); return [W / 2 + m[0] * s, H / 2 - m[1] * s]; };

        // grid every 50 or 100 m
        var step = extent > 400 ? 100 : 50;
        ctx.strokeStyle = "#dde5ea";
        ctx.lineWidth = 1;
        for (var gx = -Math.ceil(W / 2 / s / step) * step; gx * s < W / 2; gx += step) {
            ctx.beginPath(); ctx.moveTo(W / 2 + gx * s, 0); ctx.lineTo(W / 2 + gx * s, H); ctx.stroke();
        }
        for (var gy = -Math.ceil(H / 2 / s / step) * step; gy * s < H / 2; gy += step) {
            ctx.beginPath(); ctx.moveTo(0, H / 2 + gy * s); ctx.lineTo(W, H / 2 + gy * s); ctx.stroke();
        }
        // fence
        ctx.strokeStyle = "#a32020"; ctx.setLineDash([6, 4]); ctx.lineWidth = 1.5;
        ctx.beginPath();
        if (fence.polygon) fence.polygon.forEach(function (q, i) { var p = px(q.lat, q.lng); if (i) ctx.lineTo(p[0], p[1]); else ctx.moveTo(p[0], p[1]); });
        else if (fence.radius) ctx.arc(W / 2, H / 2, fence.radius * s, 0, Math.PI * 2);
        ctx.closePath(); ctx.stroke(); ctx.setLineDash([]);
        // hub and tasks
        if (hub) {
            var h = px(hub.lat, hub.lng);
            ctx.fillStyle = "#133d5b"; ctx.fillRect(h[0] - 6, h[1] - 6, 12, 12);
            ctx.fillStyle = "#fff"; ctx.font = "bold 9px sans-serif"; ctx.textAlign = "center"; ctx.fillText("H", h[0], h[1] + 3);
        }
        ctx.font = "11px sans-serif"; ctx.textAlign = "left";
        tasks.forEach(function (t) {
            var p = px(t.lat, t.lng);
            var mine = t.id === d.taskId;
            ctx.fillStyle = mine ? "#e78404" : "#fb9d2399";
            ctx.beginPath(); ctx.arc(p[0], p[1], mine ? 6 : 4.5, 0, Math.PI * 2); ctx.fill();
            ctx.fillStyle = "#5a6b76"; ctx.fillText(t.id, p[0] + 7, p[1] + 4);
        });
        // planned route
        var cmd = d.command || {};
        if (cmd.type === "mission" && cmd.waypoints && pos.lat != null) {
            ctx.strokeStyle = "#e78404"; ctx.setLineDash([4, 4]); ctx.lineWidth = 1.5;
            ctx.beginPath();
            var a = px(pos.lat, pos.lng); ctx.moveTo(a[0], a[1]);
            cmd.waypoints.forEach(function (w) { var p = px(w.lat, w.lng); ctx.lineTo(p[0], p[1]); });
            ctx.stroke(); ctx.setLineDash([]);
        }
        // track
        var tr = d.track || [];
        if (tr.length > 1) {
            ctx.strokeStyle = "#3093c7"; ctx.lineWidth = 2;
            ctx.beginPath();
            tr.forEach(function (t, i) { var p = px(t[0], t[1]); if (i) ctx.lineTo(p[0], p[1]); else ctx.moveTo(p[0], p[1]); });
            ctx.stroke();
        }
        // drone
        if (pos.lat != null) {
            var q = px(pos.lat, pos.lng);
            var hd = (d.heading || 0) * Math.PI / 180;
            ctx.save(); ctx.translate(q[0], q[1]); ctx.rotate(hd);
            ctx.fillStyle = d.control === "pilot" ? "#e78404" : d.link === "ok" ? "#133d5b" : "#a32020";
            ctx.beginPath(); ctx.moveTo(0, -11); ctx.lineTo(7, 8); ctx.lineTo(0, 4); ctx.lineTo(-7, 8); ctx.closePath(); ctx.fill();
            ctx.restore();
        }
        // north arrow and scale
        ctx.fillStyle = "#5a6b76"; ctx.font = "bold 11px sans-serif"; ctx.textAlign = "center";
        ctx.fillText("N ↑", W - 18, 16);
        ctx.fillRect(10, H - 12, step * s, 2);
        ctx.textAlign = "left"; ctx.font = "10px sans-serif";
        ctx.fillText(step + " m", 10, H - 16);
    }

    // ---------------------------------------------------------------------------------------------------------
    // Camera

    var camera = {key: null, el: null, pc: null, hls: null};

    function mountCamera(feed) {
        var host = location.hostname;
        var src = feed && feed.src ? String(feed.src).split("${host}").join(host) : null;
        var key = src ? (feed.kind || "file") + "|" + src : null;
        if (key === camera.key) return;
        if (camera.pc) try { camera.pc.close(); } catch (e) { /* closed */ }
        if (camera.hls) camera.hls.destroy();
        if (camera.el) camera.el.remove();
        camera = {key: key, el: null, pc: null, hls: null};
        $("dr-nocam").hidden = !!src;
        $("dr-camlabel").textContent = src ? (feed.label || "Camera") + " · " + ({whep: "live (WebRTC)", hls: "live (HLS)", mjpeg: "live (MJPEG)"}[feed.kind] || "recorded") : "";
        if (!src) return;
        var box = $("dr-camera");
        if (feed.kind === "mjpeg") {
            var img = document.createElement("img");
            img.src = src; img.alt = "";
            box.insertBefore(img, box.firstChild);
            camera.el = img;
            return;
        }
        var v = document.createElement("video");
        v.muted = true; v.autoplay = true; v.playsInline = true; v.loop = true;
        box.insertBefore(v, box.firstChild);
        camera.el = v;
        if (feed.kind === "whep") connectWhep(v, src, key);
        else if (feed.kind === "hls" && !v.canPlayType("application/vnd.apple.mpegurl") && window.Hls && window.Hls.isSupported()) {
            camera.hls = new window.Hls({lowLatencyMode: true}); camera.hls.loadSource(src); camera.hls.attachMedia(v);
        } else v.src = src;
    }

    function connectWhep(video, src, key) {
        if (camera.key !== key) return;
        var pc = camera.pc = new RTCPeerConnection();
        pc.addTransceiver("video", {direction: "recvonly"});
        pc.addTransceiver("audio", {direction: "recvonly"});
        pc.ontrack = function (e) { if (e.streams && e.streams[0]) video.srcObject = e.streams[0]; };
        var retry = function () {
            if (camera.key !== key || camera.pc !== pc) return;
            try { pc.close(); } catch (e) { /* closed */ }
            setTimeout(function () { connectWhep(video, src, key); }, 2000);
        };
        pc.onconnectionstatechange = function () { if (pc.connectionState === "failed" || pc.connectionState === "disconnected") retry(); };
        pc.createOffer().then(function (o) { return pc.setLocalDescription(o); })
            .then(function () {
                return new Promise(function (res) {
                    if (pc.iceGatheringState === "complete") return res();
                    var t = setTimeout(res, 1500);
                    pc.addEventListener("icegatheringstatechange", function () { if (pc.iceGatheringState === "complete") { clearTimeout(t); res(); } });
                });
            })
            .then(function () { return fetch(src, {method: "POST", headers: {"Content-Type": "application/sdp"}, body: pc.localDescription.sdp}); })
            .then(function (r) { if (!r.ok) throw new Error("WHEP " + r.status); return r.text(); })
            .then(function (sdp) { return pc.setRemoteDescription({type: "answer", sdp: sdp}); })
            .catch(retry);
    }

    // ---------------------------------------------------------------------------------------------------------
    // Mode buttons

    document.querySelectorAll(".dr-modes button").forEach(function (b) {
        b.addEventListener("click", function () {
            var type = b.getAttribute("data-cmd");
            stopTeleopInput();
            postJson("/vehicles/" + encodeURIComponent(vehicleId) + "/command", {type: type})
                .then(function () { teleop.error = ""; setStatus("Hold a control to fly. The drone hovers when you let go.", ""); refreshDetail(); })
                .catch(function (e) { banner(e.message); });
        });
    });

    // ---------------------------------------------------------------------------------------------------------
    // Manual control (teleop)

    var teleop = {enabled: false, active: false, error: "", maxClimb: 2, maxYaw: 45, sentZero: true, inflight: false};
    var held = {keys: {}, buttons: {}};
    var KEYS = {
        KeyW: ["fwd", 1], ArrowUp: ["fwd", 1], KeyS: ["fwd", -1], ArrowDown: ["fwd", -1],
        KeyA: ["right", -1], ArrowLeft: ["right", -1], KeyD: ["right", 1], ArrowRight: ["right", 1],
        KeyQ: ["yaw", -1], KeyE: ["yaw", 1], KeyR: ["up", 1], PageUp: ["up", 1], KeyF: ["up", -1], PageDown: ["up", -1]
    };

    $("dr-speed").addEventListener("input", function () { $("dr-speed-val").textContent = Number(this.value).toFixed(1) + " m/s"; });

    document.addEventListener("keydown", function (e) {
        if (!teleop.enabled || !KEYS[e.code] || /INPUT|SELECT|TEXTAREA/.test(e.target.tagName) && e.target.type !== "range" && e.target.type !== "checkbox") return;
        e.preventDefault();
        held.keys[e.code] = true;
    });
    document.addEventListener("keyup", function (e) { delete held.keys[e.code]; });
    window.addEventListener("blur", stopTeleopInput);
    document.addEventListener("visibilitychange", function () { if (document.hidden) stopTeleopInput(); });

    document.querySelectorAll(".dr-pad button").forEach(function (b, i) {
        var on = function (e) { e.preventDefault(); if (!teleop.enabled) return; held.buttons[i] = [b.getAttribute("data-axis"), Number(b.getAttribute("data-dir"))]; b.classList.add("on"); try { b.setPointerCapture(e.pointerId); } catch (x) { /* ok */ } };
        var off = function () { delete held.buttons[i]; b.classList.remove("on"); };
        b.addEventListener("pointerdown", on);
        b.addEventListener("pointerup", off);
        b.addEventListener("pointercancel", off);
        b.addEventListener("lostpointercapture", off);
        // A long press on a touch screen would otherwise open the browser's own menu, which cancels the hold
        b.addEventListener("contextmenu", function (e) { e.preventDefault(); });
    });

    function stopTeleopInput() {
        held.keys = {};
        held.buttons = {};
        document.querySelectorAll(".dr-pad button.on").forEach(function (b) { b.classList.remove("on"); });
    }

    /** Wanted motion from keys, pad buttons and a gamepad, each axis in -1..1. */
    function inputs() {
        var a = {fwd: 0, right: 0, up: 0, yaw: 0};
        Object.keys(held.keys).forEach(function (k) { var m = KEYS[k]; if (m) a[m[0]] = m[1]; });
        Object.keys(held.buttons).forEach(function (k) { var m = held.buttons[k]; a[m[0]] = m[1]; });
        var pads = navigator.getGamepads ? navigator.getGamepads() : [];
        for (var i = 0; i < pads.length; i++) {
            var g = pads[i];
            if (!g || !g.connected || g.axes.length < 4) continue;
            var dz = function (v) { return Math.abs(v) < 0.15 ? 0 : v; };
            if (dz(g.axes[0]) || dz(g.axes[1]) || dz(g.axes[2]) || dz(g.axes[3])) {
                a.right = dz(g.axes[0]); a.fwd = -dz(g.axes[1]); a.yaw = dz(g.axes[2]); a.up = -dz(g.axes[3]);
            }
            break;
        }
        return a;
    }

    function velocity(a) {
        var speed = Number($("dr-speed").value);
        var mag = Math.hypot(a.fwd, a.right);
        var f = mag > 1 ? a.fwd / mag : a.fwd, r = mag > 1 ? a.right / mag : a.right;
        var vn, ve;
        if ($("dr-relative").checked && detail && detail.heading != null) {
            var h = detail.heading * Math.PI / 180;
            vn = speed * (f * Math.cos(h) - r * Math.sin(h));
            ve = speed * (f * Math.sin(h) + r * Math.cos(h));
        } else { vn = speed * f; ve = speed * r; }
        return {vn: round(vn, 2), ve: round(ve, 2), vu: round(a.up * Math.min(1.5, teleop.maxClimb), 2), yawRate: round(a.yaw * Math.min(30, teleop.maxYaw), 1)};
    }

    function round(v, d) { var k = Math.pow(10, d); return Math.round(v * k) / k; }

    function describeMotion() {
        var a = inputs(), parts = [];
        if (a.fwd) parts.push(a.fwd > 0 ? "forward" : "back");
        if (a.right) parts.push(a.right > 0 ? "right" : "left");
        if (a.up) parts.push(a.up > 0 ? "climbing" : "descending");
        if (a.yaw) parts.push(a.yaw > 0 ? "turning right" : "turning left");
        return parts.length ? "Flying " + parts.join(", ") + " at up to " + Number($("dr-speed").value).toFixed(1) + " m/s" : "Hovering.";
    }

    // About 7 updates a second while a control is held; one zero when released
    setInterval(function () {
        if (!teleop.enabled || !vehicleId) { teleop.active = false; return; }
        var v = velocity(inputs());
        var moving = v.vn || v.ve || v.vu || v.yawRate;
        teleop.active = !!moving;
        if (!moving && teleop.sentZero) return;
        if (teleop.inflight) return;
        teleop.inflight = true;
        teleop.sentZero = !moving;
        postJson("/vehicles/" + encodeURIComponent(vehicleId) + "/teleop", v)
            .then(function (r) { teleop.error = ""; if (r.note) setStatus(r.note + ".", "warn"); else setStatus(moving ? describeMotion() : "Hovering.", ""); })
            .catch(function (e) { teleop.error = e.message; setStatus(e.message, "bad"); stopTeleopInput(); })
            .then(function () { teleop.inflight = false; });
    }, 140);

    // ---------------------------------------------------------------------------------------------------------

    refreshList();
    refreshMission();
    refreshDetail();
    setInterval(refreshDetail, 250);
    setInterval(refreshList, 2000);
    setInterval(refreshMission, 3000);
})();

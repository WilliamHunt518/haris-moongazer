/*
 * Deployment mode (deploy.html): the window for flying for real. It is a frame round pages that already exist: the
 * mission map (sandbox.html?field=1, with the "Mission from here" panel of app/field.js), the Drones page, the fleet
 * monitor and the signal page. Each opens as a tab the first time it is chosen and then stays loaded, so the map isn't
 * rebuilt on every switch.
 *
 * The strip under the tabs lists every drone in the mission and always says whether it is REAL or SIMULATED
 * (GET /mission for all of them, GET /vehicles for the names and state of the real ones). Simulated drones are for
 * rehearsing: they fly at the mission's speed and height.
 */
(function () {
    "use strict";
    var TABS = [
        {id: "mission", label: "Mission", src: "sandbox.html?field=1&deploy=1"},
        {id: "drones", label: "Drones: set up and calibrate", src: "fleet.html"},
        {id: "monitor", label: "Monitor", src: "monitor.html"},
        {id: "signal", label: "Signal", src: "range.html"}
    ];
    var $ = function (id) { return document.getElementById(id); };
    var drawn = "";

    function el(tag, attrs) {
        var e = document.createElement(tag);
        Object.keys(attrs || {}).forEach(function (k) { if (attrs[k] != null && attrs[k] !== false) e.setAttribute(k, attrs[k] === true ? "" : attrs[k]); });
        [].slice.call(arguments, 2).forEach(function (c) { if (c != null && c !== false) e.append(c); });
        return e;
    }

    function show(id) {
        TABS.forEach(function (t) {
            var on = t.id === id, frame = $("dp-frame-" + t.id);
            if (on && !frame) {
                frame = el("iframe", {id: "dp-frame-" + t.id, src: t.src, title: t.label});
                frame.addEventListener("load", function () { links(frame); });
                $("dp-pages").appendChild(frame);
            }
            if (frame) frame.hidden = !on;
            $("dp-tab-" + t.id).setAttribute("aria-selected", on ? "true" : "false");
        });
        try { history.replaceState(null, "", "#" + id); } catch (e) { /* a file: page */ }
    }

    // The pages inside link to each other and back to the launch page. Here a link to another tab's page switches
    // tab, and any other link leaves with the whole window, so a page never ends up nested inside its own tab.
    function links(frame) {
        var doc;
        try { doc = frame.contentDocument; } catch (e) { return; }
        if (!doc) return;
        doc.addEventListener("click", function (ev) {
            var a = ev.target && ev.target.closest ? ev.target.closest("a[href]") : null;
            if (!a || a.target === "_blank" || a.hasAttribute("download") || ev.defaultPrevented) return;
            var url;
            try { url = new URL(a.href, doc.baseURI); } catch (e) { return; }
            if (url.origin !== location.origin || url.pathname === doc.location.pathname) return;
            var page = url.pathname.split("/").pop();
            var tab = TABS.filter(function (t) { return t.src.split("?")[0] === page; })[0];
            ev.preventDefault();
            if (tab) show(tab.id); else window.location = url.href;
        });
    }

    TABS.forEach(function (t) {
        var b = el("button", {type: "button", role: "tab", id: "dp-tab-" + t.id}, t.label);
        b.addEventListener("click", function () { show(t.id); });
        $("dp-tabs").appendChild(b);
    });

    function getJson(path) {
        return fetch(path).then(function (r) { return r.ok ? r.json() : null; }).catch(function () { return null; });
    }

    function post(path, headers) {
        return fetch(path, {method: "POST", headers: headers || {}, body: headers ? "{}" : null});
    }

    function strip(mission, vehicles) {
        var real = {};
        ((vehicles && vehicles.vehicles) || []).forEach(function (v) { real[v.id] = v; });
        var rows = ((mission && mission.drones) || []).map(function (d) {
            var v = real[d.id];
            var state = d.simulated ? (d.message ? "holding: its way is blocked" : d.working ? "on a task" : "waiting")
                : !v ? "" : v.link === "lost" ? "link lost" : v.battery && v.battery.low ? "its own landing" : v.control === "haris" ? "HARIS flying" : "you are flying";
            return {simulated: d.simulated, name: v && v.name && v.name !== d.id ? v.name + " (" + d.id + ")" : d.id, state: state, altitude: d.altitude, pack: v && v.battery && v.battery.low ? "low battery, HARIS has let go" : v && v.battery && v.battery.soon ? "battery nearly at its landing charge" : v && v.battery && v.battery.left != null ? "about " + v.battery.left + " s left" : null,
                flies: mission.limits && mission.limits.layerSpacing ? d.flyingHeight : null, lost: (!!v && v.link === "lost") || !!d.message || !!(v && v.battery && (v.battery.low || v.battery.soon || v.battery.fits === false)), why: d.message || null};
        });
        var key = JSON.stringify([rows, !!(mission && mission.hub), !!(mission && mission.active)]);
        if (key === drawn) return;
        drawn = key;
        $("dp-drones").replaceChildren.apply($("dp-drones"), rows.length ? rows.map(function (r) {
            return el("span", {class: "dp-drone" + (r.lost ? " lost" : ""), title: r.why},
                el("span", {class: r.simulated ? "dp-sim" : "dp-real"}, r.simulated ? "SIMULATED" : "REAL"),
                r.name + (r.state ? " · " + r.state : "") + " · " + Math.round(r.altitude) + " m" + (r.flies != null ? " (flies at " + r.flies + " m)" : "") + (r.pack ? " · " + r.pack : ""));
        }) : [el("span", {class: "dp-none"}, mission && mission.active ? "None yet. Drones can join once the fence is set." : "No mission yet.")]);
        // like a real drone, a simulated one joins only once the fence is in force
        $("dp-add").hidden = !(mission && mission.hub && mission.limits);
    }

    function refresh() {
        return Promise.all([getJson("mission"), getJson("vehicles")]).then(function (r) {
            if (r[0] && !r[0].active && !refresh.started) {
                // opened straight from a bookmark with nothing running: start an empty mission, once
                refresh.started = true;
                return post("mission/start", {"Content-Type": "application/json", "X-HARIS-Mission": "1"}).then(function () {
                    var f = $("dp-frame-mission");
                    if (f) f.contentWindow.location.reload();
                });
            }
            strip(r[0], r[1]);
        });
    }

    $("dp-add").addEventListener("click", function () {
        var b = this;
        b.disabled = true;
        post("mission/simulated", {"Content-Type": "application/json", "X-HARIS-Mission": "1"}).then(function (r) {
            return r.json().then(function (j) { $("dp-note").textContent = r.ok ? "" : (j && j.error) || "Couldn't add one."; });
        }).catch(function () { $("dp-note").textContent = "Couldn't add one."; })
            .then(function () { setTimeout(function () { b.disabled = false; }, 800); refresh(); });
    });

    var wanted = (location.hash || "").slice(1);
    refresh().then(function () {
        show(TABS.some(function (t) { return t.id === wanted; }) ? wanted : "mission");
    });
    setInterval(refresh, 1500);
})();

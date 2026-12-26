/*
 * Build a place (places.html): choose a point on the map, name it, and HARIS builds the 2 km square around it for
 * Eardstapa, the 3D companion: roads, buildings, water, hills and trees from open data, and a scenario to fly there.
 *
 * The building is done by the server (POST /places, which runs tools/world/make_place.py); this page asks for it and
 * shows how it is going (GET /places, once a second while a place is being built). docs/places.md has the rest.
 */
(function () {
    "use strict";
    var HALF = 1008, M = 111320;      // metres from the middle of a place to its edge (make_world.py's SIZE)
    var $ = function (id) { return document.getElementById(id); };
    var map, square, point = null, others = [], watching = null, shown = null, available = true, running = false;

    function across() { return +$("pl-across").value || 2; }

    function boxAround(p, km) {
        var half = HALF * (km || across()) / 2;
        var dlat = half / M, dlng = half / (M * Math.cos(p.lat * Math.PI / 180));
        return {north: p.lat + dlat, south: p.lat - dlat, east: p.lng + dlng, west: p.lng - dlng};
    }

    function goodName(name) { return /^[A-Za-z][A-Za-z0-9_-]{0,39}$/.test(name); }

    function ready() {
        $("pl-build").disabled = !(available && point && goodName($("pl-name").value.trim()) && !running);
    }

    function choose(p, move) {
        point = {lat: Math.round(p.lat * 1e6) / 1e6, lng: Math.round(p.lng * 1e6) / 1e6};
        $("pl-where").textContent = point.lat.toFixed(5) + ", " + point.lng.toFixed(5);
        if (map) {
            if (!square) {
                square = new google.maps.Rectangle({map: map, bounds: boxAround(point), draggable: true, strokeColor: "#e78404", strokeWeight: 3, fillColor: "#e78404", fillOpacity: 0.12});
                google.maps.event.addListener(square, "dragend", function () {
                    var c = square.getBounds().getCenter();
                    choose({lat: c.lat(), lng: c.lng()}, false);
                });
            }
            square.setBounds(boxAround(point));
            if (move) map.fitBounds(boxAround(point));
        }
        ready();
    }

    function setError(text) {
        $("pl-error").hidden = !text;
        $("pl-error").textContent = text || "";
    }

    // ----- Finding a point by name or by its numbers -----
    function find(ev) {
        ev.preventDefault();
        var q = $("pl-query").value.trim(), m = /^(-?\d+(?:\.\d+)?)\s*[,; ]\s*(-?\d+(?:\.\d+)?)$/.exec(q);
        if (!q) return;
        setError("");
        if (m) {
            if (Math.abs(+m[1]) > 80 || Math.abs(+m[2]) > 180) return setError("That point is off the map: latitude first, from -80 to 80, then longitude.");
            return choose({lat: +m[1], lng: +m[2]}, true);
        }
        fetch("https://nominatim.openstreetmap.org/search?format=jsonv2&limit=1&q=" + encodeURIComponent(q))
            .then(function (r) { return r.json(); })
            .then(function (found) {
                if (!found.length) return setError("Nothing found for “" + q + "”.");
                choose({lat: +found[0].lat, lng: +found[0].lon}, true);
                if (!$("pl-name").value.trim()) {
                    var name = String(found[0].name || q).normalize("NFD").replace(/[^A-Za-z0-9 _-]/g, "").trim().replace(/\s+/g, "-").replace(/^[^A-Za-z]+/, "").slice(0, 40);
                    if (goodName(name)) $("pl-name").value = name;
                    ready();
                }
            })
            .catch(function () { setError("The search didn't answer. Click the map, or type a latitude and longitude."); });
    }

    // ----- Building -----
    function build() {
        var name = $("pl-name").value.trim();
        setError("");
        $("pl-result").hidden = true;
        running = true;
        ready();
        progress({step: 0, steps: 4, text: "Starting"});
        fetch("/places", {method: "POST", headers: {"Content-Type": "application/json", "X-HARIS-Places": "1"}, body: JSON.stringify({name: name, lat: point.lat, lng: point.lng, across: across()})})
            .then(function (r) { return r.json().then(function (j) { if (!r.ok) throw new Error(j.error || "HARIS refused"); }); })
            .then(function () { watch(name); })
            .catch(function (e) { running = false; $("pl-progress").hidden = true; setError(e.message); ready(); });
    }

    function progress(b) {
        $("pl-progress").hidden = false;
        // Each step fills up to where the next one starts
        $("pl-fill").style.width = Math.round(100 * Math.min(1, (b.step + (b.state === "done" ? 0 : 0.5)) / (b.steps || 4))) + "%";
        $("pl-step").textContent = b.state === "done" ? "Built." : b.text + (b.step ? " (" + b.step + " of " + b.steps + ")" : "") + "…";
    }

    function watch(name) {
        clearInterval(watching);
        watching = setInterval(refresh, 1000);
        shown = null;
        refresh();
    }

    function refresh() {
        return fetch("/places").then(function (r) { return r.json().then(function (j) { if (!r.ok) throw new Error(j.error); return j; }); }).then(function (v) {
            available = v.available;
            $("pl-unavailable").hidden = available;
            $("pl-unavailable").textContent = v.why || "";
            list(v.places || []);
            var b = v.build;
            running = !!b && b.state === "running";
            if (b && b.state === "running") {
                progress(b);
                if (!watching) watching = setInterval(refresh, 1000);
            } else {
                clearInterval(watching);
                watching = null;
                if (b && b.state === "failed" && shown !== b) { $("pl-progress").hidden = true; setError("Building " + b.name + " failed. " + b.error); }
                if (b && b.state === "done") { progress(b); result(b.result); }
            }
            ready();
        }).catch(function (e) {
            available = false;
            $("pl-unavailable").hidden = false;
            $("pl-unavailable").textContent = (e && e.message) || "HARIS isn't answering.";
            ready();
        });
    }

    function facts(p) {
        var n = function (v) { return Math.round(v).toLocaleString("en-GB"); };
        var b = p.buildingHeights, measured = !b ? "" : b.survey ? " (" + n(b.survey) + " measured by the laser survey)" : b.noSurvey ? " (heights guessed: " + b.noSurvey + ")" : "";
        return (p.across > 2 ? p.across + " km across · " : "") + n(p.lowest) + " to " + n(p.highest) + " m above the sea · " + n(p.trees) + " trees · " + n(p.buildings) + " buildings" + measured + " · " + n(p.roads) + " roads and paths";
    }

    function result(p) {
        if (shown === p.name + p.trees + p.triangles) return;
        shown = p.name + p.trees + p.triangles;
        $("pl-result").hidden = false;
        $("pl-result-name").textContent = p.name + " is built";
        $("pl-picture").src = $("pl-picture-link").href = p.picture + "?" + Date.now();
        $("pl-facts").textContent = facts(p);
        $("pl-fly").hidden = !p.scenario;
        $("pl-fly").onclick = function () { fly(p.scenario, $("pl-fly")); };
    }

    function list(places) {
        $("pl-built").hidden = !places.length;
        var ul = $("pl-list");
        ul.textContent = "";
        others.forEach(function (r) { r.setMap(null); });
        others = [];
        places.forEach(function (p) {
            var li = document.createElement("li"), text = document.createElement("span"), small = document.createElement("small");
            text.textContent = p.name;
            small.textContent = facts(p) + (p.in3d ? "" : " · its 3D files are missing: build it again");
            text.appendChild(small);
            li.appendChild(text);
            var show = document.createElement("button");
            show.type = "button"; show.className = "pl-btn"; show.textContent = "Show";
            show.onclick = function () { $("pl-across").value = String(p.across || 2); choose(p.centre, true); $("pl-name").value = p.name; ready(); };
            li.appendChild(show);
            if (p.scenario) {
                var go = document.createElement("button");
                go.type = "button"; go.className = "pl-btn"; go.textContent = "Fly here";
                go.onclick = function () { fly(p.scenario, go); };
                li.appendChild(go);
            }
            ul.appendChild(li);
            if (map && p.centre) others.push(new google.maps.Rectangle({map: map, bounds: boxAround(p.centre, p.across || 2), clickable: false, strokeColor: "#133d5b", strokeWeight: 1.5, fillOpacity: 0}));
        });
    }

    // ----- Starting the place's scenario, as the launch page does (app/menu.js) -----
    function post(where, fields) {
        return fetch(where, {method: "POST", headers: {"Content-Type": "application/x-www-form-urlencoded"}, body: new URLSearchParams(fields || {}).toString()});
    }

    function fly(file, button) {
        var classic = false;
        try { classic = window.localStorage.getItem("mg-look") === "classic"; } catch (e) { /* storage blocked */ }
        button.disabled = true;
        post("/reset").catch(function () {})
            .then(function () { return post("/mode/timing", {speed: 1, tickRate: classic ? 5 : 10}).catch(function () {}); })
            .then(function () { return post("/mode/scenario", {"file-name": file}); })
            .then(function (r) {
                if (!r.ok) throw new Error();
                window.location = "sandbox.html";
            })
            .catch(function () { button.disabled = false; setError("Unable to load " + file + "."); });
    }

    // ----- Start -----
    if (window.google && google.maps && google.maps.Map) {
        map = new google.maps.Map($("pl-map"), {center: {lat: 50.9295, lng: -1.408}, zoom: 13, mapTypeId: "hybrid", streetViewControl: false, fullscreenControl: false, clickableIcons: false});
        google.maps.event.addListener(map, "click", function (e) { choose({lat: e.latLng.lat(), lng: e.latLng.lng()}, false); });
    } else {
        $("pl-map").textContent = "The map didn't load. Type a latitude and longitude, or a name, on the right.";
    }
    $("pl-find").addEventListener("submit", find);
    $("pl-name").addEventListener("input", ready);
    $("pl-across").addEventListener("change", function () {
        $("pl-how-long").textContent = (across() > 2 ? "A minute or two." : "About half a minute.") + " Needs the internet.";
        if (point) choose(point, true);
    });
    $("pl-build").addEventListener("click", build);
    refresh();
})();

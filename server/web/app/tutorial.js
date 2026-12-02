/*
 * A very short on-screen guide for first-time visitors, shown when the page is opened with ?tutorial=<name>
 * (a scenario's "page" key sets it, e.g. "sandbox.html?tutorial=scan-triage").
 * One line at a time at the bottom of the map. Each step waits for the visitor to do the thing, then moves on.
 * It never changes the mission. It only zooms the map once to the search areas.
 */
(function () {
    var name;
    try { name = new URLSearchParams(window.location.search).get("tutorial"); } catch (e) { return; }
    if (!name) return;

    // Hub of Demos/TryScanTriage.json; the two dashed search areas are placed around its two groups of finds
    var HUB = {lat: 50.928955, lng: -1.408822};
    var GUIDES = {
        "scan-triage": {
            areas: [
                {n: HUB.lat + 0.0038, s: HUB.lat + 0.0015, w: HUB.lng - 0.0041, e: HUB.lng - 0.0014},
                {n: HUB.lat + 0.0040, s: HUB.lat + 0.0015, w: HUB.lng + 0.0014, e: HUB.lng + 0.0042}
            ],
            steps: [
                {
                    text: 'Choose the box tool <span class="tut-key">&#9633;</span> on the right of the map, then drag a box over one of the dashed areas.',
                    mark: "#add_region_task_mode",
                    done: function (g) { return g.regions() >= 1; }
                },
                {
                    text: 'Draw a box over the other dashed area too if you like. Then press <b>Run Auto Allocation</b>.',
                    mark: "#run_auto_allocation",
                    done: function (g) { return g.count("tempAllocation") > 0 || g.count("allocation") > 0; }
                },
                {
                    text: 'The lines show which drone takes which area. Press <b>Confirm Allocation</b> to send them.',
                    mark: "#confirm_allocation",
                    done: function (g) { return g.count("allocation") > 0 && g.mode() !== 2; }
                },
                {
                    text: 'The drones are searching. Wait for them to find something.',
                    done: function (g) { return g.count("storedImages") > 0; }
                },
                {
                    text: 'A drone has sent back a scan. Click <b>View Scans</b>, then click the scan.',
                    mark: function (g) { return g.mode() === 3 ? "#button_panel" : "label[for=scanmode]"; },
                    done: function (g) { return g.mode() === 3 && !!g.openScan(); }
                },
                {
                    text: 'Is someone there? Press <b>No Casualty</b>, or give the casualty a priority. Ground vehicles go to the highest priority first.',
                    mark: "#review_panel",
                    done: function (g) { return g.classified() > g.classifiedAtStart; }
                },
                {
                    text: 'That\'s it. Keep reviewing scans as they come in, and draw new boxes in <b>Task Edit</b> to search more ground.',
                    last: true
                }
            ]
        }
    };
    var guide = GUIDES[name];
    if (!guide) return;

    var css = ""
        + "#tut-box{position:fixed;left:16px;bottom:28px;z-index:10000;max-width:440px;box-sizing:border-box;"
        + "padding:12px 34px 12px 14px;border-radius:8px;background:rgba(17,17,17,.92);color:#fff;"
        + "font:15px/1.45 Arial,Helvetica,sans-serif;box-shadow:0 2px 10px rgba(0,0,0,.35)}"
        + "#tut-box .tut-n{display:block;font-size:12px;opacity:.7;margin-bottom:2px}"
        + "#tut-box .tut-key{display:inline-block;min-width:16px;padding:0 3px;border:1px solid #fff;border-radius:3px;"
        + "text-align:center;line-height:16px}"
        + "#tut-box button{font:inherit;cursor:pointer}"
        + "#tut-x{position:absolute;top:6px;right:8px;background:none;border:0;color:#fff;opacity:.7;font-size:18px!important;line-height:1}"
        + "#tut-x:hover{opacity:1}"
        + "#tut-ok{display:block;margin-top:8px;padding:3px 12px}"
        + ".tut-mark{outline:3px solid #ffd400!important;outline-offset:2px;animation:tutPulse 1.2s ease-in-out infinite}"
        + "@keyframes tutPulse{50%{outline-color:rgba(255,212,0,.25)}}";

    var box, step = 0, marked = null, lines = [], g;

    function state() { return window.simulator && simulator.state; }
    g = {
        classifiedAtStart: 0,
        count: function (key) {
            var v = state() && state().get(key);
            return v ? Object.keys(v).length : 0;
        },
        mode: function () { return state() ? state().getEditMode() : 0; },
        regions: function () {
            var s = state();
            if (!s || !s.tasks) return 0;
            return s.tasks.filter(function (t) { return t.getType && t.getType() === s.tasks.TASK_REGION; }).length;
        },
        openScan: function () {
            return simulator.views && simulator.views.review && simulator.views.review.currentImageName;
        },
        classified: function () {
            return window.MapTargetController && MapTargetController.classifiedIds ? MapTargetController.classifiedIds.length : 0;
        }
    };

    function mark(sel) {
        var el = sel ? document.querySelector(sel) : null;
        if (el === marked) return;
        if (marked) marked.classList.remove("tut-mark");
        marked = el;
        if (el) el.classList.add("tut-mark");
    }

    function show() {
        var s = guide.steps[step];
        var total = guide.steps.length - 1;
        box.innerHTML = '<button id="tut-x" type="button" title="Hide the guide" aria-label="Hide the guide">&times;</button>'
            + (s.last ? "" : '<span class="tut-n">Step ' + (step + 1) + " of " + total + "</span>")
            + s.text
            + (s.last ? '<button id="tut-ok" type="button">Got it</button>' : "");
        box.querySelector("#tut-x").onclick = close;
        var ok = box.querySelector("#tut-ok");
        if (ok) ok.onclick = close;
        if (s.last) setTimeout(close, 20000);
    }

    function drawAreas() {
        var map = window.jQuery && jQuery("#map_canvas").gmap && jQuery("#map_canvas").gmap("get", "map");
        if (!map || !window.google || !google.maps || lines.length) return;
        var dash = {path: "M 0,-1 0,1", strokeOpacity: 1, strokeColor: "#ffd400", scale: 3};
        guide.areas.forEach(function (a) {
            lines.push(new google.maps.Polyline({
                map: map, clickable: false, strokeOpacity: 0, zIndex: 1,
                path: [{lat: a.n, lng: a.w}, {lat: a.n, lng: a.e}, {lat: a.s, lng: a.e}, {lat: a.s, lng: a.w}, {lat: a.n, lng: a.w}],
                icons: [{icon: dash, offset: "0", repeat: "14px"}]
            }));
        });
    }

    // Zoom in once so the base and both search areas fill the map
    function fitAreas() {
        var map = window.jQuery && jQuery("#map_canvas").gmap && jQuery("#map_canvas").gmap("get", "map");
        if (!map || !window.google || !google.maps) return;
        var b = new google.maps.LatLngBounds({lat: HUB.lat - 0.0003, lng: HUB.lng});
        guide.areas.forEach(function (a) { b.extend({lat: a.n, lng: a.w}); b.extend({lat: a.s, lng: a.e}); });
        map.fitBounds(b, 60);
    }

    function clearAreas() {
        lines.forEach(function (l) { l.setMap(null); });
        lines = [];
    }

    var timer;
    function close() {
        clearInterval(timer);
        mark(null);
        clearAreas();
        if (box && box.parentNode) box.parentNode.removeChild(box);
    }

    function tick() {
        var s = state();
        // Wait until the visitor has pressed Start Scenario
        if (!s || !s.isInProgress || !s.isInProgress()) return;
        if (!box) {
            var st = document.createElement("style");
            st.textContent = css;
            document.head.appendChild(st);
            box = document.createElement("div");
            box.id = "tut-box";
            box.setAttribute("role", "status");
            document.body.appendChild(box);
            g.classifiedAtStart = g.classified();
            show();
            fitAreas();
        }
        if (step < 4) drawAreas(); else clearAreas();
        var cur = guide.steps[step];
        if (cur.last) { mark(null); return; }
        // Skip ahead over any step the visitor has already done
        var moved = false;
        while (!guide.steps[step].last && guide.steps[step].done && guide.steps[step].done(g)) {
            step++;
            moved = true;
        }
        if (moved) show();
        var m = guide.steps[step].mark;
        mark(typeof m === "function" ? m(g) : m || null);
    }

    timer = setInterval(tick, 400);
})();

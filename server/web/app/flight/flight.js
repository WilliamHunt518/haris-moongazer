_.provide("App.Flight");

/*
 * Flying one simulated drone of the swarm by hand (docs/hand-flight.md), for scenarios with a "handFlight" block.
 *
 * Clicking a drone on the map offers "Fly UAV-n". The pilot's view covers the page: the drone's camera, and a small map
 * of the whole swarm. The mission carries on. "Hand back" (or Escape) returns to the map; clicking another drone on the
 * small map hands this one back and takes that one. The page posts the sticks to /flight/stick seven times a second:
 * when it stops, the drone hovers, and after 10 s it goes back to the swarm.
 *
 * The camera is the drone's live feed when there is one (a camera feed with this drone as its "agent"), such as the 3D
 * companion's. Otherwise App.SketchCamera draws a simple view.
 */
App.Flight = {
    KEYS: {
        KeyW: ["forward", 1], ArrowUp: ["forward", 1], KeyS: ["forward", -1], ArrowDown: ["forward", -1],
        KeyD: ["right", 1], ArrowRight: ["right", 1], KeyA: ["right", -1], ArrowLeft: ["right", -1],
        KeyE: ["turn", 1], KeyQ: ["turn", -1], KeyR: ["climb", 1], PageUp: ["climb", 1], KeyF: ["climb", -1], PageDown: ["climb", -1]
    },
    PADS: [
        {name: "Move", up: ["forward", 1], down: ["forward", -1], left: ["right", -1], right: ["right", 1], signs: "▲▼◀▶"},
        {name: "Turn, climb", up: ["climb", 1], down: ["climb", -1], left: ["turn", -1], right: ["turn", 1], signs: "⤒⤓⟲⟳"}
    ],
    SHAPES: {v: "Behind", line: "Beside", ahead: "Ahead"},
    SEND_MS: 140,
    MAP_METRES: 700,

    nextShape: function (shape) {
        var all = _.keys(this.SHAPES);
        return all[(_.indexOf(all, shape) + 1) % all.length];
    },

    limits: function (state) { return state.get("handFlight") || null; },

    /** The button for the drone that was clicked on the map; agent null takes it away. */
    offer: function (state, agent) {
        $("#mg-fly-offer").remove();
        if (!agent || !this.limits(state) || !this.canFly(agent)) return;
        var self = this;
        $("<button type='button' id='mg-fly-offer'></button>").text("Fly " + agent.getId()).appendTo("body")
            .on("click", function () { $(this).remove(); self.take(state, agent.getId()); });
    },
    canFly: function (agent) {
        return agent.isSimulated() && !agent.get("hub") && agent.get("type") !== "programmed" && !agent.isTimedOut();
    },

    take: function (state, id) {
        var self = this;
        return this.post("take", {id: id}).then(function (r) { self.open(state, id, r.token); }, function (why) { self.say(why); });
    },
    post: function (what, body) {
        return $.ajax({url: "/flight/" + what, type: "POST", contentType: "application/json", data: JSON.stringify(body), dataType: "json"})
            .then(null, function (xhr) {
                return $.Deferred().reject((xhr.responseJSON && xhr.responseJSON.error) || "No answer from HARIS", xhr.status);
            });
    },
    say: function (text) { spop({template: _.escape(text), style: "warning", autoclose: 6000}); },

    open: function (state, id, token) {
        this.close();
        var pilot = this.pilot = new App.Flight.Pilot(state, id, token, this.tilt);
        pilot.start();
    },
    close: function () {
        if (!this.pilot) return;
        this.tilt = this.pilot.tilt;
        this.pilot.stop();
        this.pilot = null;
    },
    giveBack: function () {
        var pilot = this.pilot, self = this;
        if (!pilot) return $.when();
        return this.post("give-back", {token: pilot.token}).then(function (r) {
            self.close();
            self.say(pilot.id + (r.task === "null" ? " is back with the swarm" : " is back with the swarm and carries on with its task"));
        }, function (why, status) {
            if (status === 410) self.close();
            self.say(why);
        });
    }
};

App.Flight.Pilot = function (state, id, token, tilt) {
    this.state = state;
    this.id = id;
    this.token = token;
    this.tilt = tilt === undefined ? 25 : tilt;
    this.held = {};
    this.server = null;       // the last answer, and when it came
    this.shown = null;        // what is drawn: glides between the answers
};

App.Flight.Pilot.prototype = {
    start: function () {
        var self = this, F = App.Flight;
        this.$el = $("<div class='mg-fly' role='dialog' aria-label='Flying by hand'></div>").html(
            "<canvas class='mg-fly-cam'></canvas><div class='mg-fly-feed'></div><div class='mg-fly-names'></div><div class='mg-fly-wingviews'></div>" +
            "<div class='mg-fly-top'><b></b><span class='mg-fly-source'></span><button type='button' class='mg-fly-back'>Hand back <kbd>Esc</kbd></button></div>" +
            "<div class='mg-fly-cross'></div>" +
            "<dl class='mg-fly-hud'><dt>Height</dt><dd data-v='height'></dd><dt>Speed</dt><dd data-v='speed'></dd><dt>Heading</dt><dd data-v='heading'></dd><dt>Battery</dt><dd data-v='battery'></dd></dl>" +
            "<div class='mg-fly-swarm'><h3>The rest of the swarm</h3><canvas class='mg-fly-map' title='Click another drone to fly that one instead'></canvas><p></p>" +
            "<div class='mg-fly-wing'><span>Wingmen</span><span class='mg-fly-count'></span><button type='button' class='mg-fly-shape'></button></div></div>" +
            "<div class='mg-fly-pads'></div>" +
            "<div class='mg-fly-help'>W A S D move · Q E turn · R F climb · T G tilt · I thermal · L light · C wingmen's cameras · 0 to 3 wingmen · V their places</div>");
        this.$el.find(".mg-fly-top b").text("You are flying " + this.id);
        this.$el.find(".mg-fly-back").on("click", function () { F.giveBack(); });
        this.wing = {count: 0, shape: "v"};
        _.times((F.limits(this.state).maxWingmen || 0) + 1, function (n) {
            $("<button type='button'></button>").text(n).on("click", function () { self.setWing(n, self.wing.shape); }).appendTo(self.$el.find(".mg-fly-count"));
        });
        this.$el.find(".mg-fly-shape").on("click", function () { self.setWing(self.wing.count, F.nextShape(self.wing.shape)); });
        this.showWing();
        this.buildPads();
        this.map = this.$el.find(".mg-fly-map")[0];
        this.$el.find(".mg-fly-map").on("click", function (e) { self.switchTo(e); });
        $("body").append(this.$el).addClass("mg-flying");

        // In the capture phase, so that the map and the scans window don't act on the same keys
        this.onKey = function (e) { self.key(e); };
        this.onBlur = function () { self.held = {}; };
        window.addEventListener("keydown", this.onKey, true);
        window.addEventListener("keyup", this.onKey, true);
        window.addEventListener("blur", this.onBlur);
        this.mountCamera();
        this.sender = setInterval(function () { self.send(); }, F.SEND_MS);
        this.send();
        var frame = function (t) { if (self.stopped) return; self.frame(t); self.raf = requestAnimationFrame(frame); };
        this.raf = requestAnimationFrame(frame);
    },
    stop: function () {
        this.stopped = true;
        clearInterval(this.sender);
        cancelAnimationFrame(this.raf);
        window.removeEventListener("keydown", this.onKey, true);
        window.removeEventListener("keyup", this.onKey, true);
        window.removeEventListener("blur", this.onBlur);
        if (this.feed && this.feed.renderer.unmount) this.feed.renderer.unmount(this.feed.handle);
        this.$el.remove();
        $("body").removeClass("mg-flying");
    },

    // ----- Camera -----
    centre: function () {
        var c = this.state.get("gameCentre");
        return {lat: c.latitude, lng: c.longitude};
    },
    mountCamera: function () {
        var self = this, source = this.$el.find(".mg-fly-source"), id = this.id;
        var feed = _.find(this.state.get("cameraFeeds") || [], function (f) { return f.agent === id && f.kind !== "file"; });
        if (feed) {
            var renderer = App.SensorViewer.renderers[feed.kind];
            this.feed = {renderer: renderer, handle: renderer.mount(this.$el.find(".mg-fly-feed")[0], feed, function () { })};
            source.text(feed.label || "Live camera");
            return;
        }
        source.text("Simple sketch, not a real camera");
        var file = this.state.get("terrainFile"), canvas = this.$el.find(".mg-fly-cam")[0];
        var get = function (url, otherwise) { return (url ? $.getJSON(url) : $.when(otherwise)).then(function (d) { return d; }, function () { return $.when(otherwise); }); };
        get(file, {features: []}).then(function (geo) {
            // The terrain file names the file with its heights and trees, if it has one (tools/world/make_world.py)
            var name = geo.haris && geo.haris.heights;
            get(name && file.replace(/[^\/]*$/, name), null).then(function (heights) {
                if (self.stopped) return;
                try { self.camera = new App.SketchCamera(canvas, self.centre(), geo.features, heights); }
                catch (e) { source.text(e.message); return; }
                if (heights) source.attr("title", heights.credits.join("\n")).append($("<small></small>").text(heights.credits.join(" · ")));
            });
        });
    },

    // ----- Sticks -----
    key: function (e) {
        if (e.ctrlKey || e.metaKey || e.altKey) return;
        var F = App.Flight, k = F.KEYS[e.code], down = e.type === "keydown";
        if (e.code === "Escape") { if (down && !e.repeat) App.Flight.giveBack(); }
        else if (e.code === "KeyI") { if (down && !e.repeat) this.thermal = !this.thermal; }      // only a 3D companion has a thermal camera
        else if (e.code === "KeyL") { if (down && !e.repeat) this.light = !this.light; }
        else if (e.code === "KeyC") { if (down && !e.repeat) this.wingViews = !this.wingViews; }  // likewise
        else if (e.code === "KeyT" || e.code === "KeyG") this.tilting = down ? (e.code === "KeyG" ? 1 : -1) : 0;
        else if (/^Digit[0-9]$/.test(e.code)) {
            if (down && !e.repeat && +e.code[5] <= F.limits(this.state).maxWingmen) this.setWing(+e.code[5], this.wing.shape);
        } else if (e.code === "KeyV") { if (down && !e.repeat) this.setWing(this.wing.count, F.nextShape(this.wing.shape)); }
        else if (k) { if (down) this.held[e.code] = k; else delete this.held[e.code]; }
        else return;
        e.preventDefault();
        e.stopPropagation();
    },
    setWing: function (count, shape) {
        var self = this;
        this.wing = {count: count, shape: shape};       // at once, so that the next key builds on it
        this.wingAsked = (this.wingAsked || 0) + 1;
        this.showWing();
        App.Flight.post("wingmen", {token: this.token, count: count, shape: shape}).always(function () { self.wingAsked--; }).then(function (r) {
            if (r.wingmen < count) App.Flight.say(r.wingmen ? "Only " + r.wingmen + " can join now" : "No drone can join now");
        }, function (why) { if (!self.stopped) App.Flight.say(why); });
    },
    showWing: function () {
        var wing = this.wing;
        this.$el.find(".mg-fly-count button").each(function (n) { $(this).toggleClass("is-on", n === wing.count).attr("aria-pressed", n === wing.count); });
        this.$el.find(".mg-fly-shape").text("Places: " + App.Flight.SHAPES[wing.shape].toLowerCase());
    },
    buildPads: function () {
        var self = this, box = this.$el.find(".mg-fly-pads");
        App.Flight.PADS.forEach(function (pad, n) {
            var el = $("<div class='mg-fly-pad'></div>").attr("aria-label", pad.name).appendTo(box);
            ["up", "down", "left", "right"].forEach(function (side, i) {
                var hold = "pad" + n + side, b = $("<button type='button'></button>").addClass(side).text(pad.signs[i]).appendTo(el)[0];
                b.addEventListener("pointerdown", function (e) { e.preventDefault(); b.setPointerCapture(e.pointerId); self.held[hold] = pad[side]; });
                ["pointerup", "pointercancel", "lostpointercapture"].forEach(function (off) { b.addEventListener(off, function () { delete self.held[hold]; }); });
                b.addEventListener("contextmenu", function (e) { e.preventDefault(); });
            });
        });
    },
    sticks: function () {
        var s = {forward: 0, right: 0, climb: 0, turn: 0};
        _.each(this.held, function (k) { s[k[0]] += k[1]; });
        var pad = _.find(navigator.getGamepads ? navigator.getGamepads() : [], function (g) { return g && g.connected; });
        if (pad) {
            var axis = function (i) { var v = pad.axes[i] || 0; return Math.abs(v) < 0.12 ? 0 : v; };
            s.turn += axis(0); s.climb -= axis(1); s.right += axis(2); s.forward -= axis(3);      // as on a drone's remote
        }
        return _.mapObject ? _.mapObject(s, clamp) : _.reduce(s, function (m, v, k) { m[k] = clamp(v); return m; }, {});
        function clamp(v) { return Math.max(-1, Math.min(1, v)); }
    },
    send: function () {
        var self = this;
        if (this.waiting && Date.now() - this.waiting < 1000) return;       // one at a time, so that none arrives late
        this.waiting = Date.now();
        App.Flight.post("stick", _.extend({token: this.token, tilt: this.tilt, thermal: !!this.thermal, light: !!this.light, wingViews: !!this.wingViews}, this.sticks())).then(function (r) {
            self.waiting = 0;
            self.companion(r.camera);
            self.wingCameras(self.wingViews && r.wingCameras || []);
            r.at = performance.now();
            self.server = r;
            self.$el.removeClass("is-lost");
            self.readings(r);
        }, function (why, status) {
            self.waiting = 0;
            if (self.stopped) return;
            if (status === 410) { App.Flight.close(); App.Flight.say(self.id + ": " + why); }
            else self.$el.addClass("is-lost");
        });
    },

    /** A 3D companion's view of this drone takes the sketch's place for as long as its frames keep coming. */
    companion: function (frame) {
        if (this.feed) return;
        var self = this, live = this.live || (this.live = {canvas: $("<canvas class='mg-fly-live'>").hide().appendTo(this.$el.find(".mg-fly-feed"))[0], image: new Image()});
        if (!!frame !== !!live.on) {
            live.on = !!frame;
            $(live.canvas).toggle(live.on);
            var source = this.$el.find(".mg-fly-source");
            if (live.on) { live.before = source.html(); source.text("Live from the 3D companion"); } else source.html(live.before);
        }
        if (frame && !live.loading) this.next();
    },
    /** Small pictures from the wingmen's cameras, a few times a second each. */
    wingCameras: function (ids) {
        var self = this, tiles = this.tiles || (this.tiles = {}), box = this.$el.find(".mg-fly-wingviews");
        _.each(tiles, function (t, id) { if (!_.contains(ids, id)) { t.$el.remove(); delete tiles[id]; } });
        ids.forEach(function (id) {
            var t = tiles[id] || (tiles[id] = {$el: $("<figure><canvas></canvas><figcaption></figcaption></figure>").appendTo(box)});
            t.$el.find("figcaption").text(id);
            if (t.loading) return;
            t.loading = true;
            fetch("companion/cameras/" + encodeURIComponent(id), {cache: "no-store"}).then(function (r) {
                if (!r.ok) throw new Error(r.status);
                return r.blob();
            }).then(function (b) { return createImageBitmap(b); }).then(function (image) {
                var c = t.$el.find("canvas")[0];
                if (c.width !== image.width) { c.width = image.width; c.height = image.height; }
                c.getContext("2d").drawImage(image, 0, 0);
                if (image.close) image.close();
                t.loading = false;
            }).catch(function () { t.loading = false; });
        });
    },
    /** Frames come faster than answers to the sticks: fetch the next as soon as one is shown. */
    next: function () {
        var self = this, live = this.live, view, seen;
        live.loading = true;
        fetch("companion/cameras/" + encodeURIComponent(this.id), {cache: "no-store"}).then(function (r) {
            if (!r.ok) throw new Error(r.status);
            // Where the companion drew this frame from: lat, lng, height, heading, tilt
            view = (r.headers.get("X-Companion-View") || "").split(",").map(Number);
            // And the other drones in it: id,lat,lng,height;...
            seen = {};
            (r.headers.get("X-Companion-Seen") || "").split(";").forEach(function (v) { v = v.split(","); if (v.length === 4) seen[decodeURIComponent(v[0].replace(/\+/g, " "))] = v.slice(1).map(Number); });
            return r.blob();
        }).then(function (b) { return createImageBitmap(b); }).then(function (image) {
            if (live.canvas.width !== image.width) { live.canvas.width = image.width; live.canvas.height = image.height; }
            live.canvas.getContext("2d").drawImage(image, 0, 0);
            if (image.close) image.close();
            live.seen = seen;
            live.view = view.length === 5 && view.every(isFinite) ? view : null;
            if (!self.stopped && live.on) self.next(); else live.loading = false;
        }).catch(function () { live.loading = false; });
    },

    // ----- What is shown -----
    readings: function (r) {
        var set = function (k, v) { this.$el.find("[data-v=" + k + "]").text(v); }.bind(this), s = r.swarm;
        if (!this.wingAsked) this.wing = {count: r.wingmen.length, shape: r.shape};
        this.wingIds = _.pluck(r.wingmen, "id");
        this.showWing();
        set("height", Math.round(r.height) + " m");
        set("speed", r.speed.toFixed(1) + " m/s");
        set("heading", ["N", "NE", "E", "SE", "S", "SW", "W", "NW"][Math.round(r.heading / 45) % 8] + " " + Math.round(r.heading) + "°");
        set("battery", Math.round(r.battery * 100) + "%");
        this.$el.find(".mg-fly-swarm p").text(s.busy + " working, " + s.idle + " waiting. " + (s.tasks === 0 ? "No tasks open."
            : s.tasks + (s.tasks === 1 ? " task open" : " tasks open") + (s.unattended ? ", " + s.unattended + " with no drone." : "."))
            + (s.scans ? " " + s.scans + (s.scans === 1 ? " scan" : " scans") + " to review." : ""));
    },
    frame: function (t) {
        var r = this.server, dt = Math.min(0.1, (t - (this.last || t)) / 1000);
        this.last = t;
        if (this.tilting) this.tilt = Math.max(0, Math.min(89, this.tilt + this.tilting * 40 * dt));
        if (!r) return;
        var m = App.SketchCamera.prototype.metres.call({centre: this.centre()}, r.lat, r.lng);
        // Answers come seven times a second: carry on at the last speed, and close the gap to where the drone really is
        var speed = this.state.get("simSpeed") || 1, age = Math.min(0.4, Math.max(0, (performance.now() - r.at) / 1000)) * speed;
        var want = {x: m[0] + r.east * age, y: m[1] + r.north * age, z: r.height, heading: r.heading}, s = this.shown || (this.shown = want);
        var k = 1 - Math.exp(-dt * 7), turn = ((want.heading - s.heading) % 360 + 540) % 360 - 180;
        s.x += r.east * speed * dt; s.y += r.north * speed * dt;
        s.x += (want.x - s.x) * k; s.y += (want.y - s.y) * k; s.z += (want.z - s.z) * k; s.heading += turn * k;
        var others = this.others(1 - Math.exp(-dt * 4));
        if (this.camera) {
            var eye = {x: s.x, y: s.y, z: s.z, heading: s.heading, tilt: this.tilt}, live = this.live && this.live.on && this.live.canvas, v = live && this.live.view;
            if (v) {        // the labels go where the picture was drawn from, which is a little behind the drone
                var at = App.SketchCamera.prototype.metres.call({centre: this.centre()}, v[0], v[1]);
                eye = {x: at[0], y: at[1], z: v[2], heading: v[3], tilt: v[4]};
            }
            // Under a live picture the sketch can't be seen, and drawing it would slow the picture down
            if (live) this.camera.look(eye, live.width / live.height); else this.camera.draw(eye, others);
            this.names(others);
        }
        this.drawMap(others);
    },
    /** The other drones and the places being searched, in metres. The drones glide by k (0 to 1) to where HARIS last had them. */
    others: function (k) {
        var self = this, before = this.lastOthers || {}, out = [], to = function (p) { return App.SketchCamera.prototype.metres.call({centre: self.centre()}, p.lat(), p.lng()); };
        this.state.agents.each(function (a) {
            if (a.getId() === self.id || a.get("hub")) return;
            var wing = _.contains(self.wingIds || [], a.getId()), p = to(a.getPosition()), ground = a.get("movement") === "GROUND" || a.get("movement") === "WATER" || a.get("type") === "programmed";
            out.push({id: a.getId(), x: p[0], y: p[1], z: ground ? 1 : Math.max(a.getAltitude(), a.getAltitude() === 3 ? 30 : 0), size: 3,
                wing: wing, colour: ground ? [0.95, 0.75, 0.2] : wing ? [0.5, 0.85, 0.3] : [0.98, 0.6, 0.15], heading: a.getHeading(), drone: !ground, canFly: App.Flight.canFly(a)});
        });
        out.forEach(function (o) {
            var b = before[o.id];
            if (b && Math.hypot(b.x - o.x, b.y - o.y) < 200) ["x", "y", "z"].forEach(function (c) { o[c] = b[c] + (o[c] - b[c]) * k; });
        });
        this.lastOthers = _.indexBy ? _.indexBy(out, "id") : _.object(_.pluck(out, "id"), out);
        this.state.tasks.each(function (t) {
            var p = to(t.getPosition());
            out.push({x: p[0], y: p[1], z: 2, size: 4, colour: [0.2, 0.55, 0.85], task: true});
        });
        return out;
    },
    names: function (others) {
        var self = this, seen = this.live && this.live.on && this.live.seen || {}, box = this.$el.find(".mg-fly-names"), camera = this.camera, html = "", wide = 1, high = 1;
        if (this.live && this.live.on) {        // it fills the page, so its sides or its top and bottom may be cut off
            var c = this.live.canvas, more = c.width / c.height / (c.clientWidth / Math.max(1, c.clientHeight));
            wide = Math.max(1, more);
            high = Math.max(1, 1 / more);
        }
        others.forEach(function (o) {
            var there = o.id && seen[o.id];     // where it is in the picture, if the companion says
            if (there) { var m = App.SketchCamera.prototype.metres.call({centre: self.centre()}, there[0], there[1]); o = _.extend({}, o, {x: m[0], y: m[1], z: there[2]}); }
            var p = o.id && camera.locate(o.x, o.y, o.z + 1.5);
            var x = p && 0.5 + (p.x - 0.5) * wide, y = p && 0.5 + (p.y - 0.5) * high;
            if (p && x >= 0 && x <= 1 && y >= 0 && y <= 1) html += "<span style='left:" + (x * 100).toFixed(2) + "%;top:" + (y * 100).toFixed(2) + "%'>" + _.escape(o.id) + (o.wing ? " · wingman" : "") + "</span>";
        });
        if (html !== this.lastNames) box.html(this.lastNames = html);
    },
    /** North up, with the flown drone in the middle. */
    drawMap: function (others) {
        var c = this.map, k = Math.min(window.devicePixelRatio || 1, 2), w = c.clientWidth, h = c.clientHeight, s = this.shown, g = c.getContext("2d");
        if (c.width !== Math.round(w * k)) { c.width = Math.round(w * k); c.height = Math.round(h * k); }
        g.setTransform(k, 0, 0, k, 0, 0);
        g.clearRect(0, 0, w, h);
        var scale = w / App.Flight.MAP_METRES;
        this.onMap = others.map(function (o) {
            var x = w / 2 + (o.x - s.x) * scale, y = h / 2 - (o.y - s.y) * scale, off = x < 8 || y < 8 || x > w - 8 || y > h - 8;
            return _.extend({px: Math.max(8, Math.min(w - 8, x)), py: Math.max(8, Math.min(h - 8, y)), off: off}, o);
        });
        // What the camera covers
        var half = App.SketchCamera.FIELD_OF_VIEW / 2 * Math.PI / 180, a = (s.heading - 90) * Math.PI / 180;
        g.fillStyle = "rgba(255,255,255,.14)";
        g.beginPath(); g.moveTo(w / 2, h / 2); g.arc(w / 2, h / 2, 55, a - half, a + half); g.fill();
        this.onMap.forEach(function (o) {
            g.globalAlpha = o.off ? 0.5 : 1;
            if (o.task) { g.fillStyle = "#3093c7"; g.fillRect(o.px - 3, o.py - 3, 6, 6); }
            else App.Flight.arrow(g, o.px, o.py, o.heading, o.wing ? "#8fe05a" : o.drone ? "#ffaf46" : "#d4dee1", 6);
        });
        g.globalAlpha = 1;
        App.Flight.arrow(g, w / 2, h / 2, s.heading, "#ffffff", 8);
    },
    switchTo: function (e) {
        var r = this.map.getBoundingClientRect(), x = e.clientX - r.left, y = e.clientY - r.top, F = App.Flight, state = this.state;
        var near = _.min(_.filter(this.onMap || [], function (o) { return o.canFly; }), function (o) { return Math.hypot(o.px - x, o.py - y); });
        if (!near || !near.id || Math.hypot(near.px - x, near.py - y) > 18) return;
        F.post("give-back", {token: this.token}).then(function () { return F.take(state, near.id); }, F.say);
    }
};

App.Flight.arrow = function (g, x, y, heading, colour, size) {
    g.save();
    g.translate(x, y);
    g.rotate(heading * Math.PI / 180);
    g.fillStyle = colour;
    g.beginPath(); g.moveTo(0, -size); g.lineTo(size * 0.7, size * 0.8); g.lineTo(0, size * 0.4); g.lineTo(-size * 0.7, size * 0.8); g.fill();
    g.restore();
};

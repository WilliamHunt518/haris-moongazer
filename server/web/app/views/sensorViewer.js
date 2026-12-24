_.provide("App.Views.SensorViewer");

/**
 * Sensor viewer: the Moongazer "View Scans" screen (modern look only; the classic look keeps the original
 * App.Views.Images + App.Views.Review exactly as they were).
 *
 * It is built as a general media viewer, not an image box:
 *   - Every scan is a MEDIA ITEM (shape below). Today the items come from the server's stored images; a video feed,
 *     a thermal frame or a telemetry stream can be pushed in as another item without touching the UI.
 *   - Media is drawn by a RENDERER chosen by item.kind ("image" and "video" ship here). Renderers draw into a
 *     "world" layer that the viewer zooms and pans, so overlays stay aligned at any zoom.
 *   - DETECTIONS (YOLO-style boxes) are drawn on their own canvas layer above the media. They come from
 *     item.detections or from any registered DETECTION SOURCE (one ships: a manifest file, see below).
 *   - The side column is a list of INFO PANELS (details, detections, ...). Add one with addInfoPanel.
 *
 * Media item:
 *   {
 *     id:          "T3",                  // target id (one item per target; newer scans become new versions)
 *     kind:        "image" | "video" | "whep" | "hls" | "mjpeg",
 *     source:      undefined (a target's scan) | "feed" (a camera feed, id "feed:<id>") | "snapshot" (a frame grabbed from a feed)
 *     src:         "images/....png",      // current version
 *     resolution:  "low" | "high",
 *     level:       -1 | 0..9,             // scouting blur level (-1 when not scouting)
 *     receivedAt:  123.4,                 // sim seconds when this browser first saw the current version
 *     position:    {lat, lng} | null,
 *     versions:    [{src, resolution, receivedAt}],   // oldest first
 *     status:      "new" | "requested" | "pending" | "reviewed",
 *     decision:    "Casualty" | "No casualty" | "Triage: high" | ... | null,
 *     detections:  null | [Detection],
 *     meta:        {}                     // free-form extra fields, listed in the Details panel
 *   }
 *
 * Detection (boxes are normalised to the image, so they do not depend on the resolution that was scanned):
 *   { label: "person", score: 0.91, box: [x, y, w, h] }   // x, y = top-left corner, all in 0..1
 *   simulated: true marks an illustrative box (shown with a note saying so), e.g. one carried over from another image
 *
 * Camera feeds: the scenario key "cameraFeeds" (or POST /feeds) lists video files and live streams; each becomes an item
 * listed above the scans. A video can carry a detection TRACK ({fps, frames: [{t, detections}]}) whose boxes follow the
 * video's clock. "Take snapshot" turns the shown frame into a scan to review; snapshots stay in this browser and
 * decisions on them are logged through POST /feeds/log. See docs/video-feeds.md.
 *
 * Built-in detection source: images/detections.json, if present (or detections.json in the image's top folder, e.g.
 * images/SARD/detections.json, for sets kept out of the repository), maps an image path (relative to images/) to a
 * list of detections, e.g. { "Water/Water1High.png": [{ "label": "person", "score": 0.88, "box": [.41,.52,.06,.11] }] }.
 * A YOLO run over the scenario images can write this file offline; no model runs in the browser.
 */
App.SensorViewer = {
    renderers: {},
    detectionSources: [],
    infoPanels: [],
    /** fn(item) -> Promise<[Detection]> | [Detection] | null. Results from every source are combined. */
    addDetectionSource: function (fn) { this.detectionSources.push(fn); },
    /** panel = {id, title, render: function (item, el, viewer) -> false to hide the panel for this item} */
    addInfoPanel: function (panel) { this.infoPanels.push(panel); },
    /** renderer = {mount: function (world, item, done(naturalW, naturalH)) -> handle, update?: fn(handle, item)} */
    addRenderer: function (kind, renderer) { this.renderers[kind] = renderer; }
};

// ---------------------------------------------------------------------------------------------------------------
// Renderers

App.SensorViewer.addRenderer("image", {
    mount: function (world, item, done) {
        var canvas = document.createElement("canvas");
        canvas.className = "sv-media";
        world.appendChild(canvas);
        var handle = {el: canvas, img: null};
        var img = new Image();
        img.onload = function () {
            handle.img = img;
            canvas.width = img.naturalWidth;
            canvas.height = img.naturalHeight;
            App.SensorViewer.renderers.image.update(handle, item);
            done(img.naturalWidth, img.naturalHeight);
        };
        img.onerror = function () { done(0, 0); };
        img.src = item.src;
        return handle;
    },
    update: function (handle, item) {
        if (!handle.img) return;
        var ctx = handle.el.getContext("2d");
        ctx.clearRect(0, 0, handle.el.width, handle.el.height);
        // Scouting: the demo's level images were the full image with ~2/3 px of blur per level at 1920 px wide
        ctx.filter = item.level > 0 ? "blur(" + (item.level * 0.67 * handle.img.naturalWidth / 1920).toFixed(2) + "px)" : "none";
        ctx.drawImage(handle.img, 0, 0);
        ctx.filter = "none";
    }
});

App.SensorViewer.addRenderer("video", {
    mount: function (world, item, done) {
        var video = App.SensorViewer.makeVideo();
        video.loop = item.loop !== false;
        video.addEventListener("loadedmetadata", function () { done(video.videoWidth, video.videoHeight); });
        video.addEventListener("error", function () { done(0, 0); });
        video.src = item.src;
        world.appendChild(video);
        return {el: video, media: video};
    }
});

// Live streams. The server only stores the URL; video goes straight from the relay (e.g. MediaMTX) to the browser.

/** WebRTC through WHEP (MediaMTX: http://host:8889/<path>/whep). Under a second of delay. Reconnects if the link drops. */
App.SensorViewer.addRenderer("whep", {
    mount: function (world, item, done) {
        var video = App.SensorViewer.makeVideo();
        world.appendChild(video);
        var handle = {el: video, media: video, live: true, pc: null, closed: false, reported: false};
        var report = function (w, h) { if (!handle.reported) { handle.reported = true; done(w, h); } };
        video.addEventListener("loadedmetadata", function () { report(video.videoWidth, video.videoHeight); });
        var connect = function () {
            if (handle.closed) return;
            var pc = handle.pc = new RTCPeerConnection();
            pc.addTransceiver("video", {direction: "recvonly"});
            pc.addTransceiver("audio", {direction: "recvonly"});
            pc.ontrack = function (e) { if (e.streams && e.streams[0] && video.srcObject !== e.streams[0]) video.srcObject = e.streams[0]; };
            var retry = function () {
                if (handle.closed || handle.pc !== pc) return;
                try { pc.close(); } catch (e) { /* already closed */ }
                setTimeout(connect, 2000);
            };
            pc.onconnectionstatechange = function () {
                if (pc.connectionState === "failed" || pc.connectionState === "disconnected") retry();
            };
            pc.createOffer().then(function (offer) { return pc.setLocalDescription(offer); })
                .then(function () { return App.SensorViewer.iceGathered(pc, 1500); })
                .then(function () {
                    return fetch(item.src, {method: "POST", headers: {"Content-Type": "application/sdp"}, body: pc.localDescription.sdp});
                })
                .then(function (r) { if (!r.ok) throw new Error("WHEP " + r.status); return r.text(); })
                .then(function (sdp) { return pc.setRemoteDescription({type: "answer", sdp: sdp}); })
                .catch(function () { if (!handle.reported) report(0, 0); retry(); });
        };
        connect();
        return handle;
    },
    unmount: function (handle) {
        handle.closed = true;
        if (handle.pc) try { handle.pc.close(); } catch (e) { /* already closed */ }
    }
});

/** HLS (MediaMTX: http://host:8888/<path>/index.m3u8). Plays where the browser supports HLS natively, or with hls.js if loaded. */
App.SensorViewer.addRenderer("hls", {
    mount: function (world, item, done) {
        var video = App.SensorViewer.makeVideo();
        world.appendChild(video);
        var handle = {el: video, media: video, live: true};
        video.addEventListener("loadedmetadata", function () { done(video.videoWidth, video.videoHeight); });
        video.addEventListener("error", function () { done(0, 0); });
        if (video.canPlayType("application/vnd.apple.mpegurl")) video.src = item.src;
        else if (window.Hls && window.Hls.isSupported()) {
            handle.hls = new window.Hls({lowLatencyMode: true});
            handle.hls.loadSource(item.src);
            handle.hls.attachMedia(video);
        } else setTimeout(function () { done(0, 0); }, 0);
        return handle;
    },
    unmount: function (handle) { if (handle.hls) handle.hls.destroy(); }
});

/** MJPEG over HTTP, e.g. ROS web_video_server (http://host:8080/stream?topic=/camera/image_raw). */
App.SensorViewer.addRenderer("mjpeg", {
    mount: function (world, item, done) {
        var img = document.createElement("img");
        img.className = "sv-media";
        img.alt = "";
        var reported = false;
        img.onload = function () { if (!reported) { reported = true; done(img.naturalWidth, img.naturalHeight); } };
        img.onerror = function () { if (!reported) { reported = true; done(0, 0); } };
        img.src = item.src;
        world.appendChild(img);
        return {el: img, media: img, live: true};
    },
    unmount: function (handle) { handle.el.src = ""; }   // closes the multipart connection
});

App.SensorViewer.makeVideo = function () {
    var video = document.createElement("video");
    video.className = "sv-media";
    video.muted = true; video.autoplay = true; video.playsInline = true; video.controls = false;
    return video;
};

/** Resolves once ICE gathering is complete, or after ms, whichever comes first (WHEP sends one offer with candidates). */
App.SensorViewer.iceGathered = function (pc, ms) {
    return new Promise(function (resolve) {
        if (pc.iceGatheringState === "complete") return resolve();
        var t = setTimeout(resolve, ms);
        pc.addEventListener("icegatheringstatechange", function () {
            if (pc.iceGatheringState === "complete") { clearTimeout(t); resolve(); }
        });
    });
};

/** Detections for video time t from a track {fps, frames: [{t, detections}]}: the latest frame at or before t, if recent. */
App.SensorViewer.trackAt = function (track, t) {
    var f = track.frames, lo = 0, hi = f.length - 1, best = -1;
    while (lo <= hi) {
        var mid = (lo + hi) >> 1;
        if (f[mid].t <= t + 1e-3) { best = mid; lo = mid + 1; } else hi = mid - 1;
    }
    if (best < 0) return {index: -1, detections: []};
    var hold = 1.5 / (track.fps || 5);
    return t - f[best].t <= hold ? {index: best, detections: f[best].detections || []} : {index: -1, detections: []};
};

/** Camera feeds from the server (state.cameraFeeds) as media items. "${host}" in a URL becomes this page's host name. */
App.SensorViewer.feedItem = function (f, old) {
    var host = window.location.hostname || "localhost";
    var sub = function (u) { return u ? String(u).split("${host}").join(host) : u; };
    var kind = {file: "video", whep: "whep", hls: "hls", mjpeg: "mjpeg"}[f.kind] || "video";
    var item = old || {versions: [], meta: {}, detections: null, level: -1, status: "live"};
    return _.extend(item, {
        id: "feed:" + f.id, feedId: f.id, source: "feed", kind: kind, src: sub(f.src), label: f.label || f.id,
        agent: f.agent || null, simulated: !!f.simulated, trackUrl: sub(f.detections) || null,
        live: kind !== "video", loop: f.loop, resolution: "video"
    });
};

// ---------------------------------------------------------------------------------------------------------------
// Built-in detection source: images/detections.json, then detections.json in the image's top folder under images/ for
// image sets kept out of the repository (such as images/SARD). Each is fetched once; absent file = no detections.

(function () {
    var manifests = {};
    function manifest(folder) {
        return manifests[folder] || (manifests[folder] =
            $.ajax({url: "images/" + folder + "detections.json", dataType: "json", cache: false})
                .then(function (m) { return m || {}; }, function () { return $.Deferred().resolve({}).promise(); }));
    }
    App.SensorViewer.addDetectionSource(function (item) {
        if (!/^images\//.test(item.src || "")) return null;
        var key = item.src.replace(/^images\//, ""), top = key.indexOf("/") > 0 ? key.slice(0, key.indexOf("/") + 1) : "";
        // A manifest's "_about" may carry "chip" (a short line shown on the image while boxes are on) and "note"
        // (shown under the Detections list); both are copied onto its detections
        function pick(m) {
            var list = m[key] || m[decodeURIComponent(key)] || null, about = m._about || {};
            // ...plus one entry without a box, so the credit and note show on an image where nothing was detected
            return list && (about.chip || about.note)
                ? list.map(function (d) { return _.extend({chip: about.chip, note: about.note}, d); })
                    .concat([{chip: about.chip, note: about.note}]) : list;
        }
        return manifest("").then(function (m) {
            return pick(m) || (top ? manifest(top).then(pick) : null);
        });
    });
})();

// ---------------------------------------------------------------------------------------------------------------
// Scans taken by the 3D companion (docs/companion.md): its boxes, and which drone took the picture from what height

App.SensorViewer.addDetectionSource(function (item) {
    if (!/^companion\/pictures\//.test(item.src || "")) return null;
    return $.ajax({url: item.src + "/about", dataType: "json"}).then(function (a) {
        // The entry without a box carries the note, so a picture where nothing was found says it is simulated too
        var say = {
            chip: "Simulated camera", note: "Simulated picture from " + a.by + ". No real drone took it.",
            facts: {"Taken by": a.agent, "Height": Math.round(a.height) + " m", "Taken at": "Mission time " + App.SensorViewer.fmtTime(a.time)}
        };
        return a.detections.map(function (d) { return _.extend({}, say, d); }).concat([say]);
    }, function () { return $.Deferred().resolve(null).promise(); });
});

// ---------------------------------------------------------------------------------------------------------------
// Built-in info panels

App.SensorViewer.addInfoPanel({
    id: "details", title: "Details",
    render: function (item, el, viewer) {
        var rows = [];
        if (item.source === "feed") {
            rows.push(["Camera", item.label]);
            if (item.agent) rows.push(["Drone", item.agent]);
            rows.push(["Feed", item.live ? {whep: "Live (WebRTC)", hls: "Live (HLS)", mjpeg: "Live (MJPEG)"}[item.kind] : "Recorded video"]);
            if (viewer.naturalW) rows.push(["Video size", viewer.naturalW + " × " + viewer.naturalH + " px"]);
            if (item.position) rows.push(["Drone position", item.position.lat.toFixed(5) + ", " + item.position.lng.toFixed(5)]);
            el.innerHTML = App.SensorViewer.dl(rows);
            return;
        }
        rows.push([item.source === "snapshot" ? "Snapshot" : "Target", item.id]);
        if (item.source !== "snapshot") rows.push(["Resolution", item.level >= 0
            ? (item.level === 0 ? "Full (scouting)" : "Level " + item.level + " of 9, sharpens as a drone closes in")
            : (item.resolution === "high" ? "High (uncompressed)" : "Low (compressed)")]);
        if (viewer.naturalW) rows.push(["Image size", viewer.naturalW + " × " + viewer.naturalH + " px"]);
        rows.push(["Received", item.receivedAt != null ? "Mission time " + App.SensorViewer.fmtTime(item.receivedAt) : "Before this page opened"]);
        if (item.position) rows.push(["Location", item.position.lat.toFixed(5) + ", " + item.position.lng.toFixed(5)]);
        rows.push(["Status", App.SensorViewer.statusText(item)]);
        _.each(_.extend({}, item.meta, viewer.detectionMeta && viewer.detectionMeta.facts), function (v, k) { rows.push([k, v]); });
        el.innerHTML = App.SensorViewer.dl(rows);
    }
});

App.SensorViewer.addInfoPanel({
    id: "detections", title: "Detections",
    render: function (item, el, viewer) {
        if (!viewer.detections || !viewer.detections.length) {
            if (!viewer.detectionMeta || !viewer.detectionMeta.note) return false;
            el.innerHTML = "<p>Nothing detected on this image.</p><div class='sv-note'>" + _.escape(viewer.detectionMeta.note) + "</div>";
            return;
        }
        el.innerHTML = "<ul class='sv-det-list'>" + viewer.detections.map(function (d, i) {
            return "<li><i style='background:" + App.SensorViewer.colourFor(d.label) + "'></i>" + _.escape(d.label) +
                (d.score != null ? "<span>" + Math.round(d.score * 100) + "%</span>" : "") + "</li>";
        }).join("") + "</ul><div class='sv-note'>" + ((item.source === "feed" || item.source === "snapshot") && item.simulated
            ? "Illustrative only. This feed is a simulated camera pass over a staged scan, and the boxes are a detector's " +
              "results on that scan, moved with the camera."
            : _.some(viewer.detections, function (d) { return d.simulated; })
            ? "Illustrative only. The scans are staged images, and this box is simulated: it was found on the full-resolution " +
              "image and drawn on this compressed one, as a drone's onboard detector might flag something."
            : viewer.detectionMeta && viewer.detectionMeta.note ? _.escape(viewer.detectionMeta.note)
            : "Boxes are suggestions from an automatic detector. Check them against the image.") + "</div>";
    }
});

// ---------------------------------------------------------------------------------------------------------------
// Helpers

App.SensorViewer.dl = function (rows) {
    return "<dl class='sv-dl'>" + rows.map(function (r) {
        return "<dt>" + _.escape(r[0]) + "</dt><dd>" + _.escape(String(r[1])) + "</dd>";
    }).join("") + "</dl>";
};

/** Promise of {detections: the boxes every source gives for this item, meta: its credit line and note, or null}. */
App.SensorViewer.detectionsFor = function (item) {
    var lists = [item.detections].concat(App.SensorViewer.detectionSources.map(function (fn) {
        try { return fn(item); } catch (e) { return null; }
    }));
    return $.when.apply($, lists).then(function () {
        var all = [];
        _.each(arguments, function (l) { if (_.isArray(l)) all = all.concat(l); });
        return {
            detections: all.filter(function (d) { return d && d.box && d.box.length === 4; }),
            meta: _.find(all, function (d) { return d && (d.chip || d.note); }) || null
        };
    });
};

/** The part of a W x H image to show for a detection: the box with room around it, in the shape of the view. */
App.SensorViewer.cropFor = function (det, W, H, aspect) {
    if (!det) return {x: 0, y: 0, w: W, h: H};
    var bw = det.box[2] * W, bh = det.box[3] * H, cx = (det.box[0] + det.box[2] / 2) * W, cy = (det.box[1] + det.box[3] / 2) * H;
    var w = Math.max(bw * 2.5, bh * 2.5 * aspect, W / 6), h = w / aspect;
    if (w > W) { w = W; h = w / aspect; }
    if (h > H) { h = H; w = h * aspect; }
    return {x: Math.max(0, Math.min(W - w, cx - w / 2)), y: Math.max(0, Math.min(H - h, cy - h / 2)), w: w, h: h};
};

App.SensorViewer.fmtTime = function (s) {
    s = Math.max(0, Math.floor(s || 0));
    var m = Math.floor(s / 60), r = s % 60;
    return m + ":" + (r < 10 ? "0" : "") + r;
};
App.SensorViewer.statusText = function (item) {
    switch (item.status) {
        case "reviewed": return item.decision ? "Reviewed: " + item.decision : "Reviewed";
        case "pending": return "High-res revisit scheduled";
        case "requested": return "High-res revisit requested";
        default: return "Not reviewed";
    }
};
App.SensorViewer.colourFor = function (label) {
    var palette = ["#ff8c1a", "#28c2ff", "#7ee07a", "#ff5fa2", "#ffd23f", "#b48cff"];
    var h = 0;
    String(label).split("").forEach(function (c) { h = (h * 31 + c.charCodeAt(0)) >>> 0; });
    return palette[h % palette.length];
};

// ---------------------------------------------------------------------------------------------------------------
// The view. It stands in for both views.review and views.images in the modern look, so MapImageController and
// MapController keep working unchanged (currentImageName, currentImageRef, displayImage, clearImage, reset, update,
// checkAndUpdateDeepButton).

App.Views.SensorViewer = Backbone.View.extend({
    initialize: function (options) {
        this.state = options.state;
        this.views = options.views;
        this.gallery = options.gallery;            // element in the side panel
        this.items = {};                           // id -> media item
        this.order = [];                           // ids, oldest first
        this.decisions = {};                       // id -> decision label made in this viewer
        this.feedIds = [];                         // camera feed item ids ("feed:<id>"), in the server's order
        this.snapshotCount = 0;
        this.currentImageName = "";
        this.currentImageRef = "";
        this.shownSrc = "";
        this.showBoxes = true;
        this.zoom = {s: 1, x: 0, y: 0, fit: true};
        this.buildDom();
        this.bindInput();

        var self = this;
        var refresh = _.debounce(function () { self.update(); }, 50);
        this.state.on("change:storedImages change:pendingIds change:deepScannedIds change:deepAllowed change:uiOptions change:cameraFeeds", refresh);
        this.state.targets.on("remove reset", refresh);
        this.state.on("change:storedImages change:pendingIds", function () { MapTargetController.refreshScanCard(); });
        this.state.targets.on("change:resolutionLevel", function (target) {
            var item = self.items[target.getId()];
            if (!item) return;
            item.level = target.get("resolutionLevel");
            if (item.id === self.currentImageName && self.handle && self.handle.renderer.update) {
                self.handle.renderer.update(self.handle, item);
                self.renderHeader(); self.renderInfo();
            }
            self.renderGallery();
        });
        $(window).on("resize", function () { if (self.isVisible()) self.fitIfNeeded(); self.layoutSide(); });
        this.update();
    },

    // ----- DOM -----
    buildDom: function () {
        this.$el.html(
            "<div class='sv-head'>" +
            "  <div class='sv-title'><span class='sv-id'>No scan selected</span><span class='sv-chips'></span></div>" +
            "  <div class='sv-nav'><button type='button' class='sv-btn sv-prev' title='Previous scan (←)'>‹</button>" +
            "    <span class='sv-pos'></span><button type='button' class='sv-btn sv-next' title='Next scan (→)'>›</button></div>" +
            "</div>" +
            "<div class='sv-actions'></div>" +
            "<div class='sv-body'>" +
            "  <div class='sv-stage' tabindex='0' aria-label='Scan image. Scroll to zoom, drag to pan.'>" +
            "    <div class='sv-world'><canvas class='sv-overlay'></canvas></div>" +
            "    <div class='sv-empty'></div>" +
            "    <div class='sv-versions' hidden></div>" +
            "    <div class='sv-tools'>" +
            "      <button type='button' class='sv-btn sv-zout' title='Zoom out (−)'>−</button>" +
            "      <button type='button' class='sv-btn sv-zin' title='Zoom in (+)'>+</button>" +
            "      <button type='button' class='sv-btn sv-fit' title='Fit to window (F)'>Fit</button>" +
            "      <button type='button' class='sv-btn sv-boxes' title='Show or hide detection boxes (B)' hidden>Boxes</button>" +
            "      <button type='button' class='sv-btn sv-full' title='Full screen'>⤢</button>" +
            "    </div>" +
            "    <div class='sv-loading' hidden>Loading…</div>" +
            "    <div class='sv-sim-note' hidden>Illustrative: simulated detection on a staged scan</div>" +
            "  </div>" +
            "</div>"
        );
        this.$stage = this.$(".sv-stage");
        this.world = this.$(".sv-world")[0];
        this.overlay = this.$(".sv-overlay")[0];
        // The open scan's details sit in the side panel, under the list of scans (the stage gets the full width)
        this.$info = $("<aside class='sv-info sv-info-side mg-modern-only'></aside>");
        if (this.gallery) $(this.gallery).after(this.$info); else this.$(".sv-body").append(this.$info.removeClass("sv-info-side"));
    },
    bindInput: function () {
        var self = this;
        this.$(".sv-prev").on("click", function () { self.step(-1); });
        this.$(".sv-next").on("click", function () { self.step(1); });
        this.$(".sv-zin").on("click", function () { self.zoomBy(1.25); });
        this.$(".sv-zout").on("click", function () { self.zoomBy(0.8); });
        this.$(".sv-fit").on("click", function () { self.fit(); });
        this.$(".sv-boxes").on("click", function () { self.showBoxes = !self.showBoxes; self.drawOverlay(); });
        this.$(".sv-full").on("click", function () {
            var el = self.el;
            if (document.fullscreenElement) document.exitFullscreen();
            else if (el.requestFullscreen) el.requestFullscreen();
        });
        document.addEventListener("fullscreenchange", function () { setTimeout(function () { self.fit(); }, 50); });

        var stage = this.$stage[0];
        stage.addEventListener("wheel", function (e) {
            if (!self.naturalW) return;
            e.preventDefault();
            var r = stage.getBoundingClientRect();
            self.zoomBy(e.deltaY < 0 ? 1.15 : 1 / 1.15, e.clientX - r.left, e.clientY - r.top);
        }, {passive: false});
        var drag = null;
        stage.addEventListener("pointerdown", function (e) {
            if (!self.naturalW || e.button !== 0 || $(e.target).closest(".sv-tools, .sv-versions").length) return;
            drag = {x: e.clientX, y: e.clientY, zx: self.zoom.x, zy: self.zoom.y};
            stage.setPointerCapture(e.pointerId);
            stage.classList.add("is-dragging");
        });
        stage.addEventListener("pointermove", function (e) {
            if (!drag) return;
            self.zoom.x = drag.zx + (e.clientX - drag.x);
            self.zoom.y = drag.zy + (e.clientY - drag.y);
            self.zoom.fit = false;
            self.applyZoom();
        });
        var end = function () { drag = null; stage.classList.remove("is-dragging"); };
        stage.addEventListener("pointerup", end);
        stage.addEventListener("pointercancel", end);
        stage.addEventListener("dblclick", function (e) {
            var r = stage.getBoundingClientRect();
            if (self.zoom.fit) self.zoomBy(2.5, e.clientX - r.left, e.clientY - r.top); else self.fit();
        });

        // Keys only while the scans screen is showing and no text field has focus
        $(document).on("keydown", function (e) {
            if (!self.isVisible() || $(e.target).is("input, textarea, select") || e.ctrlKey || e.metaKey || e.altKey) return;
            var k = e.key;
            if (k === "ArrowRight" || k === "ArrowDown") self.step(1);
            else if (k === "ArrowLeft" || k === "ArrowUp") self.step(-1);
            else if (k === "+" || k === "=") self.zoomBy(1.25);
            else if (k === "-") self.zoomBy(0.8);
            else if (k === "f" || k === "F") self.fit();
            else if (k === "1") self.setZoom(1);
            else if ((k === "s" || k === "S") && self.items[self.currentImageName] && self.items[self.currentImageName].source === "feed") self.snapshot();
            else if ((k === "b" || k === "B") && ((self.detections && self.detections.length) || self.track)) { self.showBoxes = !self.showBoxes; self.drawOverlay(); }
            else return;
            e.preventDefault();
        });
    },
    isVisible: function () { return this.$el.is(":visible"); },

    // ----- Model: derive the media items from the sim state -----
    update: function () {
        var self = this;
        var stored = this.state.getStoredImages() || {};
        var deepIds = this.state.getDeepScannedIds() || [];
        var pending = this.state.getPendingIds() || [];
        var now = this.state.getTime ? this.state.getTime() : null;
        var scouting = !!this.state.get("scouting");
        var seen = {};

        this.state.targets.each(function (target) {
            var id = target.getId();
            var src = stored[id];
            if (src === undefined) return;
            seen[id] = true;
            var res = deepIds.indexOf(id) >= 0 ? "high" : "low";
            var item = self.items[id];
            if (!item) {
                item = self.items[id] = {id: id, kind: "image", versions: [], meta: {}, detections: null};
                self.order.push(id);
            }
            var last = item.versions[item.versions.length - 1];
            if (!last || last.src !== src) {
                item.versions.push({src: src, resolution: res, receivedAt: self.initialised ? now : null});
                item.receivedAt = self.initialised ? now : null;
            }
            item.src = src;
            item.resolution = res;
            item.level = scouting && target.get("resolutionLevel") !== undefined ? target.get("resolutionLevel") : -1;
            var p = target.getPosition && target.getPosition();
            item.position = p ? {lat: p.lat(), lng: p.lng()} : null;
            var reviewed = MapTargetController.classifiedIds.indexOf(id) >= 0;
            item.decision = self.decisions[id] || null;
            if (reviewed) item.status = "reviewed";
            // once the sharper image is in, it can be decided, even if the server still lists the revisit as pending
            else if (pending.indexOf(id) >= 0 && res !== "high") item.status = "pending";
            else if (MapImageController.requestedIds.indexOf(id) >= 0 && res !== "high") item.status = "requested";
            else item.status = "new";
        });
        // Targets that left the sim drop their scans, except ones reviewed here (classifying removes the target).
        // Snapshots taken from camera feeds live only in this browser and are always kept.
        this.order = this.order.filter(function (id) {
            if (seen[id] || self.items[id].source === "snapshot") return true;
            if (self.decisions[id] || MapTargetController.classifiedIds.indexOf(id) >= 0) {
                self.items[id].status = "reviewed";
                self.items[id].decision = self.decisions[id] || null;
                return true;
            }
            delete self.items[id];
            return false;
        });
        this.order.forEach(function (id) {
            var it = self.items[id];
            if (it.source !== "snapshot") return;
            it.decision = self.decisions[id] || null;
            it.status = it.decision ? "reviewed" : "new";
        });
        this.updateFeeds();
        this.initialised = true;

        // Pending revisits whose image the server has dropped still get a card, so the operator sees them coming
        this.pendingOnly = pending.filter(function (id) { return !self.items[id]; });

        var cur = this.items[this.currentImageName];
        if (this.currentImageName && !cur) this.select(null);
        else if (cur && cur.src !== this.currentImageRef) this.select(cur.id);   // a sharper scan arrived for the open item
        else { this.renderHeader(); this.renderInfo(); this.renderActions(); }
        if (!this.currentImageName && this.isVisible()) this.autoSelect();
        this.renderGallery();
    },
    /** Camera feeds (state.cameraFeeds) become items "feed:<id>", listed above the scans; drone positions follow the sim. */
    updateFeeds: function () {
        var self = this, feeds = this.state.get("cameraFeeds") || [], ids = [];
        feeds.forEach(function (f) {
            var id = "feed:" + f.id, old = self.items[id];
            var item = self.items[id] = App.SensorViewer.feedItem(f, old);
            if (old && old.src !== item.src && id === self.currentImageName) self.currentImageRef = "";   // remount below
            var a = item.agent && self.state.agents && self.state.agents.get(item.agent);
            var p = a && a.getPosition && a.getPosition();
            item.position = p ? {lat: p.lat(), lng: p.lng()} : null;
            ids.push(id);
        });
        this.feedIds.forEach(function (id) { if (ids.indexOf(id) < 0) delete self.items[id]; });
        this.feedIds = ids;
    },
    checkAndUpdateDeepButton: function () { this.renderActions(); },
    reset: function () {
        this.items = {}; this.order = []; this.decisions = {}; this.feedIds = []; this.snapshotCount = 0; this.initialised = false;
        this.select(null);
        this.update();
    },
    /** Called by MapController.swapMode when the scans screen opens */
    onShow: function () {
        var self = this;
        this.update();
        if (!this.currentImageName) this.autoSelect();
        setTimeout(function () { self.fit(); self.$stage.focus(); self.layoutSide(); }, 0);
    },
    /** Opens the next scan to review. Never one already decided or waiting for a revisit: those only open on a click. */
    autoSelect: function () {
        var next = this.groups().todo[0];
        if (next) this.select(next);
    },
    /** Ids in the order the gallery shows them: to review (newest first), awaiting high-res, reviewed */
    groups: function () {
        var self = this, g = {todo: [], waiting: [], done: []};
        this.order.slice().reverse().forEach(function (id) {
            var s = self.items[id].status;
            (s === "reviewed" ? g.done : (s === "new" ? g.todo : g.waiting)).push(id);
        });
        return g;
    },
    queue: function () { var g = this.groups(); return g.todo.concat(g.waiting, g.done); },

    // ----- Selection -----
    select: function (id, src) {
        var item = id ? this.items[id] : null;
        this.currentImageName = item ? item.id : "";
        this.currentImageRef = item ? item.src : "";
        this.mountMedia(item, src || (item && item.src));
        this.renderHeader(); this.renderInfo(); this.renderActions(); this.renderGallery();
    },
    showVersion: function (src) {
        var item = this.items[this.currentImageName];
        if (item) this.mountMedia(item, src);
    },
    step: function (d) {
        var q = this.queue();
        if (!q.length) return;
        var i = q.indexOf(this.currentImageName);
        this.select(q[(i + d + q.length) % q.length]);
    },
    /** API kept for MapController.pushImage / images.js callers */
    displayImage: function (id, iRef, update) {
        if (this.items[id]) this.select(id, iRef);
    },
    /** MapImageController.referDeep calls this after asking for a revisit: move on to the next scan to review */
    clearImage: function () {
        var self = this;
        setTimeout(function () {
            self.update();
            var cur = self.currentImageName;
            var next = _.find(self.groups().todo, function (id) { return id !== cur; });
            self.select(next || null);
        }, 0);
    },

    // ----- Media -----
    mountMedia: function (item, src) {
        var self = this;
        if (this.handle) {
            if (this.handle.renderer && this.handle.renderer.unmount) this.handle.renderer.unmount(this.handle);
            if (this.handle.el) $(this.handle.el).remove();
        }
        this.handle = null;
        this.stopTrack();
        this.naturalW = this.naturalH = 0;
        this.detections = null;
        this.detectionMeta = null;
        this.shownSrc = src || "";
        this.drawOverlay();
        this.renderVersions();
        this.$(".sv-world").toggle(!!item);
        this.renderEmpty(item);
        if (!item) return;
        var shown = _.extend({}, item, {src: src});
        var renderer = App.SensorViewer.renderers[item.kind] || App.SensorViewer.renderers.image;
        var token = this.mountToken = {};
        this.$(".sv-loading").prop("hidden", false);
        var handle = renderer.mount(this.world, shown, function (w, h) {
            if (token !== self.mountToken) return;
            self.$(".sv-loading").prop("hidden", true);
            if (!w) {
                self.renderEmpty(item, item.source === "feed"
                    ? (item.live ? "This camera feed is not reachable. Check that the stream relay is running; it keeps trying." :
                        "This video could not be loaded.")
                    : "This scan could not be loaded.");
                return;
            }
            self.naturalW = w; self.naturalH = h;
            self.world.style.width = w + "px"; self.world.style.height = h + "px";
            // The overlay is drawn at up to 4x the image's pixels, so labels stay sharp on small low-res scans
            self.overlayK = Math.min(4, Math.max(1, 1920 / w));
            self.overlay.width = Math.round(w * self.overlayK); self.overlay.height = Math.round(h * self.overlayK);
            self.overlay.style.width = w + "px"; self.overlay.style.height = h + "px";
            self.fit();
            self.renderInfo();
            self.loadDetections(shown, token);
            if (item.trackUrl && handle.media && handle.media.tagName === "VIDEO") self.startTrack(item, token);
        });
        handle.renderer = renderer;
        this.handle = handle;
        this.world.insertBefore(handle.el, this.overlay);
    },
    /** Time-synced boxes for a video: a track file {fps, frames: [{t, detections}]} follows the video's clock. */
    startTrack: function (item, token) {
        var self = this;
        $.ajax({url: item.trackUrl, dataType: "json", cache: true}).then(function (track) {
            if (token !== self.mountToken || !track || !_.isArray(track.frames)) return;
            self.track = track;
            var last = null, lastCount = -1;
            var tick = function () {
                if (token !== self.mountToken || !self.handle) return;
                var r = App.SensorViewer.trackAt(track, self.handle.media.currentTime || 0);
                if (r.index !== last) {
                    last = r.index;
                    self.detections = r.detections.filter(function (d) { return d && d.box && d.box.length === 4; });
                    self.drawOverlay();
                    if (self.detections.length !== lastCount) { lastCount = self.detections.length; self.renderInfo(); }
                }
                self.trackRaf = requestAnimationFrame(tick);
            };
            tick();
        });
    },
    stopTrack: function () {
        if (this.trackRaf) cancelAnimationFrame(this.trackRaf);
        this.trackRaf = null;
        this.track = null;
    },
    loadDetections: function (item, token) {
        var self = this;
        App.SensorViewer.detectionsFor(item).then(function (r) {
            if (token !== self.mountToken) return;
            self.detections = r.detections;
            self.detectionMeta = r.meta;
            self.drawOverlay();
            self.renderInfo();
        });
    },
    drawOverlay: function () {
        var c = this.overlay, ctx = c.getContext("2d");
        ctx.clearRect(0, 0, c.width, c.height);
        var dets = this.detections || [];
        var item = this.items[this.currentImageName];
        this.$(".sv-boxes").prop("hidden", !dets.length && !this.track).toggleClass("is-on", this.showBoxes);
        var simFeed = item && item.simulated && (item.source === "feed" || item.source === "snapshot");
        // A credit line (manifest "chip") shows whether or not anything was detected; the simulated note needs boxes on
        var chip = this.detectionMeta && this.detectionMeta.chip;
        var simBox = this.showBoxes && _.some(dets, function (d) { return d.simulated; });
        this.$(".sv-sim-note").text(simFeed ? "Illustrative: simulated camera feed over a staged scan" :
            simBox ? "Illustrative: simulated detection on a staged scan" : chip || "")
            .prop("hidden", !simFeed && !simBox && !chip);
        if (!this.showBoxes || !dets.length) return;
        // Line and label sizes are fixed on screen, whatever the zoom; labels are kept inside the image
        var W = c.width, H = c.height, px = W / (this.naturalW || W) / (this.zoom.s || 1);
        var lw = 2 * px, fs = 13 * px, pad = fs * 0.35, lh = fs * 1.45;
        ctx.font = "600 " + fs + "px sans-serif";
        dets.forEach(function (d) {
            var col = App.SensorViewer.colourFor(d.label);
            var x = d.box[0] * W, y = d.box[1] * H, w = d.box[2] * W, h = d.box[3] * H;
            ctx.lineWidth = lw; ctx.strokeStyle = col;
            ctx.strokeRect(x, y, w, h);
            var text = d.label + (d.score != null ? " " + Math.round(d.score * 100) + "%" : "");
            var tw = ctx.measureText(text).width + pad * 2;
            var tx = Math.max(0, Math.min(x - lw / 2, W - tw));
            var ty = y - lh < 0 ? Math.min(y + h, H - lh) : y - lh;
            ctx.fillStyle = col; ctx.fillRect(tx, ty, tw, lh);
            ctx.fillStyle = "#0a1628"; ctx.fillText(text, tx + pad, ty + fs * 1.08);
        });
    },

    // ----- Zoom and pan (CSS transform on the world layer, so media and overlay move together) -----
    fitScale: function () {
        var w = this.$stage.width(), h = this.$stage.height();
        if (!this.naturalW || !w || !h) return 1;
        return Math.min(w / this.naturalW, h / this.naturalH);
    },
    fit: function () {
        if (!this.naturalW) return;
        var s = this.fitScale();
        this.zoom = {s: s, x: (this.$stage.width() - this.naturalW * s) / 2, y: (this.$stage.height() - this.naturalH * s) / 2, fit: true};
        this.applyZoom();
    },
    fitIfNeeded: function () { if (this.zoom.fit) this.fit(); else this.applyZoom(); },
    setZoom: function (s, cx, cy) {
        if (!this.naturalW) return;
        var min = Math.min(this.fitScale(), 1) * 0.5, max = Math.max(this.fitScale() * 12, 4);
        s = Math.max(min, Math.min(max, s));
        if (cx == null) { cx = this.$stage.width() / 2; cy = this.$stage.height() / 2; }
        var k = s / this.zoom.s;
        this.zoom.x = cx - (cx - this.zoom.x) * k;
        this.zoom.y = cy - (cy - this.zoom.y) * k;
        this.zoom.s = s;
        this.zoom.fit = false;
        this.applyZoom();
    },
    zoomBy: function (f, cx, cy) { this.setZoom(this.zoom.s * f, cx, cy); },
    applyZoom: function () {
        var z = this.zoom, W = this.$stage.width(), H = this.$stage.height();
        var w = this.naturalW * z.s, h = this.naturalH * z.s;
        // Keep the image on screen: centred when smaller than the stage, edges clamped when larger
        z.x = w <= W ? (W - w) / 2 : Math.min(0, Math.max(W - w, z.x));
        z.y = h <= H ? (H - h) / 2 : Math.min(0, Math.max(H - h, z.y));
        this.world.style.transform = "translate(" + z.x + "px," + z.y + "px) scale(" + z.s + ")";
        if (this.detections && this.detections.length && this.showBoxes) this.drawOverlay();
        this.$stage.toggleClass("is-zoomed", !z.fit);
    },

    // ----- Rendering -----
    chipsFor: function (item) {
        var c = [];
        if (item.source === "feed") {
            c.push(item.live ? ["live", "Live"] : ["rec", "Recorded"]);
            if (item.simulated) c.push(["low", "Simulated"]);
            return c.map(function (x) { return "<span class='sv-chip sv-chip-" + x[0] + "'>" + _.escape(x[1]) + "</span>"; }).join("");
        }
        if (item.source === "snapshot") c.push(["rec", "Snapshot"]);
        else if (item.level >= 0) c.push(["res", item.level === 0 ? "Full res" : "Level " + item.level]);
        else c.push([item.resolution === "high" ? "high" : "low", item.resolution === "high" ? "High res" : "Low res"]);
        if (item.status === "reviewed") c.push(["done", item.decision || "Reviewed"]);
        return c.map(function (x) { return "<span class='sv-chip sv-chip-" + x[0] + "'>" + _.escape(x[1]) + "</span>"; }).join("");
    },
    renderHeader: function () {
        var item = this.items[this.currentImageName];
        this.$(".sv-id").text(!item ? "No scan selected" : item.source === "feed" ? "Camera · " + item.label :
            item.source === "snapshot" ? "Snapshot · " + item.id : item.id);
        this.$(".sv-chips").html(item ? this.chipsFor(item) : "");
        var q = this.queue(), i = q.indexOf(this.currentImageName);
        this.$(".sv-pos").text(q.length ? (i >= 0 ? (i + 1) + " of " + q.length : q.length + (q.length === 1 ? " scan" : " scans")) : "");
        this.$(".sv-prev, .sv-next").prop("disabled", q.length < 2);
    },
    renderEmpty: function (item, msg) {
        var e = this.$(".sv-empty");
        if (item && !msg) { e.hide(); return; }
        var waiting = (this.state.getPendingIds() || []).length;
        e.html(msg ? _.escape(msg) :
            "<div class='sv-empty-icon'>◎</div><b>" + (this.order.length ? "Nothing left to review" : "No scans yet") + "</b>" +
            "<p>" + (this.order.length ? "New scans open here as they arrive. Earlier ones are in the list on the right." :
                "Drones take an image when they reach a possible casualty. It appears here and in the list on the right.") +
            (waiting ? "<br>" + waiting + " high-res revisit" + (waiting > 1 ? "s are" : " is") + " on the way." : "") + "</p>").show();
    },
    renderInfo: function () {
        var self = this, info = this.$info.empty();
        var item = this.items[this.currentImageName];
        if (!item) { this.layoutSide(); return; }
        // Closed until asked for: what the decision needs is on the image itself
        var box = $("<details class='sv-details'><summary>Details</summary></details>").prop("open", !!this.detailsOpen);
        box.on("toggle", function () { self.detailsOpen = this.open; self.layoutSide(); });
        info.append(box);
        App.SensorViewer.infoPanels.forEach(function (p) {
            var card = $("<section class='sv-card'><h4></h4><div class='sv-card-body'></div></section>");
            card.attr("data-panel", p.id).find("h4").text(p.title);
            if (p.render(item, card.find(".sv-card-body")[0], self) === false) return;
            box.append(card);
        });
        this.layoutSide();
    },
    /** Low / High switch on the image, once a revisit has brought a sharper one. */
    renderVersions: function () {
        var self = this, el = this.$(".sv-versions").empty();
        var item = this.items[this.currentImageName], versions = item && item.versions || [];
        el.prop("hidden", versions.length < 2);
        if (versions.length < 2) return;
        versions.forEach(function (v) {
            $("<button type='button' class='sv-btn'></button>").text(v.resolution === "high" ? "High res" : "Low res")
                .toggleClass("is-on", v.src === self.shownSrc).on("click", function () { self.showVersion(v.src); }).appendTo(el);
        });
    },
    renderActions: function () {
        var self = this, bar = this.$(".sv-actions").empty();
        var item = this.items[this.currentImageName];
        var opt = function (n) { return MapController.isToggleableUIOption(n); };
        if (!item) { bar.hide(); return; }
        bar.show();
        if (item.source === "feed") return this.renderFeedActions(bar, item);
        var reviewed = item.status === "reviewed";
        var waiting = item.status === "pending" || item.status === "requested";
        var add = function (label, cls, fn, opts) {
            opts = opts || {};
            var b = $("<button type='button' class='sv-act'></button>").addClass(cls).text(label);
            if (opts.title) b.attr("title", opts.title);
            if (opts.disabled) b.prop("disabled", true);
            b.on("click", fn);
            bar.append(b);
            return b;
        };
        if (reviewed || waiting) bar.append("<span class='sv-act-spacer'></span>");
        if (reviewed) {
            bar.append("<div class='sv-act-done'>" + _.escape(App.SensorViewer.statusText(item)) + "</div>");
            return;
        }
        if (waiting) {
            bar.append("<div class='sv-act-done sv-act-wait'>A drone is going back for a high-resolution image of " +
                _.escape(item.id) + ". You can decide when it arrives.</div>");
            return;
        }
        // Snapshots from a camera feed: the two decisions, right-aligned under the scan's title
        if (item.source === "snapshot") {
            bar.append("<span class='sv-act-spacer'></span>");
            add("Casualty present", "sv-act-yes", function () { self.decide("Casualty"); });
            add("No casualty", "sv-act-no", function () { self.decide("No casualty"); });
            return;
        }
        // The revisit, when the scenario allows it, sits on the left, apart from the decisions on the right
        if (this.state.getDeepAllowed() && (opt("scanButtons") || opt("triageButtons"))) {
            var high = item.resolution === "high";
            add(high ? "Already high resolution" : "Request high resolution scan", "sv-act-deep", function () {
                MapImageController.referDeep();
            }, {disabled: high, title: "Sends a drone back for an uncompressed image"});
        }
        bar.append("<span class='sv-act-spacer'></span>");
        if (opt("scanButtons")) add("Casualty present", "sv-act-yes", function () { self.decide("Casualty", function () { MapImageController.classify(true); }); });
        if (opt("triageButtons")) {
            add("Triage: high", "sv-act-hi", function () { self.decide("Triage: high", function () { MapImageController.classifyWithPrio(3); }); });
            add("Triage: medium", "sv-act-med", function () { self.decide("Triage: medium", function () { MapImageController.classifyWithPrio(2); }); });
            add("Triage: low", "sv-act-low", function () { self.decide("Triage: low", function () { MapImageController.classifyWithPrio(1); }); });
        }
        add("No casualty", "sv-act-no", function () { self.decide("No casualty", function () { MapImageController.classify(false); }); });
    },
    decide: function (label, post) {
        var id = this.currentImageName;
        if (!id) return;
        var item = this.items[id];
        if (item && item.source === "snapshot")
            this.logFeed({event: "decision", feed: item.feedId, snapshot: id, decision: label, videoTime: item.videoTime});
        else post();
        this.decisions[id] = label;
        this.update();
        this.select(_.find(this.groups().todo, function (x) { return x !== id; }) || null);
    },
    renderFeedActions: function (bar, item) {
        var self = this, media = this.handle && this.handle.media;
        bar.append("<span class='sv-act-spacer'></span>");
        if (!item.live && media && media.tagName === "VIDEO") {
            var pp = $("<button type='button' class='sv-act sv-act-play'></button>").text(media.paused ? "▶ Play" : "❚❚ Pause");
            pp.on("click", function () { if (media.paused) media.play(); else media.pause(); });
            media.onplay = media.onpause = function () { pp.text(media.paused ? "▶ Play" : "❚❚ Pause"); };
            bar.append(pp);
        }
        var snap = $("<button type='button' class='sv-act sv-act-deep'>Take snapshot</button>")
            .attr("title", "Saves this frame as a scan to review (S)");
        snap.on("click", function () { self.snapshot(); });
        bar.append(snap);
        if (this.snapMsg) bar.append($("<div class='sv-act-done sv-snap-msg'></div>").text(this.snapMsg));
    },
    /** Grabs the shown frame of the open feed as a new scan to review, with the boxes showing at that moment. */
    snapshot: function () {
        var self = this, item = this.items[this.currentImageName], h = this.handle;
        if (!item || item.source !== "feed" || !h || !h.media || !this.naturalW) return;
        var c = document.createElement("canvas");
        c.width = this.naturalW; c.height = this.naturalH;
        var url;
        try {
            c.getContext("2d").drawImage(h.media, 0, 0, c.width, c.height);
            url = c.toDataURL("image/jpeg", 0.9);
        } catch (e) {
            this.flashSnap("This feed comes from another server that does not allow frame capture.");
            return;
        }
        var id = "S" + (++this.snapshotCount);
        var now = this.state.getTime ? this.state.getTime() : null;
        var vt = h.media.currentTime != null && !item.live ? Math.round(h.media.currentTime * 10) / 10 : null;
        var meta = {"Camera": item.label};
        if (item.agent) meta["Drone"] = item.agent;
        if (vt != null) meta["Video time"] = vt.toFixed(1) + " s";
        this.items[id] = {
            id: id, kind: "image", source: "snapshot", feedId: item.feedId, simulated: item.simulated, src: url,
            versions: [{src: url, resolution: "video", receivedAt: now}], resolution: "video", level: -1, receivedAt: now,
            position: item.position, status: "new", decision: null, videoTime: vt, meta: meta,
            detections: (this.detections || []).map(function (d) { return _.extend({}, d, item.simulated ? {simulated: true} : {}); })
        };
        this.order.push(id);
        this.logFeed({event: "snapshot", feed: item.feedId, snapshot: id, videoTime: vt});
        this.flashSnap("Saved as " + id + " in To review.");
        this.renderHeader();
        this.renderGallery();
    },
    flashSnap: function (msg) {
        var self = this;
        this.snapMsg = msg;
        this.renderActions();
        clearTimeout(this.snapTimer);
        this.snapTimer = setTimeout(function () { self.snapMsg = null; self.renderActions(); }, 3000);
    },
    logFeed: function (body) {
        $.ajax({url: "/feeds/log", type: "POST", contentType: "application/json", data: JSON.stringify(body)});
    },
    /** Sizes the list of scans so it and the open scan's details fit the side panel without the page scrolling. */
    layoutSide: function () {
        var list = $(this.gallery).find(".sv-g-list");
        if (!list.length || !this.$info || !this.$info.is(":visible")) return this.updateMore();
        var top = list[0].getBoundingClientRect().top;
        // leave room for the "N more" button under the list and a small margin
        var room = window.innerHeight - top - this.$info.outerHeight(true) - 60;
        list.css("max-height", Math.max(140, room) + "px");
        this.updateMore();
    },
    /** Shows "▾ N more" under the list while some scans are below its visible part. */
    updateMore: function () {
        var el = $(this.gallery), list = el.find(".sv-g-list"), more = el.find(".sv-g-more");
        if (!list.length) return;
        var bottom = list[0].getBoundingClientRect().bottom, n = 0;
        list.find(".sv-g-item").each(function () { if (!$(this).closest("details:not([open])").length && this.getBoundingClientRect().top + 20 > bottom) n++; });
        more.prop("hidden", !n).text("▾ " + n + " more");
    },
    renderGallery: function () {
        var self = this, g = this.groups(), el = $(this.gallery);
        if (!el.length) return;
        var section = function (title, ids, extra) {
            if (!ids.length && !(extra && extra.length)) return "";
            return "<div class='sv-g-sec'>" +
                (title ? "<h4>" + title + " <span>" + (ids.length + (extra ? extra.length : 0)) + "</span></h4>" : "") +
                ids.map(function (id) {
                    var it = self.items[id];
                    var blur = it.level > 0 ? " style='filter: blur(" + (it.level * 0.35).toFixed(1) + "px)'" : "";
                    return "<button type='button' class='sv-g-item" + (id === self.currentImageName ? " is-active" : "") +
                        " sv-g-" + it.status + "' data-id='" + _.escape(id) + "'>" +
                        "<span class='sv-g-thumb'><img alt='' loading='lazy' src='" + _.escape(it.src) + "'" + blur + "></span>" +
                        "<span class='sv-g-text'><b>" + _.escape(id) + "</b><span class='sv-g-chips'>" + self.chipsFor(it) + "</span>" +
                        "</span></button>";
                }).join("") +
                (extra || []).map(function (id) {
                    return "<div class='sv-g-item sv-g-ghost'><span class='sv-g-thumb sv-g-spin'></span><span class='sv-g-text'><b>" +
                        _.escape(id) + "</b><small>High-res image on the way</small></span></div>";
                }).join("") + "</div>";
        };
        var feeds = this.feedIds.length ? "<div class='sv-g-sec sv-g-feeds'><h4>Camera feeds <span>" + this.feedIds.length + "</span></h4>" +
            this.feedIds.map(function (id) {
                var it = self.items[id];
                return "<button type='button' class='sv-g-item sv-g-feed" + (it.live ? " sv-g-live" : "") + (id === self.currentImageName ? " is-active" : "") +
                    "' data-id='" + _.escape(id) + "'><span class='sv-g-thumb sv-g-cam'><i>" + (it.live ? "● LIVE" : "▶ VIDEO") + "</i></span>" +
                    "<span class='sv-g-text'><b>" + _.escape(it.label) + "</b><span class='sv-g-chips'>" + self.chipsFor(it) + "</span>" +
                    (it.agent ? "<small>" + _.escape(it.agent) + "</small>" : "") + "</span></button>";
            }).join("") + "</div>" : "";
        var html = feeds + section("To review", g.todo) + section("Awaiting high-res", g.waiting, this.pendingOnly) + (g.done.length
            ? "<details class='sv-g-done'" + (this.doneOpen ? " open" : "") + "><summary>Reviewed (" + g.done.length + ")</summary>" +
              section("", g.done) + "</details>" : "");
        var list = el.find(".sv-g-list"), top = list.length ? list.scrollTop() : 0;
        el.html("<div class='sv-g-list'>" +
            (html || "<div class='sv-g-empty'>No scans yet. They appear here as drones reach possible casualties.</div>") +
            "</div><button type='button' class='sv-g-more' hidden></button>");
        el.find("button.sv-g-item").on("click", function () { self.select($(this).attr("data-id")); });
        list = el.find(".sv-g-list").scrollTop(top);
        el.find(".sv-g-done").on("toggle", function () { self.doneOpen = this.open; self.updateMore(); });
        list.on("scroll", function () { self.updateMore(); });
        el.find(".sv-g-more").on("click", function () {
            list.animate({scrollTop: list.scrollTop() + list.innerHeight() * 0.8}, 250);
        });
        this.layoutSide();
    }
});

/**
 * Live pictures from the 3D companion, for any page that shows them (the flying view, the camera wall, the hub screen).
 *
 * A page says which cameras it wants; one request at a time then brings the new frames of all of them
 * (GET /companion/frames), so that however many pictures a page shows it holds one connection, and the browser's few
 * connections to HARIS stay free for the controls. With each frame comes what is known of the feed, for the diagnostics.
 *
 *   var feeds = HarisFeeds();
 *   feeds.want("UAV-2", function (image, about) { ... draw image; about.shown is pictures a second on this page ... });
 *   feeds.drop("UAV-2");  feeds.stop();
 *   HarisFeeds.say(about) -> "19 pictures a second · 140 ms old · 310 kbit/s"
 */
(function () {
    "use strict";
    window.HarisFeeds = function (base) {
        var wanted = {}, busy = false, stopped = false;
        base = base || "";

        function loop() {
            var ids = Object.keys(wanted);
            if (stopped || !ids.length || document.hidden) { busy = false; return; }
            busy = true;
            var asked = performance.now();
            fetch(base + "companion/frames?have=" + ids.map(function (id) { return encodeURIComponent(id + ":" + wanted[id].seq); }).join(","), {cache: "no-store"})
                .then(function (r) { return r.ok ? r.arrayBuffer() : Promise.reject(r.status); })
                .then(function (buffer) {
                    var view = new DataView(buffer), at = 0, shown = [], took = performance.now() - asked;
                    while (at + 4 <= buffer.byteLength) {
                        var n = view.getUint32(at), about = JSON.parse(new TextDecoder().decode(new Uint8Array(buffer, at + 4, n)));
                        at += 4 + n;
                        shown.push(show(about, new Blob([new Uint8Array(buffer, at, about.bytes)], {type: about.type}), took));
                        at += about.bytes;
                    }
                    return Promise.all(shown);
                })
                .then(loop, function () { setTimeout(loop, 500); });
        }

        function show(about, blob, took) {
            var w = wanted[about.id];
            if (!w) return null;
            w.seq = about.seq;
            return createImageBitmap(blob).then(function (image) {
                var now = performance.now();
                w.times.push(now);
                while (w.times.length > 1 && now - w.times[0] > 2000) w.times.shift();
                about.shown = w.times.length > 1 ? (w.times.length - 1) * 1000 / (now - w.times[0]) : 0;
                // Older by the time it is on the screen: a frame that was waiting had no journey to speak of
                about.old = about.age + Math.min(took, 100);
                if (wanted[about.id] === w) w.draw(image, about);
                if (image.close) image.close();
            }, function () { /* a broken picture: the next one replaces it */ });
        }

        document.addEventListener("visibilitychange", function () { if (!document.hidden && !busy) loop(); });
        return {
            want: function (id, draw) {
                if (wanted[id]) wanted[id].draw = draw; else wanted[id] = {seq: 0, draw: draw, times: []};
                if (!busy) loop();
            },
            drop: function (id) { delete wanted[id]; },
            wants: function (id) { return !!wanted[id]; },
            ids: function () { return Object.keys(wanted); },
            stop: function () { stopped = true; wanted = {}; }
        };
    };

    /** One line about a feed, for a page's diagnostics. */
    window.HarisFeeds.say = function (a) {
        if (!a) return "";
        var parts = [a.shown.toFixed(a.shown < 10 ? 1 : 0) + " pictures a second", Math.round(a.old) + " ms old"];
        if (a.kbps !== undefined) parts.push(a.kbps >= 1000 ? (a.kbps / 1000).toFixed(1) + " Mbit/s" : a.kbps + " kbit/s");
        if (a.lost) parts.push(a.lost + " lost");
        if (a.quality !== undefined) parts.push("link " + Math.round(a.quality * 100) + "%");
        return parts.join(" · ");
    };
})();

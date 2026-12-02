// No Google Maps key: draw every map on a plain grid instead of Google's watermarked "for development purposes only"
// tiles, the same fallback the HARIS Studio pages use. With a key this script does nothing.
// Include it straight after the Maps API script tag, after setting window.HARIS_MAPS_KEY = "%HARIS_MAPS_KEY%".
(function () {
    var key = window.HARIS_MAPS_KEY;
    if (key && key.indexOf("%") !== 0) return;
    function install() {
        var g = window.google;
        if (!g || !g.maps || !g.maps.Map || g.maps.Map.__mgPlain) return !!(g && g.maps && g.maps.Map && g.maps.Map.__mgPlain);
        function Plain() { this.tileSize = new g.maps.Size(256, 256); }
        Plain.prototype.maxZoom = 22;
        Plain.prototype.minZoom = 0;
        Plain.prototype.name = "Plain";
        Plain.prototype.getTile = function (c, z, doc) {
            var cv = doc.createElement("canvas"); cv.width = 256; cv.height = 256;
            var x = cv.getContext("2d");
            x.fillStyle = "#e6ecf0"; x.fillRect(0, 0, 256, 256);
            x.strokeStyle = "rgba(19,61,91,0.06)"; x.lineWidth = 1;
            for (var i = 32; i < 256; i += 32) {
                x.beginPath(); x.moveTo(i + .5, 0); x.lineTo(i + .5, 256); x.stroke();
                x.beginPath(); x.moveTo(0, i + .5); x.lineTo(256, i + .5); x.stroke();
            }
            x.strokeStyle = "rgba(19,61,91,0.13)";
            x.beginPath(); x.moveTo(.5, 0); x.lineTo(.5, 256); x.moveTo(0, .5); x.lineTo(256, .5); x.stroke();
            return cv;
        };
        var Orig = g.maps.Map;
        function M(el, opts) {
            var m = new Orig(el, opts);
            m.mapTypes.set("mgplain", new Plain());
            m.setMapTypeId("mgplain");
            var set = m.setMapTypeId.bind(m);
            m.setMapTypeId = function () { set("mgplain"); };
            var setOptions = m.setOptions.bind(m);
            m.setOptions = function (o) { if (o && o.mapTypeId) { o = Object.assign({}, o); delete o.mapTypeId; } setOptions(o); };
            m.setOptions({mapTypeControl: false});
            (window.__mgMaps = window.__mgMaps || []).push(m);
            var note = document.createElement("div");
            note.className = "mg-nokey-note";
            note.textContent = window.HARIS_MAPS_KEY_REFUSED ? "Map unavailable; showing a plain grid" : "No map key; showing a plain grid";
            el.appendChild(note);
            return m;
        }
        M.prototype = Orig.prototype;
        Object.setPrototypeOf(M, Orig);
        M.__mgPlain = true;
        g.maps.Map = M;
        return true;
    }
    if (!install()) { var iv = setInterval(function () { if (install()) clearInterval(iv); }, 1); }
    var css = document.createElement("style");
    // Google's "This page can't load Google Maps correctly" box: any div holding its OK button but not the map itself
    css.textContent = "div:has(.dismissButton):not(:has(.gm-style)){display:none!important}"
        + ".mg-nokey-note{position:absolute;right:8px;bottom:22px;z-index:2;font:12px/1.3 system-ui,sans-serif;"
        + "color:rgba(19,61,91,.7);background:rgba(255,255,255,.7);padding:2px 6px;border-radius:4px;pointer-events:none}";
    document.addEventListener("DOMContentLoaded", function () { document.head.appendChild(css); });
})();

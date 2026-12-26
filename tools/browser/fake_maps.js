/* A stand-in for Google's Maps API, for check_pages.js: shapes that remember what they were given and fire their events,
 * and a map 400 m across that turns a click into a position. It draws nothing. With it the pages can be checked with no key,
 * no internet, and nothing sent to Google. A part of the API that isn't here does nothing when it is used. */
(function () {
    "use strict";
    var M = 111320;

    function LatLng(a, b) {
        if (a && typeof a === "object") { b = typeof a.lng === "function" ? a.lng() : a.lng; a = typeof a.lat === "function" ? a.lat() : a.lat; }
        this.lat = function () { return a; };
        this.lng = function () { return b; };
        this.equals = function (o) { return !!o && o.lat() === a && o.lng() === b; };
        this.toUrlValue = this.toString = function () { return a + "," + b; };
        this.toJSON = function () { return {lat: a, lng: b}; };
    }
    function at(p) { return p instanceof LatLng ? p : new LatLng(p); }
    function metres(a, b) {
        a = at(a); b = at(b);
        return Math.hypot((a.lat() - b.lat()) * M, (a.lng() - b.lng()) * M * Math.cos(a.lat() * Math.PI / 180));
    }

    // Everything that has properties and events. A property is kept on the object itself, as on the real ones: the libraries read
    // marker.id and marker.icon. getX() and setX() work for any X, as they do on the real objects
    class MVCObject {
        constructor(options) {
            if (options) this.setOptions(options);
        }
        get(k) { return this[k]; }
        set(k, v) {
            if (typeof k === "object") { this.setValues(k); return; }
            if (["center", "position"].indexOf(k) >= 0 && v) v = at(v);
            this[k] = v;
            if (typeof this[k + "_changed"] === "function") this[k + "_changed"]();
            event.trigger(this, k + "_changed");
        }
        setValues(o) { Object.keys(o || {}).forEach(function (k) { this.set(k, o[k]); }, this); }
        setOptions(o) { this.setValues(o); }
        addListener(name, f) { return event.addListener(this, name, f); }
        bindTo() {}
        unbind() {}
        unbindAll() {}
        notify() {}
    }

    // Asked last, after everything the object and its class have
    Object.setPrototypeOf(MVCObject.prototype, new Proxy(Object.prototype, {get: function (o, k, me) {
        var m = typeof k === "string" && /^(get|set)([A-Z]\w*)$/.exec(k);
        if (!m) return o[k];
        var name = m[2][0].toLowerCase() + m[2].slice(1);
        return m[1] === "get" ? function () { return me.get(name); } : function (v) { me.set(name, v); };
    }}));

    class MVCArray extends MVCObject {
        constructor(list) { super(); this.list = (list || []).slice(); }
        getArray() { return this.list; }
        getLength() { return this.list.length; }
        getAt(i) { return this.list[i]; }
        setAt(i, v) { this.list[i] = v; event.trigger(this, "set_at", i); }
        insertAt(i, v) { this.list.splice(i, 0, v); event.trigger(this, "insert_at", i); }
        removeAt(i) { var v = this.list.splice(i, 1)[0]; event.trigger(this, "remove_at", i, v); return v; }
        push(v) { this.list.push(v); event.trigger(this, "insert_at", this.list.length - 1); return this.list.length; }
        pop() { return this.removeAt(this.list.length - 1); }
        clear() { while (this.list.length) this.pop(); }
        forEach(f) { this.list.forEach(f); }
    }

    function listeners(o) { return Object.prototype.hasOwnProperty.call(o, "__heard") ? o.__heard : Object.defineProperty(o, "__heard", {value: {}}).__heard; }
    var event = {
        addListener: function (o, name, f) { var h = {o: o, name: name, f: f}; (listeners(o)[name] = listeners(o)[name] || []).push(h); return h; },
        addListenerOnce: function (o, name, f) { var h = event.addListener(o, name, function () { event.removeListener(h); f.apply(o, arguments); }); return h; },
        addDomListener: function (o, name, f) { o.addEventListener(name, f); return {dom: o, name: name, f: f}; },
        removeListener: function (h) {
            if (!h) return;
            if (h.dom) return h.dom.removeEventListener(h.name, h.f);
            var list = listeners(h.o)[h.name] || [];
            if (list.indexOf(h) >= 0) list.splice(list.indexOf(h), 1);
        },
        clearListeners: function (o, name) { delete listeners(o)[name]; },
        clearInstanceListeners: function (o) { Object.keys(listeners(o)).forEach(function (k) { delete listeners(o)[k]; }); },
        trigger: function (o, name) { var a = [].slice.call(arguments, 2); (listeners(o)[name] || []).slice().forEach(function (h) { h.f.apply(o, a); }); }
    };

    class LatLngBounds {
        constructor(a, b) { this.points = [a, b].filter(Boolean).map(at); }
        extend(p) { this.points.push(at(p)); return this; }
        union(b) { this.points = this.points.concat(b.points); return this; }
        side(f, k) { return f.apply(null, this.points.map(function (p) { return p[k](); })); }
        getSouthWest() { return new LatLng(this.side(Math.min, "lat"), this.side(Math.min, "lng")); }
        getNorthEast() { return new LatLng(this.side(Math.max, "lat"), this.side(Math.max, "lng")); }
        getCenter() { var a = this.getSouthWest(), b = this.getNorthEast(); return new LatLng((a.lat() + b.lat()) / 2, (a.lng() + b.lng()) / 2); }
        contains(p) { var a = this.getSouthWest(), b = this.getNorthEast(); p = at(p); return p.lat() >= a.lat() && p.lat() <= b.lat() && p.lng() >= a.lng() && p.lng() <= b.lng(); }
        isEmpty() { return !this.points.length; }
    }

    class Map extends MVCObject {
        constructor(div, options) {
            var me = super(Object.assign({zoom: 18, center: new LatLng(0, 0)}, options));
            this.div = div;
            this.controls = Array.from({length: 14}, function () { return new MVCArray(); });
            this.overlayMapTypes = new MVCArray();
            this.mapTypes = {set: function () {}};
            this.data = new MVCObject();
            div.addEventListener("click", function (e) {
                var box = div.getBoundingClientRect(), c = me.getCenter();
                var east = ((e.clientX - box.left) / box.width - 0.5) * 400, north = (0.5 - (e.clientY - box.top) / box.height) * 400;
                event.trigger(me, "click", {latLng: new LatLng(c.lat() + north / M, c.lng() + east / (M * Math.cos(c.lat() * Math.PI / 180))), stop: function () {}});
            });
            setTimeout(function () { ["bounds_changed", "tilesloaded", "idle"].forEach(function (n) { event.trigger(me, n); }); }, 50);
            return me;
        }
        getDiv() { return this.div; }
        getBounds() { var c = this.get("center"); return new LatLngBounds({lat: c.lat() - 200 / M, lng: c.lng() - 300 / M}, {lat: c.lat() + 200 / M, lng: c.lng() + 300 / M}); }
        getProjection() { return {fromLatLngToPoint: function (p) { return new Point(p.lng(), p.lat()); }, fromPointToLatLng: function (p) { return new LatLng(p.y, p.x); }}; }
        panTo(p) { this.set("center", at(p)); }
        panBy() {}
        fitBounds(b) { this.set("center", b.getCenter()); }
    }

    function Point(x, y) { this.x = x; this.y = y; }
    function Size(w, h) { this.width = w; this.height = h; }

    class Path extends MVCObject {
        constructor(options) { var me = super(); if (!me.getPath()) me.setPath([]); me.setOptions(options); return me; }
        set(k, v) {
            if (k === "path" || k === "paths") { v = v instanceof MVCArray ? v : new MVCArray((v || []).map(at)); k = "path"; }
            super.set(k, v);
        }
    }

    class OverlayView extends MVCObject {
        setMap(m) {
            var me = this;
            this.map = m;
            if (this.added && !m && this.onRemove) this.onRemove();
            this.added = this.added && m;
            // Later, as Google's does: the libraries finish setting themselves up after this call
            if (m) setTimeout(function () {
                if (me.map !== m) return;
                me.added = true;
                if (me.onAdd) me.onAdd();
                if (me.draw) me.draw();
            }, 0);
        }
        getMap() { return this.map; }
        getPanes() { var d = this.pane = this.pane || document.createElement("div"); return {overlayMouseTarget: d, overlayLayer: d, overlayImage: d, floatPane: d, mapPane: d, markerLayer: d}; }
        getProjection() { return {fromLatLngToDivPixel: function () { return new Point(0, 0); }, fromLatLngToContainerPixel: function () { return new Point(0, 0); }, fromDivPixelToLatLng: function () { return new LatLng(0, 0); }, fromContainerPixelToLatLng: function () { return new LatLng(0, 0); }, getWorldWidth: function () { return 1000; }}; }
        static preventMapHitsAndGesturesFrom() {}
        static preventMapHitsFrom() {}
    }

    // The older libraries inherit by calling the constructor as a function, which a class refuses
    function callable(C) {
        function F(options) {
            if (new.target) return Reflect.construct(C, arguments, new.target);
            if (options) this.setOptions(options);
        }
        F.prototype = C.prototype;
        return Object.setPrototypeOf(F, C);
    }

    class Thing extends MVCObject {}
    var maps = {
        LatLng: LatLng, LatLngBounds: LatLngBounds, Point: Point, Size: Size, Map: Map, MVCObject: MVCObject, MVCArray: MVCArray, OverlayView: OverlayView, event: event,
        Polyline: class extends Path {}, Polygon: class extends Path {}, Marker: class extends MVCObject {},
        Data: class extends MVCObject { loadGeoJson() {} setStyle() {} },
        Circle: class extends MVCObject { getBounds() { return new LatLngBounds(this.get("center"), this.get("center")); } },
        geometry: {spherical: {
            computeDistanceBetween: metres,
            computeLength: function (p) { p = p.getArray ? p.getArray() : p; return p.reduce(function (m, x, i) { return i ? m + metres(p[i - 1], x) : 0; }, 0); },
            computeHeading: function (a, b) { return Math.atan2((b.lng() - a.lng()) * Math.cos(a.lat() * Math.PI / 180), b.lat() - a.lat()) * 180 / Math.PI; },
            computeOffset: function (p, d, h) { h *= Math.PI / 180; return new LatLng(p.lat() + d * Math.cos(h) / M, p.lng() + d * Math.sin(h) / (M * Math.cos(p.lat() * Math.PI / 180))); },
            interpolate: function (a, b, f) { return new LatLng(a.lat() + (b.lat() - a.lat()) * f, a.lng() + (b.lng() - a.lng()) * f); }
        }},
        drawing: {DrawingManager: class extends MVCObject {}, OverlayType: {MARKER: "marker", POLYGON: "polygon", POLYLINE: "polyline", RECTANGLE: "rectangle", CIRCLE: "circle"}},
        visualization: {HeatmapLayer: class extends MVCObject {}},
        MapTypeId: {SATELLITE: "satellite", ROADMAP: "roadmap", HYBRID: "hybrid", TERRAIN: "terrain"},
        ControlPosition: {TOP_LEFT: 1, TOP_CENTER: 2, TOP_RIGHT: 3, LEFT_CENTER: 4, LEFT_TOP: 5, LEFT_BOTTOM: 6, RIGHT_TOP: 7, RIGHT_CENTER: 8, RIGHT_BOTTOM: 9, BOTTOM_LEFT: 10, BOTTOM_CENTER: 11, BOTTOM_RIGHT: 12},
        SymbolPath: {CIRCLE: 0, FORWARD_CLOSED_ARROW: 1, FORWARD_OPEN_ARROW: 2, BACKWARD_CLOSED_ARROW: 3, BACKWARD_OPEN_ARROW: 4},
        Animation: {BOUNCE: 1, DROP: 2}
    };
    ["MVCObject", "MVCArray", "OverlayView", "Polyline", "Polygon", "Marker", "Circle"].forEach(function (k) { maps[k] = callable(maps[k]); });
    window.google = {maps: new Proxy(maps, {get: function (o, k) { return k in o || typeof k === "symbol" ? o[k] : k === "importLibrary" || k === "__ib__" ? undefined : (o[k] = Thing); }})};
})();

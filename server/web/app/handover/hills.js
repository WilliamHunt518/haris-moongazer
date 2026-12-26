/**
 * The camera sketch (app/flight/sketch.js) for a mountain: the same view, with the ground shaded smoothly, rock where it is
 * steep and grass where it isn't. The other pages keep the plain one, whose ground is one colour.
 */
(function () {
    "use strict";
    var Plain = App.SketchCamera, PARTS = 2;
    window.HandoverSketch = function () { Plain.apply(this, arguments); };
    HandoverSketch.prototype = Object.create(Plain.prototype);
    HandoverSketch.prototype.buildLand = function () {
        var self = this, h = this.hills, step = h.step / PARTS, n = (h.size - 1) * PARTS + 1, points = [], out = new Float32Array((n - 1) * (n - 1) * 36), at = 0;
        function rough(i, j, k) { var v = Math.sin(i * 12.9898 + j * 78.233 + k * 37.719) * 43758.5453; return v - Math.floor(v); }
        for (var i = 0; i < n; i++) for (var j = 0; j < n; j++) {
            var x = h.west + j * step, y = h.north - i * step, d = h.step;
            var gx = (self.ground(x + d, y) - self.ground(x - d, y)) / (2 * d), gy = (self.ground(x, y + d) - self.ground(x, y - d)) / (2 * d), steep = Math.hypot(gx, gy);
            // Light from the north-west, low
            var light = Math.max(0.35, (0.75 + 0.5 * gx - 0.5 * gy) / Math.sqrt(1 + steep * steep)), rock = Math.max(0, Math.min(1, (steep - 0.5 + 0.5 * (rough(i, j, 1) - 0.5)) * 2.2));
            light *= 0.88 + 0.24 * (0.5 * rough(i, j, 2) + 0.5 * rough(i >> 2, j >> 2, 3));
            points.push([x, y, self.ground(x, y), (0.47 + (0.5 - 0.47) * rock) * light, (0.5 + (0.48 - 0.5) * rock) * light, (0.31 + (0.45 - 0.31) * rock) * light]);
        }
        for (i = 0; i < n - 1; i++) for (j = 0; j < n - 1; j++) {
            var a = i * n + j;
            [a, a + 1, a + n + 1, a, a + n + 1, a + n].forEach(function (k) { out.set(points[k], at); at += 6; });
        }
        return out;
    };
})();

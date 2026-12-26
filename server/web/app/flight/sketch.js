_.provide("App.SketchCamera");

/*
 * A drone's camera view drawn in the browser: the ground with the scenario's roads, tracks and water, buildings as
 * plain blocks, and the other drones. It stands in for a real 3D camera (docs/companion.md) and says so on screen.
 *
 *   var view = new App.SketchCamera(canvas, centre, terrainFeatures, heights);     // throws when the browser has no WebGL
 *   view.draw({x, y, z, heading, tilt}, things);
 *
 * heights is the file that tools/world/make_world.py makes, with hills and trees. Without it the ground is flat and bare.
 * Metres from the centre: x east, y north, z up from the ground at that spot. Heading in degrees clockwise from north, tilt in degrees below level.
 * The eye may also have a fov, in degrees across, and a roll, in degrees to the right.
 * things: [{x, y, z, size, colour: [r, g, b], drone, heading}], drawn as diamonds, or as quadcopters if they are drones.
 */
App.SketchCamera = function (canvas, centre, features, heights) {
    var gl = canvas.getContext("webgl", {antialias: true});
    if (!gl) throw new Error("This browser can't draw the camera view");
    this.canvas = canvas;
    this.gl = gl;
    this.centre = centre;
    this.program = App.SketchCamera.program(gl);
    if (heights) {
        var at = this.metres(heights.centre.lat, heights.centre.lng), half = (heights.size - 1) * heights.step / 2;
        this.hills = {west: at[0] - half, north: at[1] + half, middle: at, step: heights.step, size: heights.size, heights: heights.heights, trees: heights.trees};
    }
    this.land = this.upload(this.buildLand());
    this.scene = this.upload(this.build(features || []));
    this.moving = gl.createBuffer();
};

App.SketchCamera.FIELD_OF_VIEW = 70;     // degrees, across
App.SketchCamera.SKY = [0.72, 0.82, 0.9];
App.SketchCamera.COLOURS = {ground: [0.42, 0.56, 0.33], road: [0.36, 0.37, 0.39], track: [0.66, 0.58, 0.43], water: [0.27, 0.45, 0.6], building: [0.74, 0.69, 0.63], tree: [0.2, 0.36, 0.17]};

App.SketchCamera.program = function (gl) {
    function shader(type, source) {
        var s = gl.createShader(type);
        gl.shaderSource(s, source);
        gl.compileShader(s);
        if (!gl.getShaderParameter(s, gl.COMPILE_STATUS)) throw new Error(gl.getShaderInfoLog(s));
        return s;
    }
    gl.getExtension("OES_standard_derivatives");      // for even lines on the ground
    var p = gl.createProgram();
    gl.attachShader(p, shader(gl.VERTEX_SHADER,
        "attribute vec3 at; attribute vec3 colour; uniform mat4 view; varying vec3 c; varying vec3 w;" +
        "void main() { gl_Position = view * vec4(at, 1.0); c = colour; w = at; }"));
    // Lines on the ground every 10 m near the drone give a sense of speed; far things fade into the sky
    gl.attachShader(p, shader(gl.FRAGMENT_SHADER,
        "#extension GL_OES_standard_derivatives : enable\n" +
        "precision highp float; varying vec3 c; varying vec3 w; uniform vec3 eye; uniform vec3 sky; uniform float lines;" +
        "void main() { float d = distance(w, eye); vec3 k = c;" +
        "if (lines > 0.5) { vec2 g = abs(fract(w.xy / 10.0 - 0.5) - 0.5) / fwidth(w.xy / 10.0);" +
        "k *= 1.0 - 0.13 * (1.0 - min(min(g.x, g.y), 1.0)) * exp(-d / 150.0); }" +
        "gl_FragColor = vec4(mix(sky, k, exp(-d / 1400.0)), 1.0); }"));
    gl.linkProgram(p);
    if (!gl.getProgramParameter(p, gl.LINK_STATUS)) throw new Error(gl.getProgramInfoLog(p));
    return p;
};

App.SketchCamera.prototype = {
    metres: function (lat, lng) {
        return [(lng - this.centre.lng) * 111320 * Math.cos(this.centre.lat * Math.PI / 180), (lat - this.centre.lat) * 111320];
    },

    /** Height of the ground in metres, on the same triangles as it is drawn with. */
    ground: function (x, y) {
        var h = this.hills;
        if (!h) return 0;
        var c = Math.max(0, Math.min(h.size - 1, (x - h.west) / h.step)), r = Math.max(0, Math.min(h.size - 1, (h.north - y) / h.step));
        var j = Math.min(h.size - 2, Math.floor(c)), i = Math.min(h.size - 2, Math.floor(r)), n = i * h.size + j, a = h.heights;
        var nw = a[n], ne = a[n + 1], sw = a[n + h.size], se = a[n + h.size + 1];
        c -= j; r -= i;
        return (c > r ? nw + (ne - nw) * c + (se - ne) * r : nw + (sw - nw) * r + (se - sw) * c) / 10;
    },

    /** The ground: a square, or the hills with their edge carried on into the distance. */
    buildLand: function () {
        var self = this, h = this.hills, out = [], g = App.SketchCamera.COLOURS.ground, FAR = 4000, xs = [-FAR], ys = [FAR];
        for (var i = 0; h && i < h.size; i++) { xs.push(h.west + i * h.step); ys.push(h.north - i * h.step); }
        xs.push(FAR); ys.push(-FAR);
        for (var r = 1; r < ys.length; r++) for (var c = 1; c < xs.length; c++) {
            var p = [[xs[c - 1], ys[r - 1]], [xs[c], ys[r - 1]], [xs[c], ys[r]], [xs[c - 1], ys[r]]].map(function (q) { return [q[0], q[1], self.ground(q[0], q[1])]; });
            // Light from the west, so that slopes can be seen
            var shade = 1 + Math.max(-0.4, Math.min(0.4, 2.2 * (p[1][2] + p[2][2] - p[0][2] - p[3][2]) / 2 / (xs[c] - xs[c - 1])));
            [0, 1, 2, 0, 2, 3].forEach(function (k) { out.push(p[k][0], p[k][1], p[k][2], g[0] * shade, g[1] * shade, g[2] * shade); });
        }
        return new Float32Array(out);
    },

    /** Everything on the ground, as x, y, z, r, g, b for each corner of its triangles. */
    build: function (features) {
        var self = this, out = [], C = App.SketchCamera.COLOURS;
        function corner(p, z, c, shade) { out.push(p[0], p[1], z, c[0] * shade, c[1] * shade, c[2] * shade); }
        function quad(a, b, za, zb, c, shade) {
            corner(a, za, c, shade); corner(b, za, c, shade); corner(b, zb, c, shade);
            corner(a, za, c, shade); corner(b, zb, c, shade); corner(a, zb, c, shade);
        }
        function flat(ring, z, c, shade) {
            App.SketchCamera.triangles(ring).forEach(function (p) { corner(p, z, c, shade); });
        }
        function strip(line, width, z, c) {
            if (self.hills) line = App.SketchCamera.cut(line, self.hills.step / 2);
            for (var i = 1; i < line.length; i++) {
                var a = line[i - 1], b = line[i], dx = b[0] - a[0], dy = b[1] - a[1], l = Math.hypot(dx, dy) || 1;
                // a little longer than the line, so that there are no gaps in the bends
                var ex = dx / l * width / 2, ey = dy / l * width / 2, a2 = [a[0] - ex / 2, a[1] - ey / 2], b2 = [b[0] + ex / 2, b[1] + ey / 2];
                [[a2, 1], [b2, 1], [b2, -1], [a2, 1], [b2, -1], [a2, -1]].forEach(function (q) {
                    var at = [q[0][0] - ey * q[1], q[0][1] + ex * q[1]];
                    corner(at, self.ground(at[0], at[1]) + z * lift, c, 1);
                });
            }
        }
        var lift = this.hills ? 6 : 1;       // on slopes, thin layers need more room between them
        features.forEach(function (f) {
            var kind = f.properties["class"], g = f.geometry;
            var place = function (ring) { return ring.map(function (q) { return self.metres(q[1], q[0]); }); };
            if (kind === "road") strip(place(g.coordinates), 6, 0.06, C.road);
            else if (kind === "track") strip(place(g.coordinates), 2.5, 0.04, C.track);
            else if (kind === "waterway") strip(place(g.coordinates), f.properties.width || 3, 0.02, C.water);
            else if (kind === "water" && g.type === "Polygon") {
                var shore = place(g.coordinates[0]).slice(0, -1);
                flat(shore, shore.reduce(function (sum, p) { return sum + self.ground(p[0], p[1]); }, 0) / shore.length + 0.03 * lift, C.water, 1);
            }
            else if (kind === "building" && g.type === "Polygon") {
                var ring = place(g.coordinates[0]).slice(0, -1), grounds = ring.map(function (p) { return self.ground(p[0], p[1]); });
                // builtHeight: as measured or mapped when the place was built (tools/world/make_world.py)
                var foot = Math.min.apply(null, grounds), height = foot + (f.properties.builtHeight || App.SketchCamera.buildingHeight(ring));
                ring.forEach(function (a, i) {
                    var b = ring[(i + 1) % ring.length], l = Math.hypot(b[0] - a[0], b[1] - a[1]) || 1;
                    quad(a, b, foot, height, C.building, 0.68 + 0.2 * Math.abs((b[1] - a[1]) / l));      // light from one side
                });
                flat(ring, height, C.building, 1.08);
            }
        });
        // Each tree is a round crown of a few triangles: there are thousands of them. Height and width of its rings, as parts of the whole
        var t = this.hills ? this.hills.trees : [], T = C.tree, rings = [[0.12, 0], [0.45, 1], [0.8, 0.75], [1, 0]], sides = [[1, 0], [0, 1], [-1, 0], [0, -1]];
        for (var i = 0; i < t.length; i += 3) {
            var x = t[i] + this.hills.middle[0], y = t[i + 1] + this.hills.middle[1], z = this.ground(x, y), wide = Math.min(6, 0.2 * t[i + 2] + 0.8), tint = 0.85 + (i * 7 % 30) / 100;
            sides.forEach(function (m, side) {
                var n = sides[(side + 1) % 4], light = tint * [0.82, 1.1, 1, 0.72][side];
                var at = function (p, ring) { corner([x + p[0] * wide * rings[ring][1], y + p[1] * wide * rings[ring][1]], z + t[i + 2] * rings[ring][0], T, light * (0.5 + 0.8 * rings[ring][0])); };
                at(m, 0); at(m, 1); at(n, 1);
                at(m, 1); at(n, 1); at(n, 2);
                at(m, 1); at(n, 2); at(m, 2);
                at(m, 2); at(n, 2); at(m, 3);
            });
        }
        return new Float32Array(out);
    },

    upload: function (corners) {
        var gl = this.gl, buffer = gl.createBuffer();
        gl.bindBuffer(gl.ARRAY_BUFFER, buffer);
        gl.bufferData(gl.ARRAY_BUFFER, corners, gl.STATIC_DRAW);
        return {buffer: buffer, count: corners.length / 6};
    },

    /** Sets what locate() goes by: the eye, and how much wider than high the picture is. */
    look: function (eye, aspect) {
        eye = {x: eye.x, y: eye.y, z: eye.z + this.ground(eye.x, eye.y), heading: eye.heading, tilt: eye.tilt, fov: eye.fov, roll: eye.roll};
        this.view = App.SketchCamera.matrix(eye, aspect);
        return eye;
    },

    draw: function (eye, things) {
        var gl = this.gl, c = this.canvas, k = Math.min(window.devicePixelRatio || 1, 2);
        var w = Math.round(c.clientWidth * k), h = Math.round(c.clientHeight * k), sky = App.SketchCamera.SKY;
        if (c.width !== w || c.height !== h) { c.width = w; c.height = h; }
        eye = this.look(eye, w / Math.max(1, h));
        gl.viewport(0, 0, w, h);
        gl.clearColor(sky[0], sky[1], sky[2], 1);
        gl.enable(gl.DEPTH_TEST);
        gl.clear(gl.COLOR_BUFFER_BIT | gl.DEPTH_BUFFER_BIT);
        gl.useProgram(this.program);
        gl.uniformMatrix4fv(gl.getUniformLocation(this.program, "view"), false, this.view);
        gl.uniform3f(gl.getUniformLocation(this.program, "eye"), eye.x, eye.y, eye.z);
        gl.uniform3fv(gl.getUniformLocation(this.program, "sky"), sky);
        var lines = gl.getUniformLocation(this.program, "lines"), self = this, corners = [];
        gl.uniform1f(lines, 1);
        this.triangles(this.land.buffer, this.land.count);
        gl.uniform1f(lines, 0);
        this.triangles(this.scene.buffer, this.scene.count);
        (things || []).forEach(function (t) {
            t = {x: t.x, y: t.y, z: t.z + self.ground(t.x, t.y), size: t.size, colour: t.colour, drone: t.drone, heading: t.heading};
            if (t.drone) { App.SketchCamera.quadcopter(corners, t); return; }
            var s = t.size / 2, ring = [[s, 0], [0, s], [-s, 0], [0, -s]];
            ring.forEach(function (a, i) {
                var b = ring[(i + 1) % 4];
                [s, -s].forEach(function (top) {
                    var shade = (top > 0 ? 1.05 : 0.7) - 0.12 * (i % 2);
                    [[a[0], a[1], 0], [b[0], b[1], 0], [0, 0, top]].forEach(function (p) {
                        corners.push(t.x + p[0], t.y + p[1], t.z + p[2], t.colour[0] * shade, t.colour[1] * shade, t.colour[2] * shade);
                    });
                });
            });
        });
        gl.bindBuffer(gl.ARRAY_BUFFER, this.moving);
        gl.bufferData(gl.ARRAY_BUFFER, new Float32Array(corners), gl.DYNAMIC_DRAW);
        this.triangles(this.moving, corners.length / 6);
    },

    triangles: function (buffer, count) {
        var gl = this.gl;
        gl.bindBuffer(gl.ARRAY_BUFFER, buffer);
        ["at", "colour"].forEach(function (name, i) {
            var where = gl.getAttribLocation(this.program, name);
            gl.enableVertexAttribArray(where);
            gl.vertexAttribPointer(where, 3, gl.FLOAT, false, 24, i * 12);
        }, this);
        gl.drawArrays(gl.TRIANGLES, 0, count);
    },

    /** Where a point is in the last picture: {x, y} from 0 to 1 with the origin at the top left, or null when out of view. */
    locate: function (x, y, z) {
        z += this.ground(x, y);
        var m = this.view, w = m[3] * x + m[7] * y + m[11] * z + m[15];
        if (w <= 0) return null;
        var px = (m[0] * x + m[4] * y + m[8] * z + m[12]) / w, py = (m[1] * x + m[5] * y + m[9] * z + m[13]) / w;
        return Math.abs(px) > 1 || Math.abs(py) > 1 ? null : {x: (px + 1) / 2, y: (1 - py) / 2};
    }
};

/** Four rotors on two arms, with a body in the drone's colour. */
App.SketchCamera.quadcopter = function (corners, t) {
    var h = t.heading * Math.PI / 180, cos = Math.cos(h), sin = Math.sin(h), s = t.size / 2, dark = [0.13, 0.15, 0.18];
    function triangle(points, colour, shade) {
        points.forEach(function (p) {
            corners.push(t.x + s * (p[0] * cos + p[1] * sin), t.y + s * (p[1] * cos - p[0] * sin), t.z + s * p[2], colour[0] * shade, colour[1] * shade, colour[2] * shade);
        });
    }
    function box(x, y, z, a, b, c, colour) {      // half sizes a, b, c
        [[0, 1.1], [1, 0.75], [2, 0.9]].forEach(function (face) {
            [1, -1].forEach(function (side) {
                var q = [[-1, -1], [1, -1], [1, 1], [-1, 1]].map(function (m) {
                    return face[0] === 0 ? [x + m[0] * a, y + m[1] * b, z + side * c] : face[0] === 1 ? [x + m[0] * a, y + side * b, z + m[1] * c] : [x + side * a, y + m[0] * b, z + m[1] * c];
                });
                triangle([q[0], q[1], q[2]], colour, face[1] * (side > 0 ? 1 : 0.75));
                triangle([q[0], q[2], q[3]], colour, face[1] * (side > 0 ? 1 : 0.75));
            });
        });
    }
    box(0, 0, 0, 0.2, 0.36, 0.14, t.colour);
    [[1, 1], [-1, 1], [1, -1], [-1, -1]].forEach(function (c) {
        var x = c[0] * 0.62, y = c[1] * 0.62, across = [0.04, -0.04 * c[0] * c[1]];
        var arm = [[across[0], across[1], 0.02], [x + across[0], y + across[1], 0.1], [x - across[0], y - across[1], 0.1], [-across[0], -across[1], 0.02]];
        triangle([arm[0], arm[1], arm[2]], dark, 1);
        triangle([arm[0], arm[2], arm[3]], dark, 1);
        for (var i = 0; i < 10; i++) {
            var a = i * Math.PI / 5, b = a + Math.PI / 5;
            triangle([[x, y, 0.16], [x + 0.38 * Math.cos(a), y + 0.38 * Math.sin(a), 0.16], [x + 0.38 * Math.cos(b), y + 0.38 * Math.sin(b), 0.16]], t.colour, i % 2 ? 0.85 : 1);
        }
    });
};

/** A line with extra points, so that no piece is longer than `most` metres. */
App.SketchCamera.cut = function (line, most) {
    var out = [line[0]];
    for (var i = 1; i < line.length; i++) {
        var a = line[i - 1], b = line[i], n = Math.max(1, Math.ceil(Math.hypot(b[0] - a[0], b[1] - a[1]) / most));
        for (var k = 1; k <= n; k++) out.push([a[0] + (b[0] - a[0]) * k / n, a[1] + (b[1] - a[1]) * k / n]);
    }
    return out;
};

/** The map data has no building heights: small buildings get two storeys, large ones three or four. */
App.SketchCamera.buildingHeight = function (ring) {
    var area = Math.abs(App.SketchCamera.area(ring));
    return area < 40 ? 3 : area < 250 ? 7 : area < 1500 ? 10 : 13;
};
App.SketchCamera.area = function (ring) {
    return ring.reduce(function (sum, a, i) {
        var b = ring[(i + 1) % ring.length];
        return sum + (a[0] * b[1] - b[0] * a[1]) / 2;
    }, 0);
};

/** Cuts a polygon without holes into triangles by clipping its ears; a flat list of corners. */
App.SketchCamera.triangles = function (ring) {
    var left = App.SketchCamera.area(ring) < 0 ? ring.slice().reverse() : ring.slice(), out = [];
    function cross(a, b, c) { return (b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0]); }
    function isEar(i) {
        var a = left[(i + left.length - 1) % left.length], b = left[i], c = left[(i + 1) % left.length];
        return cross(a, b, c) >= 0 && !left.some(function (p) {
            return p !== a && p !== b && p !== c && cross(a, b, p) > 0 && cross(b, c, p) > 0 && cross(c, a, p) > 0;
        });
    }
    while (left.length > 3) {
        var ear = 0;
        while (ear < left.length && !isEar(ear)) ear++;
        if (ear === left.length) return out;      // an outline that crosses itself: draw what there is
        out.push(left[(ear + left.length - 1) % left.length], left[ear], left[(ear + 1) % left.length]);
        left.splice(ear, 1);
    }
    return out.concat(left);
};

/** From metres to the picture, column by column as WebGL wants it. */
App.SketchCamera.matrix = function (eye, aspect) {
    var h = eye.heading * Math.PI / 180, t = eye.tilt * Math.PI / 180, near = 0.5, far = 6000;
    var ahead = [Math.sin(h) * Math.cos(t), Math.cos(h) * Math.cos(t), -Math.sin(t)];
    var right = [Math.cos(h), -Math.sin(h), 0];
    var up = [Math.sin(h) * Math.sin(t), Math.cos(h) * Math.sin(t), Math.cos(t)];
    if (eye.roll) {
        var c = Math.cos(eye.roll * Math.PI / 180), s = Math.sin(eye.roll * Math.PI / 180), level = right;
        right = level.map(function (v, i) { return v * c - up[i] * s; });
        up = up.map(function (v, i) { return v * c + level[i] * s; });
    }
    var fx = 1 / Math.tan((eye.fov || App.SketchCamera.FIELD_OF_VIEW) * Math.PI / 360), fy = fx * aspect;
    var a = -(far + near) / (far - near), b = -2 * far * near / (far - near);
    function dot(v) { return v[0] * eye.x + v[1] * eye.y + v[2] * eye.z; }
    return new Float32Array([
        fx * right[0], fy * up[0], -a * ahead[0], ahead[0],
        fx * right[1], fy * up[1], -a * ahead[1], ahead[1],
        fx * right[2], fy * up[2], -a * ahead[2], ahead[2],
        -fx * dot(right), -fy * dot(up), a * dot(ahead) + b, -dot(ahead)]);
};

#!/usr/bin/env python3
"""Prep-time world maker: turns a scenario's terrain file into a real place, with hills, trees and buildings.

    pip install -r tools/world/requirements.txt
    python3 tools/world/make_world.py server/web/terrain/Common.geojson

Ground heights and tree heights are downloaded once (about 3 MB, kept in local-data/world/cache). It writes:

  server/web/terrain/Common.heights.json      for the camera sketch in the browser (docs/hand-flight.md)
  local-data/world/Common/place.bin, .json    for Eardstapa, which builds the place from them (unreal/README.md)
  local-data/world/Common/landscape/*.png     for Unreal's own Landscape import: heights and painted layers

Metres are HARIS's own: 111,320 per degree of latitude from the centre of the file, x east, y north. Heights are in
metres above the ground at the centre.

Sources, whose credits are written into the files:
  ground   Environment Agency LIDAR through the Terrain Tiles on AWS (England; elsewhere whatever they have there)
  trees    Canopy Height Maps version 2 by Meta and the World Resources Institute (CC BY 4.0), made from satellite pictures
  roofs    in England, the Environment Agency's LIDAR first return surface, 1 m (survey.py): each building's height, and
           whether its roof is flat or pitched and which way the ridge runs. --no-survey leaves it out, and --surface FILE
           takes a surface model that you downloaded yourself, as a GeoTIFF
  the rest OpenStreetMap, from the terrain file

Where the survey has nothing, a building is as high as OpenStreetMap says (height, floors, roof shape), and where that
says nothing either, its height is guessed from its floor area. Walls, windows and tiles are made up everywhere.
CHECK THE RESULT before relying on it.
"""
import argparse
import collections
import json
import math
import os
import re
import struct
import sys
import urllib.request

import mapbox_earcut
import numpy as np
from PIL import Image, ImageDraw, ImageFilter

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import survey  # noqa: E402

ROOT = os.path.normpath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", ".."))
CACHE = os.path.join(ROOT, "local-data", "world", "cache")
GROUND = "https://s3.amazonaws.com/elevation-tiles-prod/terrarium/%d/%d/%d.png"
TREES = "https://dataforgood-fb-data.s3.amazonaws.com/forests/v2/global/dinov3_global_chm_v2_ml3/chm/%s.tif"
CREDITS = {
    "ground": "Heights: Terrain Tiles on AWS. United Kingdom terrain data © Environment Agency copyright and/or database right 2015 (OGL v3)",
    "trees": "Trees: Meta and World Resources Institute, Canopy Height Maps v2, imagery © 2016 Vantor (CC BY 4.0)",
}
METRES = 111320.0
SIZE = 2017             # posts along a side of the landscape, one a metre: a size Unreal's Landscape takes
MESH = 4                # metres between the posts of the ground that Eardstapa builds
SKETCH = 16             # and of the browser's
TILES = 8               # the ground is cut into this many pieces each way, so that those out of view aren't drawn
ZOOM = 15
ROAD, TRACK = 6.0, 2.5  # metres wide
PITCHED = 400           # square metres: larger buildings have flat roofs, unless they were measured or the map says otherwise
MEASURED = 2500         # and with that, up to this size
LEVEL = 1.0             # a measured roof whose heights differ by less than this many metres is flat
PITCHED_SHAPES = {"gabled", "hipped", "half-hipped", "gambrel", "mansard", "pyramidal", "saltbox", "skillion", "round", "dome"}
COLOURS = {"ground": (0.09, 0.17, 0.05), "road": (0.05, 0.05, 0.055), "track": (0.33, 0.25, 0.14), "water": (0.03, 0.08, 0.12),
           "wall": (0.42, 0.33, 0.26), "roof": (0.19, 0.14, 0.12)}


class Place:
    """Between metres from the centre, latitude and longitude, and web map tiles."""

    def __init__(self, lat, lng):
        self.lat, self.lng = lat, lng
        self.k = METRES * math.cos(math.radians(lat))

    def metres(self, lng, lat):
        return (np.asarray(lng) - self.lng) * self.k, (np.asarray(lat) - self.lat) * METRES

    def tile(self, x, y, zoom):
        """Tile coordinates, with fractions, x east and y south."""
        lng, lat = self.lng + np.asarray(x) / self.k, np.radians(self.lat + np.asarray(y) / METRES)
        n = 2 ** zoom
        return (lng + 180) / 360 * n, (1 - np.arcsinh(np.tan(lat)) / math.pi) / 2 * n


def fetch(url, name):
    path = os.path.join(CACHE, name)
    if not os.path.exists(path):
        os.makedirs(CACHE, exist_ok=True)
        with urllib.request.urlopen(url, timeout=60) as r:
            data = r.read()
        with open(path, "wb") as f:
            f.write(data)
    return path


def bilinear(a, col, row):
    """Values between the cells of a, whose first cell has its middle at 0, 0. Beyond the edge, the edge."""
    row, col = np.clip(row, 0, a.shape[0] - 1), np.clip(col, 0, a.shape[1] - 1)
    r, c = np.minimum(row.astype(int), a.shape[0] - 2), np.minimum(col.astype(int), a.shape[1] - 2)
    fr, fc = row - r, col - c
    return ((a[r, c] * (1 - fc) + a[r, c + 1] * fc) * (1 - fr) + (a[r + 1, c] * (1 - fc) + a[r + 1, c + 1] * fc) * fr)


def ground_heights(place, x, y, zoom=ZOOM):
    """Metres above the sea at each point."""
    tx, ty = place.tile(x, y, zoom)
    x0, x1, y0, y1 = int(tx.min()), int(tx.max()), int(ty.min()), int(ty.max())
    whole = np.zeros(((y1 - y0 + 1) * 256, (x1 - x0 + 1) * 256))
    for i in range(x0, x1 + 1):
        for j in range(y0, y1 + 1):
            p = np.asarray(Image.open(fetch(GROUND % (zoom, i, j), "ground-%d-%d-%d.png" % (zoom, i, j))).convert("RGB")).astype(float)
            whole[(j - y0) * 256:(j - y0 + 1) * 256, (i - x0) * 256:(i - x0 + 1) * 256] = p[..., 0] * 256 + p[..., 1] + p[..., 2] / 256 - 32768
    return bilinear(whole, (tx - x0) * 256 - 0.5, (ty - y0) * 256 - 0.5)


def canopy_heights(place, x, y, cell=1):
    """Height of the trees at each point, 0 where there are none. cell: metres between the points; for a coarse place the
    file's own smaller copies are read, not all of it."""
    path = os.path.join(CACHE, "trees-%.5f-%.5f-%d%s.npy" % (place.lat, place.lng, x.shape[0], "" if cell == 1 else "-%d" % cell))
    if os.path.exists(path):
        return np.load(path)
    import rasterio
    from rasterio.enums import Resampling
    from rasterio.windows import Window
    os.environ.setdefault("GDAL_DISABLE_READDIR_ON_OPEN", "EMPTY_DIR")
    out = np.zeros(x.shape)
    tx, ty = place.tile(x, y, 10)
    for i in range(int(tx.min()), int(tx.max()) + 1):
        for j in range(int(ty.min()), int(ty.max()) + 1):
            key = "".join(str(((i >> b) & 1) | (((j >> b) & 1) << 1)) for b in range(9, -1, -1))
            here = (tx.astype(int) == i) & (ty.astype(int) == j)
            if not here.any():
                continue
            with rasterio.open("/vsicurl/" + TREES % key) as d:
                col, row = (tx - i) * d.width, (ty - j) * d.height
                c0, c1, r0, r1 = int(col[here].min()), int(col[here].max()) + 1, int(row[here].min()), int(row[here].max()) + 1
                # how many of the file's cells go into one of ours
                less = max(1, int(round(cell * (c1 - c0) / max(1.0, float(np.ptp(x[here]))))))
                shape = (max(1, (r1 - r0) // less), max(1, (c1 - c0) // less))
                part = d.read(1, window=Window(c0, r0, c1 - c0, r1 - r0), out_shape=shape, resampling=Resampling.average).astype(float)
            out[here] = bilinear(part, (col[here] - c0) * shape[1] / (c1 - c0) - 0.5, (row[here] - r0) * shape[0] / (r1 - r0) - 0.5)
    np.save(path, out)
    return out


def stand_trees(canopy, allowed, apart, cell):
    """For a coarse place, where single trees can't be told apart and would be far too many: one tree for each patch of
    `apart` cells each way that is mostly woodland, as tall as the wood there and wide enough to meet its neighbours,
    a little off its place so that they don't stand in rows. Returns rows of column, row, height, crown radius."""
    n = (canopy.shape[0] // apart) * apart
    wood = ((canopy >= 3) & allowed)[:n, :n].reshape(n // apart, apart, n // apart, apart)
    tall = np.where(wood, canopy[:n, :n].reshape(wood.shape), np.nan)
    share = wood.mean((1, 3))
    rows, cols = np.nonzero(share >= 0.4)
    if not len(rows):
        return np.zeros((0, 4))
    height = np.nansum(tall, (1, 3))[rows, cols] / wood.sum((1, 3))[rows, cols]
    chance = np.random.default_rng(1).uniform(-0.3, 0.3, (len(rows), 2)) * apart
    return np.column_stack([cols * apart + apart / 2 + chance[:, 0], rows * apart + apart / 2 + chance[:, 1], height, np.full(len(rows), apart * cell * 0.62)])


def find_trees(canopy, allowed):
    """Tree tops in the canopy (a cell a metre), the tallest first, each keeping the others out of its crown.
    Returns rows of column, row, height, crown radius."""
    a = np.pad(canopy, 1, mode="edge")
    smooth = sum(a[i:a.shape[0] - 2 + i, j:a.shape[1] - 2 + j] for i in range(3) for j in range(3)) / 9
    order = np.argsort(-smooth, axis=None, kind="stable")
    order = order[smooth.ravel()[order] >= 3]
    free, width, out = allowed.copy(), canopy.shape[1], []
    for at in order:
        r, c = divmod(int(at), width)
        if not free[r, c]:
            continue
        h = float(smooth[r, c])
        crown = min(6.0, max(1.5, 0.2 * h + 0.5))
        k = int(math.ceil(crown * 1.5))
        free[max(0, r - k):r + k + 1, max(0, c - k):c + k + 1] = False
        out.append((c, r, h, crown))
    return np.array(out).reshape(-1, 4)


def building_height(ring):
    """As the camera sketch in the browser has it (App.SketchCamera.buildingHeight)."""
    x, y = ring[:, 0], ring[:, 1]
    area = abs(float(np.dot(x, np.roll(y, -1)) - np.dot(y, np.roll(x, -1)))) / 2
    return 3 if area < 40 else 7 if area < 250 else 10 if area < 1500 else 13


def roof_shape(ring, shared, limit=PITCHED, fill=0.7, ridge=None, rise=None):
    """The pitched roof of a small building: (along, across, middle, half, rise), or None for a flat one. Nobody has recorded the
    roofs: up to PITCHED square metres, if the outline nearly fills a rectangle, there is a ridge down the middle. It runs
    lengthways, but in a terrace from one neighbour to the other. shared: whether each side of the outline is a neighbour's too.
    For a roof that was measured, or that the map describes: `limit` and `fill` let larger and less regular outlines have one,
    `ridge` is the way the ridge was seen to run, and `rise` how far it stands above the eaves."""
    x, y = ring[:, 0], ring[:, 1]
    area = abs(float(np.dot(x, np.roll(y, -1)) - np.dot(y, np.roll(x, -1)))) / 2
    sides = np.roll(ring, -1, 0) - ring
    long = np.hypot(*sides.T)
    best = None
    for d, n in zip(sides, long):
        if n < 0.5:
            continue
        u = d / n
        v = np.array([-u[1], u[0]])
        a, b = np.ptp(ring @ u), np.ptp(ring @ v)
        if best is None or a * b < best[0]:
            best = (a * b, u, v) if a >= b else (a * b, v, u)
    if area > 200:
        fill = max(fill, 0.85 if area > PITCHED else 0.75)          # one roof stretched over a large building with wings or a yard looks wrong
    if best is None or not 12 <= area <= limit or area < fill * best[0]:
        return None
    along, across = best[1], best[2]
    if ridge is not None:
        if abs(across @ ridge) > abs(along @ ridge):
            along, across = across, along
    elif np.any(shared & (long > 2)):
        wall = sides[np.argmax(long * shared)]
        if abs(wall @ along) > abs(wall @ across):
            along, across = across, along
    t = ring @ across
    half = np.ptp(t) / 2
    return along, across, float(t.min() + half), float(half), min(half * 0.75, 4.0) if rise is None else float(min(rise, half * 1.5))


def tagged_size(props):
    """A building's size as the map has it, or None: `total` to the top, or `eaves`, and whether the roof is pitched."""
    out = {"source": "map"}
    shape = props.get("roofShape")
    if shape:
        out["pitched"] = shape in PITCHED_SHAPES if shape in PITCHED_SHAPES or shape == "flat" else None
    roof = props.get("roofHeight") or 3 * props.get("roofLevels", 0)
    if roof and out.get("pitched") is not False:
        out["rise"] = roof
    if props.get("height"):
        out["total"] = props["height"]
    elif props.get("levels"):
        out["eaves"] = 3 * props["levels"]
    else:
        return None
    return out


def one_side(ring, t):
    """The part of an outline where t >= 0, t being given for each point."""
    out = []
    for a, b, ta, tb in zip(ring, np.roll(ring, -1, 0), t, np.roll(t, -1)):
        if ta >= 0:
            out.append(a)
        if (ta > 0 > tb) or (ta < 0 < tb):
            out.append(a + (b - a) * ta / (ta - tb))
    return np.asarray(out)


class Mesh:
    """Triangles of one colour. Put in metres east, north, up; written as Unreal has them: centimetres, east, SOUTH, up."""

    def __init__(self, name, colour, cell=1):
        """cell: how many metres one unit of the points' x and y is. Heights are always in metres."""
        self.name, self.colour, self.points, self.normals, self.paint, self.corners = name, colour, [], [], [], []
        self.count, self.cell = 0, cell

    def add(self, points, triangles, facing, paint=(0, 0, 0, 0)):
        """facing: a normal for all, or one for each point. Unreal shows a triangle from the side where its corners go
        clockwise, which is where cross(b - a, c - a), in Unreal's axes, points away from you. Turned round where needed.
        paint: four numbers for the material, for all or for each point (building())."""
        p = np.asarray(points, float) * (100 * self.cell, -100 * self.cell, 100)
        n = np.broadcast_to(np.asarray(facing, float) * (1, -1, 1), p.shape)
        t = np.asarray(triangles, int).reshape(-1, 3).copy()
        cross = np.cross(p[t[:, 1]] - p[t[:, 0]], p[t[:, 2]] - p[t[:, 0]])
        wrong = np.einsum("ij,ij->i", cross, n[t[:, 0]]) > 0
        t[wrong] = t[wrong][:, [0, 2, 1]]
        self.points.append(p)
        self.normals.append(n)
        self.paint.append(np.broadcast_to(np.asarray(paint, float), (len(p), 4)))
        self.corners.append(t + self.count)
        self.count += len(p)

    def bytes(self):
        p, n, k, t = (np.concatenate(v) for v in (self.points, self.normals, self.paint, self.corners))
        name = self.name.encode()
        return (struct.pack("<I", len(name)) + name + struct.pack("<3f2I", *self.colour, len(p), t.size)
                + p.astype("<f4").tobytes() + n.astype("<f4").tobytes() + k.astype("<f4").tobytes() + t.astype("<i4").tobytes())


class Builder:
    def __init__(self, geo, centre, surface=True, cell=1):
        """surface: True to ask the laser survey, False to leave it, or the path of a surface model.
        cell: 1 for a place 2 km across with everything in it. More makes a larger, coarser place of the same number of
        cells: 10 is 20 km across with a cell of 10 m, for fast aircraft. Then x and y are in cells in here, not in metres:
        buildings are plain blocks, a tree stands for a patch of woodland, and the survey isn't asked."""
        self.place = Place(*centre)
        self.cell = cell
        self.mesh = MESH if cell == 1 else 2       # cells between the posts of the ground
        self.tiles = TILES if cell == 1 else 2 * TILES
        self.half = (SIZE - 1) / 2
        self.features = []
        for f in geo["features"]:
            g, kind = f["geometry"], f["properties"]["class"]
            shapes = [[g["coordinates"]]] if g["type"] == "LineString" else [g["coordinates"]] if g["type"] == "Polygon" else g["coordinates"] if g["type"] == "MultiPolygon" else []
            for shape in shapes:
                rings = [np.stack(self.place.metres(*np.asarray(r, float).T[:2]), 1) / cell for r in shape]
                if kind == "water":                     # a lake or the sea may be far larger than the place
                    rings = [self.cut(r) for r in rings]
                    if not len(rings[0]):
                        continue
                    rings = [r for r in rings if len(r)]
                    self.features.append((kind, f["properties"], rings))
                    continue
                if np.any(np.all(np.abs(rings[0]) < self.half, 1)):
                    self.features.append((kind, f["properties"], rings))
        side = np.arange(SIZE) - self.half
        x, y = np.meshgrid(side, -side)                 # the first row is the north edge
        sea = ground_heights(self.place, x, y) if cell == 1 else ground_heights(self.place, x * cell, y * cell, min(ZOOM, 17 - math.ceil(math.log2(cell))))
        if cell > 1:        # away from the laser survey the heights come in blocks of 30 m, which would be terraces
            k = np.array([1, 4, 6, 4, 1]) / 16
            sea = np.pad(sea, 2, mode="edge")
            sea = sum(w * sea[i:sea.shape[0] - 4 + i, :] for i, w in enumerate(k))
            sea = sum(w * sea[:, i:sea.shape[1] - 4 + i] for i, w in enumerate(k))
        self.levels = self.fill(sea)
        self.base = float(sea[SIZE // 2, SIZE // 2])
        self.ground = sea - self.base
        self.canopy = canopy_heights(self.place, x * cell, y * cell, cell) if cell > 1 else canopy_heights(self.place, x, y)
        self.masks = {k: self.paint(k) for k in ("road", "track", "water", "building")}
        clear = (self.masks["road"] | self.masks["track"] | self.masks["water"] | self.masks["building"]) == 0
        t = find_trees(self.canopy, clear) if cell == 1 else stand_trees(self.canopy, clear, 4, cell)
        self.trees = np.stack([t[:, 0] - self.half, self.half - t[:, 1], t[:, 2], t[:, 3]], 1)
        self.shift = (0, 0)
        self.surface, self.no_survey = None, "not asked for" if cell == 1 else "not used for a place this large"
        if surface and cell == 1:
            try:
                self.surface = survey.from_file(surface, self.place, x, y) if isinstance(surface, str) else survey.surface_heights(self.place, x, y, CACHE)
                self.no_survey = None
                self.shift = self.line_up()
            except survey.NoSurvey as e:
                self.no_survey = str(e)
        self.sizes = {i: self.size(props, rings) for i, (kind, props, rings) in enumerate(self.features) if kind == "building"}
        for i, size in self.sizes.items():          # for the browser's sketch, and for anyone who reads the terrain file
            self.features[i][1].update(builtHeight=round(size["shown"], 1), builtFrom=size["source"])

    def cut(self, ring):
        """The part of an outline that is within the place, closed, or nothing."""
        ring = ring[:-1] if np.allclose(ring[0], ring[-1]) else ring
        for axis, way in ((0, 1), (0, -1), (1, 1), (1, -1)):
            if len(ring):
                ring = one_side(ring, self.half - way * ring[:, axis])
        return np.vstack([ring, ring[:1]]) if len(ring) > 2 else np.zeros((0, 2))

    def fill(self, sea):
        """Makes the ground under each lake level, up to 3 m beyond its edge so that the banks don't cut into it: what was measured
        there has waves in it, or the shore's height. Returns the level of each, by its place in the features."""
        levels = {}
        for i, (kind, _, rings) in enumerate(self.features):
            if kind != "water":
                continue
            image = Image.new("L", (SIZE, SIZE))
            d = ImageDraw.Draw(image)
            for k, ring in enumerate(rings):
                d.polygon([(float(x + self.half), float(self.half - y)) for x, y in ring], 0 if k else 255)
            inside = np.asarray(image) > 0
            if inside.any():
                levels[i] = float(np.median(sea[inside]))
                sea[inside] = levels[i]
                near = np.asarray(image.filter(ImageFilter.MaxFilter(7 if self.cell == 1 else 3))) > 0
                sea[near] = np.minimum(sea[near], levels[i])
        return levels

    def paint(self, wanted):
        image = Image.new("L", (SIZE, SIZE))
        d = ImageDraw.Draw(image)
        def at(ring): return [(float(x + self.half), float(self.half - y)) for x, y in ring]
        for kind, props, rings in self.features:
            if kind == "waterway" and wanted == "water":
                d.line(at(rings[0]), 255, max(1, round((props.get("width") or 3) / self.cell)))
            elif kind == wanted and kind in ("road", "track"):
                d.line(at(rings[0]), 255, max(1, round((ROAD if kind == "road" else TRACK) / self.cell)))
            elif kind == wanted:
                d.polygon(at(rings[0]), 255)
                for hole in rings[1:]:
                    d.polygon(at(hole), 0)
        return np.asarray(image)

    def height(self, x, y, step=1):
        """Of the ground as drawn with a post every `step` metres and each square cut from north-west to south-east."""
        a = self.ground[::step, ::step]
        c = np.clip((np.asarray(x, float) + self.half) / step, 0, a.shape[1] - 1)
        r = np.clip((self.half - np.asarray(y, float)) / step, 0, a.shape[0] - 1)
        i, j = np.minimum(r.astype(int), a.shape[0] - 2), np.minimum(c.astype(int), a.shape[1] - 2)
        fr, fc = r - i, c - j
        nw, ne, sw, se = a[i, j], a[i, j + 1], a[i + 1, j], a[i + 1, j + 1]
        return np.where(fc > fr, nw + (ne - nw) * fc + (se - ne) * fr, nw + (sw - nw) * fr + (se - sw) * fc)

    # ----- Buildings -----
    def line_up(self, most=4):
        """Moves the survey to where the map's outlines are, and says how far: metres east and north. The two were drawn
        apart and lie a metre or two from each other, the same way over a whole place, so that the edge of every roof would
        be measured as ground. The right place is where the most height stands inside the outlines."""
        inside = self.masks["building"] > 0
        if inside.sum() < 200:
            return (0, 0)
        above = np.nan_to_num(np.clip(self.surface - self.ground - self.base, 0, 15))
        rows, cols = np.nonzero(inside)
        ok = (rows >= most) & (rows < SIZE - most) & (cols >= most) & (cols < SIZE - most)
        rows, cols = rows[ok], cols[ok]
        ways = sorted(((e, n) for e in range(-most, most + 1) for n in range(-most, most + 1)), key=lambda w: w[0] ** 2 + w[1] ** 2)
        scores = [float(above[rows + n, cols - e].sum()) for e, n in ways]      # the survey moved e east and n north
        best = next(i for i, v in enumerate(scores) if v >= 0.995 * max(scores))     # the smallest move that is as good as any
        if scores[best] < scores[0] * 1.02:
            return (0, 0)
        east, north = ways[best]
        moved = np.full_like(self.surface, np.nan)
        r, c = np.arange(SIZE), np.arange(SIZE)
        rs, cs = r[(r + north >= 0) & (r + north < SIZE)], c[(c - east >= 0) & (c - east < SIZE)]
        moved[np.ix_(rs, cs)] = self.surface[np.ix_(rs + north, cs - east)]
        self.surface = moved
        return (east, north)

    def measure(self, outline):
        """A building's roof as the laser survey saw it: metres from the ground beside it up to the eaves, the rise from there
        to the ridge, and the way the ridge runs; or a flat roof's height. None where the survey can't say: nothing measured
        there, or nothing standing there when it was flown."""
        c0, r0 = np.floor(outline.min(0) + (self.half - 7, 0)).astype(int)[0], np.floor(self.half - outline[:, 1].max() - 7).astype(int)
        c1, r1 = np.ceil(outline[:, 0].max() + self.half + 7).astype(int), np.ceil(self.half - outline[:, 1].min() + 7).astype(int)
        if c0 < 0 or r0 < 0 or c1 >= SIZE or r1 >= SIZE:
            return None
        image = Image.new("L", (c1 - c0, r1 - r0))
        ImageDraw.Draw(image).polygon([(float(x + self.half - c0), float(self.half - y - r0)) for x, y in outline], 255)
        whole = np.asarray(image) > 0
        inside = np.asarray(image.filter(ImageFilter.MinFilter(3))) > 0     # a metre in from the walls, where the cells are all roof
        if inside.sum() < 8:
            inside = whole
        near = (np.asarray(image.filter(ImageFilter.MaxFilter(13))) > 0) & ~(np.asarray(image.filter(ImageFilter.MaxFilter(5))) > 0)
        near &= self.masks["building"][r0:r1, c0:c1] == 0
        surface = self.surface[r0:r1, c0:c1]
        seen = inside & np.isfinite(surface)
        if seen.sum() < max(4, 0.5 * inside.sum()):
            return None
        # The survey and the ground of the place were measured apart, and may differ a little. By how much shows beside the
        # building, where the survey saw the ground too: in the lower cells there, which are not a hedge or a parked van.
        # Heights are taken from the ground under the middle of the building, so that a slope doesn't look like a roof's
        lie = self.ground[r0:r1, c0:c1] + self.base
        beside = (surface - lie)[near & np.isfinite(surface)]
        ground = float(lie[whole].mean()) + (np.percentile(beside, 20) if len(beside) >= 6 else 0)
        rows, cols = np.nonzero(seen)
        h = surface[rows, cols] - ground
        if np.median(h) < 1.8:
            return None
        points = np.column_stack([cols + c0 - self.half, self.half - (rows + r0)])
        flat = {"source": "survey", "pitched": False, "top": float(np.clip(np.median(h), 2.2, 200))}
        best = None
        for d in np.roll(outline, -1, 0) - outline:     # the ridge runs along one of the walls
            n = np.hypot(*d)
            if n < 2:
                continue
            across = np.array([-d[1], d[0]]) / n
            t = outline @ across
            half = np.ptp(t) / 2
            if half < 1.5:
                continue
            down = np.abs(points @ across - t.min() - half) / half      # 0 on the ridge, 1 at the eaves
            keep = (h <= np.percentile(h, 95)) & (h >= 1.0)             # a tree over the roof, an aerial; ground at the edge
            if keep.sum() < 8 or np.ptp(down[keep]) < 0.3:
                continue
            slope, top = np.polyfit(down[keep], h[keep], 1)
            left = h[keep] - (top + slope * down[keep])
            fit = 1 - left.var() / max(h[keep].var(), 1e-6)
            if best is None or fit > best[0]:
                best = (fit, -slope, top, d / n)
        if best is not None and best[0] >= 0.35 and best[1] >= 1.0 and best[2] - best[1] >= 1.8:
            fit, rise, ridge, along = best
            return {"source": "survey", "pitched": True, "eaves": float(ridge - rise), "rise": float(rise), "ridge": along}
        # No single ridge fits: a flat roof, or one with hips, wings or steps. A flat roof is level. A house's roof that isn't
        # keeps its slopes, between the heights that were seen; a large building's is more likely plant on a flat roof
        kept = h[(h <= np.percentile(h, 95)) & (h >= 1.8)]             # without the ground beside a wall that is drawn a little out
        if len(kept) < max(4, 0.6 * len(h)):
            return flat
        low, high = np.percentile(kept, (10, 90))
        x, y = outline[:, 0], outline[:, 1]
        area = abs(float(np.dot(x, np.roll(y, -1)) - np.dot(y, np.roll(x, -1)))) / 2
        if high - low < LEVEL or area > PITCHED or low < 1.8:
            return flat
        out = {"source": "survey", "pitched": True, "eaves": float(low), "rise": float(min((high - low) / 0.8, 6))}
        if best is not None and best[1] > 0 and best[0] >= 0.1:
            out["ridge"] = best[3]
        return out

    def size(self, props, rings):
        """How high a building is and what roof it has, from the best there is: the survey, the map, or a guess.
        `shown` is its height for a drawing that only has flat roofs."""
        outline = rings[0][:-1] if np.allclose(rings[0][0], rings[0][-1]) else rings[0]
        size = self.measure(outline) if self.surface is not None and len(outline) > 2 else None
        size = size or tagged_size(props) or {"source": "guess", "top": float(building_height(outline * self.cell))}
        if self.cell > 1:
            size["pitched"] = False
        size["shown"] = size.get("top") or size.get("total") or size["eaves"] + size.get("rise", 0) / 2
        return size

    # ----- For Eardstapa -----
    def ground_meshes(self):
        a = self.ground[::self.mesh, ::self.mesh]
        n = a.shape[0]
        south, east = np.gradient(a, self.mesh * self.cell)
        normal = np.stack([-east, south, np.ones_like(a)], -1)
        normal /= np.linalg.norm(normal, axis=-1, keepdims=True)
        side = np.arange(n) * self.mesh - self.half
        x, y = np.meshgrid(side, -side)
        points = np.stack([x, y, a], -1)
        edges = np.linspace(0, n - 1, self.tiles + 1).astype(int)
        for r0, r1 in zip(edges, edges[1:]):
            for c0, c1 in zip(edges, edges[1:]):
                p, q = points[r0:r1 + 1, c0:c1 + 1], normal[r0:r1 + 1, c0:c1 + 1]
                at = np.arange(p.shape[0] * p.shape[1]).reshape(p.shape[:2])
                nw, ne, sw, se = (v.ravel() for v in (at[:-1, :-1], at[:-1, 1:], at[1:, :-1], at[1:, 1:]))
                m = Mesh("ground", COLOURS["ground"], self.cell)
                m.add(p.reshape(-1, 3), np.concatenate([np.stack([nw, ne, se], 1), np.stack([nw, se, sw], 1)]), q.reshape(-1, 3))
                yield m

    def strip(self, mesh, line, width, lift):
        """A road or stream lying on the ground: cut into short pieces, each a little longer than it is, for the bends.
        width in metres, lift in metres; in a coarse place nothing is drawn narrower than 4 m, or it would flicker from afar."""
        width = max(width, 4 if self.cell > 1 else 0) / self.cell
        for a, b in zip(line, line[1:]):
            long = float(np.hypot(*(b - a)))
            if long < 0.01 or not (np.all(np.abs(a) < self.half) or np.all(np.abs(b) < self.half)):
                continue
            along = (b - a) / long
            across = np.array([-along[1], along[0]]) * width / 2
            s = np.linspace(-width / 4, long + width / 4, max(2, int(math.ceil(long / (self.mesh / 2))) + 1))
            middle = a + s[:, None] * along
            columns = np.stack([middle + across * k for k in (-1, 0, 1)], 1).reshape(-1, 2)
            z = self.height(columns[:, 0], columns[:, 1], self.mesh) + lift
            i = (np.arange(len(s) - 1)[:, None] * 3 + np.array([0, 1])).ravel()
            mesh.add(np.column_stack([columns, z]), np.concatenate([np.stack([i, i + 1, i + 4], 1), np.stack([i, i + 4, i + 3], 1)]), (0, 0, 1))

    @staticmethod
    def flat(rings):
        rings = [r[:-1] if np.allclose(r[0], r[-1]) else r for r in rings]
        rings = [r for r in rings if len(r) > 2]
        if not rings:
            return None, None
        all_points = np.concatenate(rings)
        return all_points, mapbox_earcut.triangulate_float64(all_points, np.cumsum([len(r) for r in rings]).astype(np.uint32)).astype(int)

    @staticmethod
    def sides(ring):
        """Each side of an outline, to the nearest 10 cm, whichever way it was drawn."""
        r = [tuple(v) for v in np.round(ring[:-1] if np.allclose(ring[0], ring[-1]) else ring, 1) + 0.0]
        return [frozenset(v) for v in zip(r, r[1:] + r[:1])]

    def rows(self):
        """For each side of each building, a corner that is the same for all the buildings of its terrace."""
        first = {}
        def find(s):
            while first[s] != s:
                first[s] = s = first[first[s]]
            return s
        for kind, _, rings in self.features:
            if kind == "building":
                own = self.sides(rings[0])
                for s in own:
                    first.setdefault(s, s)
                    first[find(s)] = find(own[0])
        return {s: min(find(s)) for s in first}

    def building(self, m, rings, sides, rows, size=None):
        """Walls from the lowest ground up to the roof. For the materials (Tools/make_look.py), each point has: on a wall, windows
        along it and floors up from the ground, a number of the building's own, and a tenth of its floors; on a roof, metres
        along the ridge and down the slope, that number, and 1 if it is pitched."""
        p, t = self.flat(rings)
        if p is None or not len(t):
            return
        outline = rings[0][:-1] if np.allclose(rings[0][0], rings[0][-1]) else rings[0]
        z = self.height(p[:, 0], p[:, 1], self.mesh)
        size = size or {"source": "guess", "top": float(building_height(outline * self.cell))}
        ground, foot = float(z.mean()), float(z.min()) - 0.5
        def number_of(at): return math.sin(at[0] * 12.9898 + at[1] * 78.233) * 43758.5453 % 1
        number = number_of(outline[0])
        if number > 0.2:                            # most houses of a terrace are alike
            number = number_of(rows[self.sides(outline)[0]])
        shape = None
        if len(rings) == 1 and size.get("pitched") is not False:
            known = dict(limit=MEASURED, fill=0.6, ridge=size.get("ridge"), rise=size.get("rise")) if size.get("pitched") else {}
            shape = roof_shape(outline, np.array([sides[s] > 1 for s in self.sides(outline)]), **known)
        rise = shape[4] if shape else 0
        # A measured or mapped building has its eaves or its top; a guessed one is as high as guessed on average
        if "eaves" in size:
            eaves = size["eaves"] if shape else size["eaves"] + size.get("rise", 0) / 2
        elif "total" in size:
            eaves = max(2.2, size["total"] - rise)
        else:
            eaves = size["top"] - rise / 2
        eaves += ground
        if shape:
            along, across, middle, half, rise = shape
            def up(q): return eaves + rise * (1 - np.abs(q @ across - middle) / half)
            for way in (-1, 1):
                q, t = self.flat([one_side(outline, (outline @ across - middle) * way)])
                if q is not None and len(t):
                    down = np.abs(q @ across - middle)
                    n = np.array([*(across * way * rise), half])
                    m["roof"].add(np.column_stack([q, up(q)]), t, n / np.linalg.norm(n), np.column_stack([q @ along - (outline @ along).min(), down * math.hypot(1, rise / half), np.full(len(q), number), np.ones(len(q))]))
        else:
            m["roof"].add(np.column_stack([p, np.full(len(p), eaves)]), t, (0, 0, 1), np.column_stack([(p - p.min(0)) * self.cell, np.full(len(p), number), np.zeros(len(p))]))
        floors = max(1, round((eaves - ground) / 3))
        each = (eaves - ground) / floors
        for hole, ring in enumerate(rings):
            ring = ring[:-1] if np.allclose(ring[0], ring[-1]) else ring
            x, y = ring[:, 0], ring[:, 1]
            anticlockwise = np.dot(x, np.roll(y, -1)) - np.dot(y, np.roll(x, -1)) > 0
            for a, b in zip(ring, np.roll(ring, -1, 0)):
                d = b - a
                long = np.hypot(*d) or 1
                out = np.array([d[1], -d[0], 0]) / long
                long *= self.cell
                if anticlockwise == bool(hole):
                    out = -out
                windows = 0 if long < 1.8 else max(1, int(long / 2.7))
                def paint(along, z): return np.column_stack([along, (np.asarray(z) - ground) / each, np.full(4, number), np.full(4, floors / 10)])
                m["wall"].add([(*a, foot), (*b, foot), (*b, eaves), (*a, eaves)], [[0, 1, 2], [0, 2, 3]], out, paint([0, windows, windows, 0], [foot, foot, eaves, eaves]))
                if not shape:
                    continue
                ta, tb = a @ across - middle, b @ across - middle
                ends = [a, a + d * ta / (ta - tb), b] if ta * tb < 0 else [a, b]
                for c, e in zip(ends, ends[1:]):    # between the eaves and the roof
                    if max(up(c), up(e)) > eaves + 0.01:
                        top = [eaves, eaves, float(up(e)), float(up(c))]
                        m["wall"].add([(*c, top[0]), (*e, top[1]), (*e, top[2]), (*c, top[3])], [[0, 1, 2], [0, 2, 3]], out, paint([0] * 4, top))

    def meshes(self):
        yield from self.ground_meshes()
        m = {k: Mesh(k, COLOURS[k], self.cell) for k in ("water", "track", "road", "wall", "roof")}
        sides = collections.Counter(s for kind, _, rings in self.features if kind == "building" for s in self.sides(rings[0]))
        rows = self.rows()
        for i, (kind, props, rings) in enumerate(self.features):
            if kind in ("road", "track"):
                self.strip(m[kind], rings[0], ROAD if kind == "road" else TRACK, (0.16 if kind == "road" else 0.12) * (1 if self.cell == 1 else 4))
            elif kind == "waterway":
                self.strip(m["water"], rings[0], props.get("width") or 3, 0.08 if self.cell == 1 else 0.4)
            elif kind == "water":
                p, t = self.flat(rings)
                if p is not None and len(t) and i in self.levels:
                    m["water"].add(np.column_stack([p, np.full(len(p), self.levels[i] - self.base + (0.1 if self.cell == 1 else 0.6))]), t, (0, 0, 1))
            elif kind == "building" and np.all(np.abs(rings[0]) < self.half):   # or part of it would hang over the edge
                self.building(m, rings, sides, rows, self.sizes.get(i))
        yield from (v for v in m.values() if v.count)

    def save_place(self, folder, name, credits):
        os.makedirs(os.path.join(folder, "landscape"), exist_ok=True)
        meshes = list(self.meshes())
        grid, cm = self.ground[::self.mesh, ::self.mesh].astype("<f4"), 100 * self.cell
        trees = np.column_stack([self.trees[:, 0] * cm, self.trees[:, 1] * -cm, self.height(self.trees[:, 0], self.trees[:, 1], self.mesh) * 100, self.trees[:, 2] * 100, self.trees[:, 3] * 100])
        with open(os.path.join(folder, "place.bin"), "wb") as f:
            f.write(b"HARISWD2")
            f.write(struct.pack("<2dI2f", self.place.lat, self.place.lng, grid.shape[0], self.mesh * cm, -self.half * cm))
            f.write((grid * 100).astype("<f4").tobytes())
            f.write(struct.pack("<I", len(trees)) + trees.astype("<f4").tobytes())
            f.write(struct.pack("<I", len(meshes)))
            for m in meshes:
                f.write(m.bytes())
        # Unreal reads 32768 as height 0, and 128 steps as a metre when the landscape's Z scale is 100
        steps = np.clip(np.round(self.ground * 128 + 32768), 0, 65535).astype(np.uint16)
        Image.fromarray(steps).save(os.path.join(folder, "landscape", "height.png"))
        layers = {k: self.masks[k] for k in ("road", "track", "water")}
        used = np.max(np.stack(list(layers.values())), 0)
        layers["wood"] = np.where((self.canopy >= 3) & (used == 0), 255, 0).astype(np.uint8)
        layers["grass"] = 255 - np.maximum(used, layers["wood"])
        for k, v in layers.items():
            Image.fromarray(v.astype(np.uint8)).save(os.path.join(folder, "landscape", k + ".png"))
        about = {"name": name, "centre": {"lat": self.place.lat, "lng": self.place.lng}, "centreAboveSea": round(self.base, 2), "credits": credits,
                 "across": round((SIZE - 1) * self.cell / 1000, 2), "cell": self.cell,
                 "landscape": {"size": [SIZE, SIZE], "scale": [cm, cm, 100], "location": [-self.half * cm, -self.half * cm, 0]},
                 "triangles": int(sum(len(c) for m in meshes for c in m.corners)), "trees": len(trees), "buildings": self.building_counts()}
        with open(os.path.join(folder, "place.json"), "w", encoding="utf-8") as f:
            json.dump(about, f, indent=1, ensure_ascii=False)
        return about

    def building_counts(self):
        """How many buildings got their height from the survey, from the map and from a guess, and why there was no survey."""
        counts = collections.Counter(s["source"] for s in self.sizes.values())
        out = {k: counts.get(k, 0) for k in ("survey", "map", "guess")}
        if any(self.shift):
            out["moved"] = list(self.shift)     # the survey, metres east and north, to lie on the map's outlines
        if out["survey"]:
            out["sloping"] = sum(1 for s in self.sizes.values() if s["source"] == "survey" and s.get("pitched"))     # of the measured
        if self.no_survey:
            out["noSurvey"] = self.no_survey
        return out

    # ----- For the browser -----
    def save_sketch(self, path, credits):
        a = self.ground[::SKETCH, ::SKETCH]
        trees = np.round(self.trees[:, :3] * (self.cell, self.cell, 1)).astype(int)
        with open(path, "w", encoding="utf-8", newline="\n") as f:
            json.dump({"centre": {"lat": self.place.lat, "lng": self.place.lng}, "note": "Made by tools/world/make_world.py. Heights in decimetres above the ground at the centre, "
                       "row by row from the north-west; trees as x, y, height in metres, x, y, height...", "credits": credits, "step": SKETCH * self.cell, "size": a.shape[0],
                       "heights": np.round(a * 10).astype(int).ravel().tolist(), "trees": trees.ravel().tolist()}, f, separators=(",", ":"), ensure_ascii=False)


def link(path, heights):
    """Names the heights file in the terrain file, where the browser looks for it, leaving the rest as it is."""
    with open(path, encoding="utf-8") as f:
        text = f.read()
    text = re.sub(r'"heights":\s*"[^"]*",\s*', "", text)
    text, n = re.subn(r'("haris":\s*\{)', r'\1"heights": %s, ' % json.dumps(heights), text, count=1)
    if not n:
        sys.exit("No \"haris\" block in " + path)
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("terrain", help="a file made by tools/terrain/make_terrain.py")
    p.add_argument("--centre", metavar="LAT,LNG", help="middle of the 2 km square (default: the middle of the file)")
    p.add_argument("--out", help="folder for Eardstapa's files (default local-data/world/<name>)")
    p.add_argument("--no-sketch", action="store_true", help="leave the browser's files alone")
    p.add_argument("--no-survey", action="store_true", help="don't ask the laser survey for the buildings' heights")
    p.add_argument("--surface", metavar="FILE", help="a surface model (GeoTIFF) to measure the buildings by, instead of asking the survey")
    a = p.parse_args()
    with open(a.terrain, encoding="utf-8") as f:
        geo = json.load(f)
    w, s, e, n = geo["bbox"]
    centre = tuple(float(v) for v in a.centre.split(",")) if a.centre else (round((s + n) / 2, 6), round((w + e) / 2, 6))
    name = os.path.splitext(os.path.basename(a.terrain))[0]
    credits = [geo.get("haris", {}).get("attribution", "Map data © OpenStreetMap contributors (ODbL)"), CREDITS["ground"], CREDITS["trees"]]
    b = Builder(geo, centre, a.surface or not a.no_survey)
    if b.surface is not None:
        credits.append(survey.CREDIT)
    out = a.out or os.path.join(ROOT, "local-data", "world", name)
    about = b.save_place(out, name, credits)
    print("%s: ground from %.1f to %.1f m above the sea, %d trees, %d triangles" % (name, b.ground.min() + b.base, b.ground.max() + b.base, about["trees"], about["triangles"]))
    c = about["buildings"]
    print("Buildings: %d measured by the survey, %d as the map says, %d guessed%s" % (c["survey"], c["map"], c["guess"], " (no survey: %s)" % c["noSurvey"] if "noSurvey" in c else ""))
    print("Wrote", out)
    if not a.no_sketch:
        path = a.terrain.replace(".geojson", ".heights.json")
        b.save_sketch(path, credits)
        link(a.terrain, os.path.basename(path))
        print("Wrote", path, "%.0f KB" % (os.path.getsize(path) / 1024))


if __name__ == "__main__":
    main()

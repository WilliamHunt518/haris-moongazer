#!/usr/bin/env python3
"""Checks make_world.py without downloading anything: a made-up hill with a wood, a road, a lake with an island, and a house.

Reads place.bin back the way Eardstapa does (unreal/Eardstapa/Source/Eardstapa/Place.cpp).

    pip install numpy pillow mapbox_earcut
    python3 tools/world/check_world.py
"""
import json
import os
import struct
import sys
import tempfile

import numpy as np
from PIL import Image

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import make_world as mw  # noqa: E402

LAT, LNG = 51.0, -1.4
failed = []


def check(what, ok, saw=""):
    print("  ok  " if ok else "FAILED", what, "" if ok else saw)
    if not ok:
        failed.append(what)


def at(x, y):
    p = mw.Place(LAT, LNG)
    return [LNG + x / p.k, LAT + y / mw.METRES]


def feature(kind, points, holes=(), **more):
    line = kind in ("road", "track", "waterway")
    rings = [[at(*p) for p in points]] + [[at(*p) for p in h] for h in holes]
    return {"type": "Feature", "properties": {"class": kind, **more},
            "geometry": {"type": "LineString" if line else "Polygon", "coordinates": rings[0] if line else rings}}


def square(x, y, half):
    return [(x - half, y - half), (x + half, y - half), (x + half, y + half), (x - half, y + half), (x - half, y - half)]


def read(path):
    with open(path, "rb") as f:
        data = f.read()
    at = 0

    def take(form):
        nonlocal at
        v = struct.unpack_from("<" + form, data, at)
        at += struct.calcsize("<" + form)
        return v if len(v) > 1 else v[0]

    def numbers(kind, count):
        nonlocal at
        v = np.frombuffer(data, kind, count, at)
        at += v.nbytes
        return v
    out = {"magic": take("8s"), "lat": take("d"), "lng": take("d"), "side": take("I"), "step": take("f"), "edge": take("f")}
    out["heights"] = numbers("<f4", out["side"] ** 2).reshape(out["side"], -1)
    out["trees"] = numbers("<f4", take("I") * 5).reshape(-1, 5)
    out["sections"] = []
    for _ in range(take("I")):
        name = take("%ds" % take("I")).decode()
        colour, points, corners = take("3f"), take("I"), take("I")
        out["sections"].append((name, colour, numbers("<f4", points * 3).reshape(-1, 3).astype(float), numbers("<f4", points * 3).reshape(-1, 3), numbers("<f4", points * 4).reshape(-1, 4), numbers("<i4", corners).reshape(-1, 3)))
    out["left"] = len(data) - at
    return out


# A hill 100 m to the east and 200 m to the north of the centre, and a wood in the south-west
mw.ground_heights = lambda place, x, y: 50 + 30 * np.exp(-((x - 100) ** 2 + (y - 200) ** 2) / 300 ** 2)
mw.canopy_heights = lambda place, x, y: np.where((x < -300) & (x > -400) & (y < -300) & (y > -400), 15.0, 0.0)
geo = {"features": [feature("road", [(-900, 200), (100, 200), (100, -900)]),
                    feature("track", [(-350, -500), (-350, -200)]),
                    feature("water", square(500, -500, 80), [square(500, -500, 20)]),
                    feature("building", list(reversed(square(0, 0, 6)))), feature("building", square(40, 0, 6)), feature("building", square(40, 100, 15)),
                    # two of a terrace, each deeper than it is wide
                    feature("building", [(-50, 0), (-45, 0), (-45, 9), (-50, 9), (-50, 0)]), feature("building", [(-45, 0), (-40, 0), (-40, 9), (-45, 9), (-45, 0)]),
                    feature("building", square(5000, 0, 6)), feature("building", square(1008, 0, 6))]}

with tempfile.TemporaryDirectory() as folder:
    b = mw.Builder(geo, (LAT, LNG))
    about = b.save_place(folder, "Made up", ["nobody"])
    b.save_sketch(os.path.join(folder, "sketch.json"), ["nobody"])
    place = read(os.path.join(folder, "place.bin"))
    with open(os.path.join(folder, "sketch.json")) as f:
        sketch = json.load(f)
    height = np.asarray(Image.open(os.path.join(folder, "landscape", "height.png"))).astype(int)

names = [s[0] for s in place["sections"]]
check("the whole file is read, with nothing left over", place["magic"] == b"HARISWD2" and place["left"] == 0, place["left"])
check("everything is in it once, and the ground in pieces", sorted(set(names)) == ["ground", "road", "roof", "track", "wall", "water"] and names.count("ground") == mw.TILES ** 2, names)
inside = all(t.min() >= 0 and t.max() < len(p) for _, _, p, _, _, t in place["sections"])
check("every corner is a point that exists", inside)
seen = [np.einsum("ij,ij->i", np.cross(p[t[:, 1]] - p[t[:, 0]], p[t[:, 2]] - p[t[:, 0]]), n[t[:, 0]]).max() for _, _, p, n, _, t in place["sections"]]
check("every triangle can be seen from the side it faces", max(seen) <= 1e-3, list(zip(names, seen)))
by = {s[0]: s for s in place["sections"]}


def ground(x, y):       # Place.cpp, APlace::GroundAt, with x and y in Unreal's centimetres
    c, r = (x - place["edge"]) / place["step"], (y - place["edge"]) / place["step"]
    j, i, h = min(int(c), place["side"] - 2), min(int(r), place["side"] - 2), place["heights"]
    c, r = c - j, r - i
    nw, ne, sw, se = h[i, j], h[i, j + 1], h[i + 1, j], h[i + 1, j + 1]
    return nw + (ne - nw) * c + (se - ne) * r if c > r else nw + (sw - nw) * r + (se - sw) * c


hill = 30 * (1 - np.exp(-(100 ** 2 + 200 ** 2) / 300 ** 2))
check("the hill is east and north, which is -Y in Unreal", abs(ground(10000, -20000) / 100 - hill) < 0.1, (ground(10000, -20000), hill))
above = [p[2] - ground(p[0], p[1]) for p in by["road"][2]]
check("the road lies just above the ground all the way", 10 < min(above) and max(above) < 22, (min(above), max(above)))
roof, kind = by["roof"][2] / 100, by["roof"][4]
check("no house outside", np.abs(roof[:, :2]).max() < 200)
house, large, terrace = (np.hypot(*(roof[:, :2] - at).T) < r for at, r in (((0, 0), 10), ((40, -100), 22), ((-45, -4.5), 8)))
check("a house has a pitched roof as high as it should be on average", np.all(kind[house, 3] == 1) and abs(np.ptp(roof[house, 2]) - 4) < 0.01 and abs(np.mean([roof[house, 2].min(), roof[house, 2].max()]) - 7 - ground(0, 0) / 100) < 0.2, roof[house])
check("a large building has a flat one", np.all(kind[large, 3] == 0) and np.ptp(roof[large, 2]) < 0.01)
top = roof[terrace & (roof[:, 2] > roof[terrace, 2].min() + 0.5)]
check("the ridge of a terrace runs from neighbour to neighbour", len(top) and np.allclose(top[:, 1], -4.5) and np.isclose(np.ptp(top[:, 0]), 10), top)
wall, facing, paint = by["wall"][2] / 100, by["wall"][3], by["wall"][4]
own = np.hypot(*wall[:, :2].T) < 10
check("walls face outwards, whichever way the outline was drawn", np.all(np.einsum("ij,ij->i", wall[own, :2], facing[own, :2]) > 0))
check("walls reach up to the ridge", abs(wall[own, 2].max() - roof[house, 2].max()) < 0.01)
check("walls have whole windows and floors", np.all(paint[own, 0] % 1 == 0) and paint[own, 0].max() == 4 and np.allclose(paint[own, 3], 0.2))
p, t = by["water"][2], by["water"][5]
area = np.abs(np.cross(p[t[:, 1]] - p[t[:, 0]], p[t[:, 2]] - p[t[:, 0]])[:, 2]).sum() / 2 / 1e4
check("the lake has its island", abs(area - (160 ** 2 - 40 ** 2)) < 1, area)
trees = place["trees"] / 100
check("trees stand in the wood, with a gap for the track", len(trees) > 100 and np.all((trees[:, 0] < -299) & (trees[:, 1] > 299)) and np.abs(trees[:, 0] + 350).min() > 0.9, np.abs(trees[:, 0] + 350).min())
check("the landscape's heights match", abs((height[1008 - 200, 1008 + 100] - 32768) / 128 - hill) < 0.02 and height[1008, 1008] == 32768)
i = sketch["size"] // 2
check("so do the browser's", sketch["heights"][i * sketch["size"] + i] == 0 and abs(max(sketch["heights"]) / 10 - hill) < 0.3 and len(sketch["trees"]) == 3 * len(trees))
check("the summary counts", about["trees"] == len(trees) and about["triangles"] == sum(len(s[5]) for s in place["sections"]))

print("All passed" if not failed else "%d failed" % len(failed))
sys.exit(bool(failed))

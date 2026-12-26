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
mw.ground_heights = lambda place, x, y, zoom=None: 50 + 30 * np.exp(-((x - 100) ** 2 + (y - 200) ** 2) / 300 ** 2)
mw.canopy_heights = lambda place, x, y, cell=1: np.where((x < -300) & (x > -400) & (y < -300) & (y > -400), 15.0, 0.0)
geo = {"features": [feature("road", [(-900, 200), (100, 200), (100, -900)]),
                    feature("track", [(-350, -500), (-350, -200)]),
                    feature("water", square(500, -500, 80), [square(500, -500, 20)]),
                    feature("building", list(reversed(square(0, 0, 6)))), feature("building", square(40, 0, 6)), feature("building", square(40, 100, 15)),
                    # two of a terrace, each deeper than it is wide
                    feature("building", [(-50, 0), (-45, 0), (-45, 9), (-50, 9), (-50, 0)]), feature("building", [(-45, 0), (-40, 0), (-40, 9), (-45, 9), (-45, 0)]),
                    feature("building", square(5000, 0, 6)), feature("building", square(1008, 0, 6))]}

with tempfile.TemporaryDirectory() as folder:
    b = mw.Builder(geo, (LAT, LNG), surface=False)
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


# ----- The same place with a laser survey of its roofs, and a map that knows the floors of one building -----
def surveyed(place, x, y, cache=None):
    """The ground, with: on the first house a roof whose ridge runs east-west, eaves at 5 m and ridge at 8 m, and a tree
    reaching over one corner; on the second a flat roof at 9 m; a car beside it; nothing where the large building is, as if
    it was built later; and nothing measured at all around the terrace."""
    s = mw.ground_heights(place, x, y)
    first = (np.abs(x) <= 6) & (np.abs(y) <= 6)
    s = np.where(first, s + 5 + 3 * (1 - np.abs(y) / 6), s)
    s = np.where(first & (x > 3) & (y > 3), s + 14, s)
    s = np.where((np.abs(x - 40) <= 6) & (np.abs(y) <= 6), s + 9, s)
    s = np.where((np.abs(x - 50) <= 1) & (np.abs(y) <= 2), s + 1.5, s)
    return np.where((np.abs(x + 45) < 30) & (np.abs(y - 4) < 30), np.nan, s)


mw.survey.surface_heights = surveyed
for f in geo["features"]:
    f["properties"] = {k: v for k, v in f["properties"].items() if not k.startswith("built")}
geo["features"][7]["properties"].update(levels=4, roofShape="flat")         # the second house of the terrace
with tempfile.TemporaryDirectory() as folder:
    b = mw.Builder(geo, (LAT, LNG))
    about = b.save_place(folder, "Made up", ["nobody"])
    place = read(os.path.join(folder, "place.bin"))
by = {s[0]: s for s in place["sections"]}
roof, kind = by["roof"][2] / 100, by["roof"][4]
house, second, large = (np.hypot(*(roof[:, :2] - at).T) < r for at, r in (((0, 0), 10), ((40, 0), 10), ((40, -100), 22)))
mapped, guessed = ((np.abs(roof[:, 0] - x) < 1) & (np.abs(roof[:, 1] + 4.5) < 5) for x in (-40, -50))      # the far sides of the terrace's two houses
check("the survey is used where it has something", about["buildings"] == {"survey": 2, "map": 1, "guess": 3, "sloping": 1}, about["buildings"])
low, high = roof[house, 2].min() - ground(0, 0) / 100, roof[house, 2].max() - ground(0, 0) / 100
check("a measured house has its eaves and ridge where the survey saw them, tree or no tree", np.all(kind[house, 3] == 1) and abs(low - 5) < 0.6 and abs(high - 8) < 0.6, (low, high))
top = roof[house & (roof[:, 2] > roof[house, 2].max() - 0.1)]
check("and its ridge runs the way it was seen to", np.allclose(top[:, 1], 0, atol=0.01) and np.isclose(np.ptp(top[:, 0]), 12), top)
check("a measured flat roof is flat, at its height above the ground and not the car's", np.all(kind[second, 3] == 0) and abs(roof[second, 2].mean() - ground(4000, 0) / 100 - 9) < 0.3, roof[second, 2].mean() - ground(4000, 0) / 100)
check("a building that the survey didn't see is guessed as before", abs(roof[large, 2].mean() - ground(4000, -10000) / 100 - 10) < 0.3)
check("where nothing was measured the map's floors count", mapped.sum() >= 2 and np.all(kind[mapped, 3] == 0) and abs(roof[mapped, 2].mean() - ground(-4250, -450) / 100 - 12) < 0.3, roof[mapped, 2].mean())
check("and without them, the guess", guessed.sum() >= 2 and np.all(kind[guessed, 3] == 1))
props = geo["features"][3]["properties"]
check("each building's height is written for the browser", props.get("builtFrom") == "survey" and abs(props.get("builtHeight", 0) - 6.5) < 0.6, props)

# A roof with four slopes, which no single ridge fits, keeps its slopes; a level one with a little on it stays flat
at = np.arange(mw.SIZE) - b.half
x, y = np.meshgrid(at, -at)
first = (np.abs(x) <= 6) & (np.abs(y) <= 6)
square = np.array([(-6, -6), (6, -6), (6, 6), (-6, 6)], float)
lie, was = b.ground + b.base, b.surface
b.surface = np.where(first, lie + 5 + 3 * (1 - np.maximum(np.abs(x), np.abs(y)) / 6), lie)
hipped = b.measure(square)
check("a measured roof with four slopes keeps its slopes", hipped["pitched"] and abs(hipped["eaves"] - 5) < 0.8 and 1.5 < hipped["rise"] < 3.5, hipped)
b.surface = np.where(first, lie + 6 + 0.4 * ((x + y) % 2), lie)
level = b.measure(square)
check("and a level one is flat", not level["pitched"] and abs(level["top"] - 6.2) < 0.4, level)
# A survey that lies 2 m east and 1 m south of the map is moved back, and the house measures as before
b.surface = np.full_like(was, np.nan)
b.surface[1:, 2:] = was[:-1, :-2]
moved = b.line_up()
again = b.measure(square)
check("a survey that lies beside the map is moved onto it", moved == (-2, 1) and again["pitched"] and abs(again["eaves"] - 5) < 0.6 and abs(again["rise"] - 3) < 0.6, (moved, again))
b.surface = was

# ----- The same map as a place ten times as large: 20 km across -----
with tempfile.TemporaryDirectory() as folder:
    b = mw.Builder(geo, (LAT, LNG), cell=10)
    about = b.save_place(folder, "Made up", ["nobody"])
    place = read(os.path.join(folder, "place.bin"))
by = {s[0]: s for s in place["sections"]}
check("a large place reads the same way, with its posts 20 m apart over 20 km", place["left"] == 0 and place["step"] == 2000 and place["edge"] == -1008000 and place["side"] == 1009 and about["across"] == 20.16, (place["step"], place["edge"], place["side"]))
check("its hill is where it was", abs(ground(10000, -20000) / 100 - hill) < 0.5, ground(10000, -20000))
above = [p[2] - ground(p[0], p[1]) for p in by["road"][2]]
check("its road lies on the ground, wide enough to see", 20 < min(above) and max(above) < 120 and abs(np.ptp(by["road"][2][:3, 1]) - 600) < 1, (min(above), max(above)))
roof = by["roof"][2] / 100
check("its buildings are blocks of their own size, where they are", np.all(by["roof"][4][:, 3] == 0) and abs(np.ptp(roof[np.hypot(*roof[:, :2].T) < 10, 0]) - 12) < 0.01, roof[:8])
trees = place["trees"] / 100
check("a few wide trees stand for the wood", 2 <= len(trees) <= 9 and np.all((trees[:, 0] < -280) & (trees[:, 1] > 280) & (trees[:, 4] > 20)), trees)
check("and the survey isn't asked", about["buildings"]["survey"] == 0)


def refuse(*a):
    raise mw.survey.NoSurvey("asked too much")


mw.survey.surface_heights = refuse
b = mw.Builder(geo, (LAT, LNG))
check("a survey that refuses leaves guesses, and says why", b.building_counts() == {"survey": 0, "map": 1, "guess": 5, "noSurvey": "asked too much"}, b.building_counts())

print("All passed" if not failed else "%d failed" % len(failed))
sys.exit(bool(failed))

#!/usr/bin/env python3
"""Checks make_place.py without downloading anything: a made-up answer from OpenStreetMap with a pond in the middle of
the place, a road and a house, on the made-up hill of check_world.py.

    pip install numpy pillow mapbox_earcut
    python3 tools/world/check_place.py
"""
import contextlib
import io
import json
import math
import os
import sys
import tempfile

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import make_place as mp  # noqa: E402
import make_world as mw  # noqa: E402

LAT, LNG = 51.0, -1.4
K = mw.METRES * math.cos(math.radians(LAT))
failed = []


def check(what, ok, saw=""):
    print("  ok  " if ok else "FAILED", what, "" if ok else saw)
    if not ok:
        failed.append(what)


def way(number, tags, points):
    return {"type": "way", "id": number, "tags": tags, "geometry": [{"lat": LAT + y / mw.METRES, "lon": LNG + x / K} for x, y in points]}


def square(x, y, half):
    return [(x - half, y - half), (x + half, y - half), (x + half, y + half), (x - half, y + half), (x - half, y - half)]


def metres(p):
    return (p["lng"] - LNG) * K, (p["lat"] - LAT) * mw.METRES


def run(folder, *args):
    """What make_place.py printed, and how it ended: None, or what it said as it gave up."""
    said, old = io.StringIO(), sys.argv
    sys.argv = ["make_place.py", *args, "--web", os.path.join(folder, "web"), "--places", os.path.join(folder, "places")]
    try:
        with contextlib.redirect_stdout(said):
            mp.main()
        return said.getvalue(), None
    except SystemExit as e:
        return said.getvalue(), e.code
    finally:
        sys.argv = old


mw.ground_heights = lambda place, x, y: 50 + 30 * np.exp(-((x - 100) ** 2 + (y - 200) ** 2) / 300 ** 2)
mw.canopy_heights = lambda place, x, y: np.where((x < -300) & (x > -400) & (y < -300) & (y > -400), 15.0, 0.0)
osm = {"elements": [way(1, {"natural": "water"}, square(0, 0, 60)), way(2, {"highway": "residential"}, [(-900, 200), (900, 200)]),
                    way(3, {"building": "yes"}, square(100, 0, 8))]}

with tempfile.TemporaryDirectory() as folder:
    web = os.path.join(folder, "web")
    os.makedirs(os.path.join(web, "scenarios"))
    os.makedirs(os.path.join(web, "terrain"))
    with open(os.path.join(web, "terrain", "Common.geojson"), "w") as f:
        f.write("{}")
    with open(os.path.join(folder, "osm.json"), "w") as f:
        json.dump(osm, f)
    at = ["--at", "%f,%f" % (LAT, LNG), "--osm", os.path.join(folder, "osm.json"), "--no-survey"]

    said, ended = run(folder, "Made-up_1", *at)
    lines = said.strip().split("\n")
    check("it builds, saying each step and then the result", ended is None and [s[:5] for s in lines] == ["[1/4]", "[2/4]", "[3/4]", "[4/4]", "DONE "], (lines, ended))
    result = json.loads(lines[-1][5:]) if lines[-1].startswith("DONE ") else {}
    there = [os.path.exists(os.path.join(folder, p)) for p in ("places/Made-up_1/place.bin", "places/Made-up_1/place.json", "web/terrain/places/Made-up_1.geojson",
             "web/terrain/places/Made-up_1.heights.json", "web/terrain/places/Made-up_1.png", "web/terrain/places/Made-up_1.about.json", "web/scenarios/Place_Made-up_1.json")]
    check("every file is where HARIS and Eardstapa look for it", all(there), there)
    check("the result names them and counts what was found", result.get("scenario") == "Place_Made-up_1.json" and result.get("terrain") == "terrain/places/Made-up_1.geojson"
          and result.get("buildings") == 1 and result.get("roads") == 1 and result.get("trees", 0) > 100 and (result.get("lowest"), result.get("highest")) == (50, 80), result)
    with open(os.path.join(web, "terrain", "places", "Made-up_1.geojson")) as f:
        geo = json.load(f)
    check("the terrain file names its heights", geo["haris"].get("heights") == "Made-up_1.heights.json")
    with open(os.path.join(web, "scenarios", "Place_Made-up_1.json")) as f:
        first = json.load(f)
    hub = metres(first["hub"])
    check("the hub is beside the pond, not in it", 60 < max(abs(hub[0]), abs(hub[1])) < 70, hub)
    check("the scenario uses the place", first["terrain"]["file"] == result.get("terrain") and len(first["agents"]) == mp.DRONES)
    spots = [metres(t) for t in first["targets"]]
    dry = all(max(abs(x), abs(y)) > 60 and max(abs(x - 100), abs(y)) > 8 for x, y in spots)
    apart = min(math.hypot(a[0] - b[0], a[1] - b[1]) for i, a in enumerate(spots) for b in spots[:i])
    check("eight targets, on dry open ground, apart and within the place", len(spots) == mp.TARGETS and dry and apart >= 149 and all(max(abs(x), abs(y)) < 950 for x, y in spots), spots)
    check("every target has its two images", all(os.path.isfile(os.path.join(mw.ROOT, "server", "web", "images", t[k])) for t in first["targets"] for k in ("lowRes", "highRes")))

    run(folder, "Made-up_1", *at)
    with open(os.path.join(web, "scenarios", "Place_Made-up_1.json")) as f:
        check("building it again gives the same scenario", json.load(f) == first)
    said, ended = run(folder, "Bare", *at, "--no-scenario")
    check("--no-scenario leaves the scenario out", ended is None and '"scenario"' not in said and not os.path.exists(os.path.join(web, "scenarios", "Place_Bare.json")), said)
    for name, why in (("../up", "a name that would leave the folder"), ("9lives", "a name that starts with a digit"), ("Common", "the name of a place that comes with HARIS")):
        said, ended = run(folder, name, *at)
        check("refuses " + why, isinstance(ended, str) and "DONE" not in said, ended)
    said, ended = run(folder, "Pole", "--at", "89,0", "--osm", os.path.join(folder, "osm.json"), "--no-survey")
    check("refuses a point off the map", isinstance(ended, str), ended)

print("All passed" if not failed else "%d failed" % len(failed))
sys.exit(bool(failed))

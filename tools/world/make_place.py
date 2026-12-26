#!/usr/bin/env python3
"""Builds a place for Eardstapa from nothing but a point on the map: one command, about half a minute.

    pip install -r tools/world/requirements.txt
    python3 tools/world/make_place.py Keswick --at 54.599,-3.139

It takes the 2 km square around that point and

  1. asks OpenStreetMap for its roads, tracks, buildings and water (tools/terrain/make_terrain.py),
  2. downloads the heights of the ground and of the trees, and builds the place (tools/world/make_world.py),
  3. writes a scenario with five drones at the point, to fly there straight away.

It writes, under the names that Eardstapa and HARIS look for:

  server/web/terrain/places/Keswick.geojson        roads and water, for ground vehicles and boats (docs/terrain.md)
  server/web/terrain/places/Keswick.heights.json   hills and trees for the camera sketch in the browser
  server/web/terrain/places/Keswick.png            a picture of the place from above, to check it by
  local-data/world/Keswick/                        the place for Eardstapa (unreal/README.md)
  server/web/scenarios/Place_Keswick.json          the scenario; --no-scenario leaves it out

None of these belong in the repository (.gitignore). Building a place again under the same name replaces it, and
the scenario with it: copy the scenario under another name before changing it by hand.

HARIS runs this itself when a place is built from the "Build a place" page (docs/places.md), and reads the lines that
start with "[" for its progress bar and the last line, "DONE" and a JSON object, for the result.

Options:
    --at LAT,LNG      the middle of the place
    --across KM       how large: 2 (the default: everything in it), or 4, 10 or 20 at coarser detail, for fast aircraft
    --no-scenario     don't write the scenario
    --osm FILE        read a saved Overpass answer instead of asking OpenStreetMap
    --no-survey       don't ask the Environment Agency's laser survey for the buildings' heights (England only)
    --surface FILE    measure the buildings by this surface model (a GeoTIFF) instead of asking the survey
    --overpass URLS   Overpass servers to try in turn, comma separated
    --web FOLDER      HARIS's web folder (default server/web)
    --places FOLDER   where Eardstapa's places are kept (default local-data/world)

The credits of make_world.py apply, and are written into the files. CHECK THE RESULT before relying on it.
"""
import argparse
import json
import math
import os
import random
import re
import sys

import numpy as np
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
sys.path.insert(0, os.path.join(HERE, "..", "terrain"))
import make_terrain as mt  # noqa: E402
import make_world as mw  # noqa: E402

# The last has Europe only
OVERPASS = mt.DEFAULT_OVERPASS + ",https://overpass.private.coffee/api/interpreter,https://ovp.dresel.systems/api/interpreter"
MARGIN = 60             # metres of map beyond the edge of the place, so that roads don't stop short of it
DRONES, TARGETS = 5, 8
# The scans of the resolution study, for when no companion answers (docs/companion.md)
IMAGES = [("T%d" % i, True) for i in range(1, 8)] + [("NT%d" % i, False) for i in range(1, 6)]
STEPS = 4
SIZES = (2, 4, 10, 20)  # kilometres across; a place has the same number of cells whatever its size
MOST_BUILDINGS = 40000  # in a coarse place; the largest are kept


def step(n, text):
    print("[%d/%d] %s" % (n, STEPS, text), flush=True)


def good_name(name):
    """A name is part of file names here and in Eardstapa, and of a web address."""
    return bool(re.fullmatch(r"[A-Za-z][A-Za-z0-9_-]{0,39}", name))


def box(lat, lng, half):
    """S, W, N, E of the square that reaches `half` metres from the point."""
    dlat, dlng = half / mw.METRES, half / (mw.METRES * math.cos(math.radians(lat)))
    return lat - dlat, lng - dlng, lat + dlat, lng + dlng


def clear_ground(b, trees=True):
    """Where something can stand: not in water, not in a building and, if asked, not under trees."""
    clear = (b.masks["water"] == 0) & (b.masks["building"] == 0)
    return clear & (b.canopy < 3) if trees else clear


def nearest(clear, x, y, half):
    """The clear cell nearest to x, y, both in cells from the centre; x, y itself if there is none."""
    rows, cols = np.nonzero(clear)
    if not len(rows):
        return x, y
    i = np.argmin((cols - half - x) ** 2 + (half - rows - y) ** 2)
    return float(cols[i] - half), float(half - rows[i])


def scenario(b, name, terrain):
    """Five drones around a hub near the middle, and targets on open ground within reach, the same each time for a name.
    In metres from the centre here; the builder's own grid is in cells of b.cell metres."""
    place, cell, half = b.place, b.cell, b.half * b.cell

    def at(x, y):
        return {"lat": round(place.lat + y / mw.METRES, 7), "lng": round(place.lng + x / place.k, 7)}
    hx, hy = (v * cell for v in nearest(clear_ground(b), 0, 0, b.half))
    agents = [at(hx + (i - (DRONES - 1) / 2) * 15, hy - 20) for i in range(DRONES)]
    rng = random.Random(name)
    clear, placed, targets = clear_ground(b, trees=False), [], []
    reach = min(700 * cell, half - 100 * cell)
    images = IMAGES[:]
    rng.shuffle(images)
    for _ in range(4000):
        if len(placed) == TARGETS:
            break
        angle, far = rng.uniform(0, 2 * math.pi), reach * math.sqrt(rng.uniform(0.05, 1))
        x, y = hx + far * math.sin(angle), hy + far * math.cos(angle)
        if max(abs(x), abs(y)) > half - 60 * cell or not clear[int(round(b.half - y / cell)), int(round(x / cell + b.half))]:
            continue
        if any(math.hypot(x - px, y - py) < 150 * cell for px, py in placed):
            continue
        image, real = images[len(placed)]
        placed.append((x, y))
        targets.append({**at(x, y), "type": 1, "real": real,
                        "highRes": "Complex/Complex - High Res/ComplexHigh%s.png" % image,
                        "lowRes": "Complex/Complex - Low Res/ComplexLow%s.png" % image})
    option = lambda n, on=True, toggle=True: {"name": n, "default": on, "toggleable": toggle}  # noqa: E731
    return {
        "gameId": "Place: " + name,
        "gameDescription": "Five drones at %s. Give them tasks as usual, or click a drone and press <b>Fly</b> to fly it by hand. "
                           "With Eardstapa running, the cameras and scans show this place in 3D." % name,
        "comment": "Written by tools/world/make_place.py. Building the place again replaces this file: copy it under another name before changing it.",
        "hub": at(hx, hy),
        "gameCentre": at(hx, hy),
        "uIOptions": [option("monitor"), option("editmode"), option("scans", False, False), option("reviewPanel"),
                      option("triageButtons"), option("terrain")],
        "terrain": {"file": terrain, "cellSize": 5 * cell, "speeds": {"road": 10, "track": 4, "open": 1.5, "water": 6}},
        "uncertaintyRadius": 20.0,
        "timeLimitSeconds": 900,
        "deepAllowed": False,
        "reviewPanel": True,
        "extendedUIOptions": {"predictions": True},
        "agents": agents,
        "targets": targets,
        "simSpeed": 1.0,
        "flyingHeight": 40,
        "handFlight": {"maxSpeed": 10, "minHeight": 10, "maxHeight": 120},
    }


def picture(b, path, size=1008):
    """The place from above, north at the top: hills shaded by a sun in the north-west, and what was found on them."""
    south, east = np.gradient(b.ground, float(b.cell))
    shade = np.clip(0.75 + (east - south) * 0.9, 0.35, 1.25)[..., None]
    rgb = np.full(b.ground.shape + (3,), (150, 176, 110), float)
    rgb[b.canopy >= 3] = (74, 118, 66)
    rgb *= shade
    for mask, colour in (("track", (196, 170, 120)), ("road", (250, 250, 245)), ("water", (112, 164, 214)), ("building", (150, 96, 80))):
        rgb[b.masks[mask] > 0] = colour
    Image.fromarray(np.clip(rgb, 0, 255).astype(np.uint8)).resize((size, size), Image.LANCZOS).save(path)


def fewer(osm):
    """Keeps the largest buildings of a large area, if it has more than a companion can draw."""
    def size(el):
        g = el.get("geometry") or []
        return (max(p["lat"] for p in g) - min(p["lat"] for p in g)) * (max(p["lon"] for p in g) - min(p["lon"] for p in g)) if g else 1.0
    buildings = [e for e in osm.get("elements", []) if (e.get("tags") or {}).get("building")]
    if len(buildings) > MOST_BUILDINGS:
        drop = {id(e) for e in sorted(buildings, key=size)[:len(buildings) - MOST_BUILDINGS]}
        osm["elements"] = [e for e in osm["elements"] if id(e) not in drop]


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("name", help="letters, digits, - and _, starting with a letter")
    p.add_argument("--at", metavar="LAT,LNG", required=True)
    p.add_argument("--no-scenario", action="store_true")
    p.add_argument("--osm")
    p.add_argument("--across", type=int, choices=SIZES, default=2, metavar="KM")
    p.add_argument("--no-survey", action="store_true")
    p.add_argument("--surface")
    p.add_argument("--overpass", default=OVERPASS)
    p.add_argument("--web", default=os.path.join(mw.ROOT, "server", "web"))
    p.add_argument("--places", default=os.path.join(mw.ROOT, "local-data", "world"))
    a = p.parse_args()
    if not good_name(a.name):
        sys.exit("A place's name starts with a letter and has up to 40 letters, digits, - and _")
    try:
        lat, lng = (float(v) for v in a.at.split(","))
    except ValueError:
        sys.exit("--at takes LAT,LNG, like 54.599,-3.139")
    if not (-80 <= lat <= 80 and -180 <= lng <= 180):
        sys.exit("That point is off the map: latitude from -80 to 80, longitude from -180 to 180")
    if os.path.exists(os.path.join(a.web, "terrain", a.name + ".geojson")):
        sys.exit("%s is one of the places that come with HARIS: choose another name" % a.name)
    lat, lng = round(lat, 6), round(lng, 6)
    folder = os.path.join(a.web, "terrain", "places")
    terrain = os.path.join(folder, a.name + ".geojson")
    cell = a.across // 2
    half = (mw.SIZE - 1) / 2 * cell

    step(1, "Roads, buildings and water from OpenStreetMap")
    bbox = box(lat, lng, half + MARGIN)
    if a.osm:
        with open(a.osm, encoding="utf-8") as f:
            osm = json.load(f)
    else:
        osm = mt.download(a.overpass, mt.overpass_query(bbox, coarse=cell > 1))
    if cell > 1:
        fewer(osm)
    counts = mt.save(osm, bbox, terrain, "OpenStreetMap (saved Overpass answer)" if a.osm else "OpenStreetMap via Overpass")
    with open(terrain, encoding="utf-8") as f:
        geo = json.load(f)

    step(2, "Heights of the ground, the trees and the buildings")
    credits = [geo["haris"]["attribution"], mw.CREDITS["ground"], mw.CREDITS["trees"]]
    try:
        b = mw.Builder(geo, (lat, lng), a.surface or not a.no_survey, cell)
    except Exception as e:  # no network, or no data here
        sys.exit("The heights could not be downloaded (%s: %s)" % (type(e).__name__, e))
    if b.surface is not None:
        credits.append(mw.survey.CREDIT)
    geo["haris"]["note"] += " Each building's builtHeight (metres) and builtFrom (survey, map or guess) are from tools/world/make_world.py."
    with open(terrain, "w", encoding="utf-8") as f:     # again, with each building's height
        json.dump(geo, f, separators=(",", ":"))
        f.write("\n")

    step(3, "Building the place for Eardstapa")
    about = b.save_place(os.path.join(a.places, a.name), a.name, credits)
    heights = os.path.join(folder, a.name + ".heights.json")
    b.save_sketch(heights, credits)
    mw.link(terrain, os.path.basename(heights))
    picture(b, os.path.join(folder, a.name + ".png"))

    step(4, "Writing the scenario")
    result = {"name": a.name, "centre": {"lat": lat, "lng": lng}, "across": a.across, "terrain": "terrain/places/%s.geojson" % a.name,
              "picture": "terrain/places/%s.png" % a.name, "trees": about["trees"], "triangles": about["triangles"],
              "buildings": counts.get("building", 0), "buildingHeights": about["buildings"], "roads": counts.get("road", 0) + counts.get("track", 0),
              "lowest": round(float(b.ground.min() + b.base)), "highest": round(float(b.ground.max() + b.base)), "credits": credits}
    if not a.no_scenario:
        result["scenario"] = "Place_%s.json" % a.name
        with open(os.path.join(a.web, "scenarios", result["scenario"]), "w", encoding="utf-8", newline="\n") as f:
            json.dump(scenario(b, a.name, result["terrain"]), f, indent=2)
            f.write("\n")
    # Beside the place, for the list of places that HARIS shows
    with open(os.path.join(folder, a.name + ".about.json"), "w", encoding="utf-8", newline="\n") as f:
        json.dump(result, f, indent=1, ensure_ascii=False)
    print("DONE " + json.dumps(result, ensure_ascii=False), flush=True)


if __name__ == "__main__":
    main()

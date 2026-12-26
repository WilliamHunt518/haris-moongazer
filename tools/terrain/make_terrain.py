#!/usr/bin/env python3
"""Prep-time terrain generator: bake roads, tracks, buildings and water for a scenario into one GeoJSON file.

Ground vehicles in HARIS can follow roads (fast), tracks and paths (slower) and cross open ground (very slow); boats
stay on rivers, lakes and the sea. The simulator reads all of that from a GeoJSON file made by this script from
OpenStreetMap, once, before a study or demo. Nothing is downloaded while the simulator runs, so it works offline.

    python3 tools/terrain/make_terrain.py server/web/scenarios/SeaAirLand/Common.json

writes server/web/terrain/Common.geojson and prints what it found. Then point the scenario at it:

    "terrain": {"file": "terrain/Common.geojson"}

OpenStreetMap is good but not perfect, so CHECK THE RESULT before relying on it: open the file in https://geojson.io
(or QGIS), or start the scenario and tick "Roads and water" on the map. Fix what is wrong by editing the file: every
feature has a "class" property (road, track, building, water, waterway, cliff) and can be moved, deleted or drawn by hand. Re-running
this script overwrites hand edits, so keep a copy.

Options:
    --margin M      metres added around the scenario's points (default 400)
    --bbox S,W,N,E  use this box instead of the scenario's points
    --out FILE      output file (default server/web/terrain/<scenario file name>.geojson)
    --raw FILE      also save the raw Overpass answer (to re-run offline with --from)
    --from FILE     read a saved Overpass answer instead of downloading
    --overpass URLS Overpass endpoints to try in turn, comma separated (default: three public servers)

Map data (c) OpenStreetMap contributors, available under the Open Database Licence (ODbL). Anything shown from it needs
that attribution; the simulator adds it to the map when a terrain file is loaded.
"""
import argparse
import datetime
import json
import math
import os
import re
import sys
import urllib.parse
import urllib.request

ROOT = os.path.normpath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", ".."))
# Public Overpass servers, tried in turn (they are busy at times)
DEFAULT_OVERPASS = ("https://overpass-api.de/api/interpreter,https://overpass.kumi.systems/api/interpreter,"
                    "https://maps.mail.ru/osm/tools/overpass/api/interpreter")
ATTRIBUTION = "Map data © OpenStreetMap contributors (ODbL)"

ROADS = {"motorway", "trunk", "primary", "secondary", "tertiary", "unclassified", "residential", "service",
         "living_street", "road", "busway", "motorway_link", "trunk_link", "primary_link", "secondary_link",
         "tertiary_link"}
TRACKS = {"track", "path", "footway", "bridleway", "cycleway", "pedestrian"}
# Waterways wide enough for a boat, with a default width in metres when the way has no "width" tag
WATERWAYS = {"river": 20.0, "canal": 12.0, "fairway": 30.0}
WATER_AREAS_LANDUSE = {"reservoir", "basin"}
WATER_AREAS_WATERWAY = {"riverbank", "dock"}


def scenario_points(scenario):
    pts = []

    def add(o):
        if isinstance(o, dict) and isinstance(o.get("lat"), (int, float)) and isinstance(o.get("lng"), (int, float)):
            pts.append((o["lat"], o["lng"]))

    for key in ("hub", "gameCentre"):
        add(scenario.get(key))
    for key in ("agents", "targets", "hazards", "tasks"):
        for o in scenario.get(key) or []:
            add(o)
    return pts


def bbox_around(points, margin):
    lats = [p[0] for p in points]
    lngs = [p[1] for p in points]
    lat_c = (min(lats) + max(lats)) / 2
    dlat = margin / 111195.0
    dlng = margin / (111195.0 * math.cos(math.radians(lat_c)))
    return min(lats) - dlat, min(lngs) - dlng, max(lats) + dlat, max(lngs) + dlng


def overpass_query(bbox, coarse=False):
    """coarse: for an area of hundreds of square kilometres, the roads that join places and no tracks or paths."""
    b = "%.6f,%.6f,%.6f,%.6f" % bbox
    roads = '["highway"~"^(motorway|trunk|primary|secondary|tertiary|unclassified)(_link)?$"]' if coarse else '["highway"]'
    return f"""[out:json][timeout:{240 if coarse else 90}];
(
  way{roads}({b});
  way["building"]({b});
  relation["building"]({b});
  way["natural"="water"]({b});
  relation["natural"="water"]({b});
  way["landuse"~"^(reservoir|basin)$"]({b});
  relation["landuse"~"^(reservoir|basin)$"]({b});
  way["waterway"~"^(river|canal|fairway|riverbank|dock)$"]({b});
  relation["waterway"~"^(riverbank|dock)$"]({b});
  way["natural"="coastline"]({b});
  way["natural"="cliff"]({b});
);
out geom;"""


def download(urls, query):
    data = urllib.parse.urlencode({"data": query}).encode()
    error = None
    for url in urls.split(","):
        req = urllib.request.Request(url.strip(), data=data, headers={"User-Agent": "haris-terrain-generator/1.0"})
        try:
            with urllib.request.urlopen(req, timeout=180) as r:
                return json.load(r)
        except Exception as e:  # busy or down: try the next server
            print(f"  {url.strip()}: {e}")
            error = e
    raise SystemExit(f"No Overpass server answered ({error})")


def coords_of(geom):
    return [[round(p["lon"], 6), round(p["lat"], 6)] for p in geom if p]


def closed(c):
    return len(c) >= 4 and c[0] == c[-1]


def join_rings(lines):
    """Join way geometries (lists of [lng, lat]) end to end into closed rings; open leftovers are dropped."""
    lines = [list(l) for l in lines if len(l) >= 2]
    rings = []
    while lines:
        ring = lines.pop(0)
        changed = True
        while not closed(ring) and changed:
            changed = False
            for i, l in enumerate(lines):
                if l[0] == ring[-1]:
                    ring += l[1:]
                elif l[-1] == ring[-1]:
                    ring += l[::-1][1:]
                elif l[-1] == ring[0]:
                    ring = l[:-1] + ring
                elif l[0] == ring[0]:
                    ring = l[::-1][:-1] + ring
                else:
                    continue
                lines.pop(i)
                changed = True
                break
        if closed(ring):
            rings.append(ring)
    return rings


def point_in_ring(pt, ring):
    x, y = pt
    inside = False
    for (x1, y1), (x2, y2) in zip(ring, ring[1:]):
        if (y1 > y) != (y2 > y) and x < x1 + (y - y1) / (y2 - y1) * (x2 - x1):
            inside = not inside
    return inside


def with_holes(outers, inners):
    """MultiPolygon coordinates: each outer ring with the inner rings (islands) that lie inside it, so maps draw the
    holes. An inner ring that fits no outer ring is dropped."""
    polys = [[o] for o in outers]
    for ring in inners:
        for poly in polys:
            if point_in_ring(ring[0], poly[0]):
                poly.append(ring)
                break
    return polys


def clip_line_to_box(line, w, s, e, n):
    """Pieces of a polyline inside the box (Liang-Barsky per segment, joined where consecutive)."""
    pieces, cur = [], []
    for a, b in zip(line, line[1:]):
        x0, y0 = a
        x1, y1 = b
        dx, dy = x1 - x0, y1 - y0
        t0, t1, ok = 0.0, 1.0, True
        for p, q in ((-dx, x0 - w), (dx, e - x0), (-dy, y0 - s), (dy, n - y0)):
            if p == 0:
                if q < 0:
                    ok = False
                    break
            else:
                t = q / p
                if p < 0:
                    t0 = max(t0, t)
                else:
                    t1 = min(t1, t)
        if not ok or t0 > t1:
            if cur:
                pieces.append(cur)
                cur = []
            continue
        pa = [x0 + t0 * dx, y0 + t0 * dy]
        pb = [x0 + t1 * dx, y0 + t1 * dy]
        if cur and cur[-1] == pa:
            cur.append(pb)
        else:
            if cur:
                pieces.append(cur)
            cur = [pa, pb]
        if t1 < 1.0:
            pieces.append(cur)
            cur = []
    if cur:
        pieces.append(cur)
    return pieces


def sea_polygons(coast_ways, bbox):
    """Fill the sea from natural=coastline ways (land is on the left, sea on the right of the way's direction).

    The coastline is clipped to the box, then each piece is closed by walking the box edge anticlockwise from where
    it leaves to where the next piece enters, which encloses the sea side. Returns rings, or [] if it can't."""
    s, w, n, e = bbox
    lines = join_open_lines(coast_ways)
    pieces = []
    for l in lines:
        pieces += [p for p in clip_line_to_box(l, w, s, e, n) if len(p) >= 2]
    if not pieces:
        return []
    # A piece wholly inside the box and closed is an island: sea around it is handled by the caller (rare at our scale)
    open_pieces = [p for p in pieces if p[0] != p[-1]]
    if not open_pieces:
        return []

    def perim(pt):
        """Position along the box edge, anticlockwise from the south-west corner."""
        x, y = pt
        W, H = e - w, n - s
        eps = 1e-9
        if abs(y - s) < eps:
            return x - w
        if abs(x - e) < eps:
            return W + (y - s)
        if abs(y - n) < eps:
            return W + H + (e - x)
        return 2 * W + H + (n - y)

    corners = [(0.0, [w, s]), (e - w, [e, s]), ((e - w) + (n - s), [e, n]), (2 * (e - w) + (n - s), [w, n])]
    total = 2 * ((e - w) + (n - s))
    # Sea lies to the right of the coastline: walk from each piece's exit point clockwise (decreasing perimeter
    # position) to the entry of the next piece whose start is nearest in that direction.
    starts = [(perim(p[0]), i) for i, p in enumerate(open_pieces)]
    used, rings = set(), []
    for i in range(len(open_pieces)):
        if i in used:
            continue
        ring, cur = [], i
        while cur not in used:
            used.add(cur)
            piece = open_pieces[cur]
            ring += piece
            out_pos = perim(piece[-1])
            # next start clockwise from out_pos
            best, best_d = None, None
            for pos, j in starts:
                d = (out_pos - pos) % total
                if best_d is None or d < best_d:
                    best, best_d = j, d
            # add the box corners passed on the way, clockwise
            walked = []
            for cpos, c in corners:
                dc = (out_pos - cpos) % total
                if 0 < dc < best_d:
                    walked.append((dc, c))
            ring += [c for _, c in sorted(walked)]
            cur = best
        ring.append(ring[0])
        rings.append([[round(x, 6), round(y, 6)] for x, y in ring])
    return rings


def join_open_lines(lines):
    """Join ways that continue one another (same direction, as coastline ways do)."""
    lines = [list(l) for l in lines if len(l) >= 2]
    out = []
    while lines:
        cur = lines.pop(0)
        changed = True
        while changed and cur[0] != cur[-1]:
            changed = False
            for i, l in enumerate(lines):
                if l[0] == cur[-1]:
                    cur += l[1:]
                elif l[-1] == cur[0]:
                    cur = l[:-1] + cur
                else:
                    continue
                lines.pop(i)
                changed = True
                break
        out.append(cur)
    return out


def classify(tags):
    hw = tags.get("highway")
    if hw in ROADS:
        return "road"
    if hw in TRACKS:
        return "track"
    if tags.get("natural") == "water" or tags.get("landuse") in WATER_AREAS_LANDUSE \
            or tags.get("waterway") in WATER_AREAS_WATERWAY:
        return "water"
    if tags.get("waterway") in WATERWAYS:
        return "waterway"
    if tags.get("building") and tags.get("building") != "no":
        return "building"
    if tags.get("natural") == "coastline":
        return "coastline"
    if tags.get("natural") == "cliff":
        return "cliff"
    return None


def parse_metres(v):
    """A height as OpenStreetMap has it: "12", "12.5 m", "40 ft" or 12'6". None for anything else."""
    m = re.fullmatch(r"\s*(\d+(?:[.,]\d+)?)\s*(m|metres?|meters?|ft|feet|')?\s*(?:(\d+)\s*\"?)?\s*", str(v or ""))
    if not m:
        return None
    n = float(m.group(1).replace(",", "."))
    if m.group(2) in ("ft", "feet", "'"):
        n = (n + float(m.group(3) or 0) / 12) * 0.3048
    return round(n, 1) if 0 < n < 1000 else None


def building_tags(tags):
    """What the map says of a building's size and roof, for the 3D place (tools/world/make_world.py): few buildings have any."""
    out = {}
    for key, tag in (("height", "height"), ("roofHeight", "roof:height")):
        v = parse_metres(tags.get(tag))
        if v:
            out[key] = v
    for key, tag in (("levels", "building:levels"), ("roofLevels", "roof:levels")):
        try:
            v = float(str(tags.get(tag, "")).replace(",", "."))
            if 0 < v <= 150:
                out[key] = v
        except ValueError:
            pass
    if tags.get("roof:shape"):
        out["roofShape"] = tags["roof:shape"]
    if tags.get("building") not in (None, "yes"):
        out["use"] = tags["building"]
    return out


def parse_width(v, default):
    try:
        return float(str(v).split()[0].replace(",", "."))
    except (ValueError, IndexError):
        return default


def build(osm, bbox):
    features, coast = [], []
    counts = {}

    def add(cls, geom, el, extra=None):
        props = {"class": cls, "osm": f"{el['type']}/{el['id']}"}
        name = (el.get("tags") or {}).get("name")
        if name:
            props["name"] = name
        if extra:
            props.update(extra)
        features.append({"type": "Feature", "properties": props, "geometry": geom})
        counts[cls] = counts.get(cls, 0) + 1

    for el in osm.get("elements", []):
        tags = el.get("tags") or {}
        cls = classify(tags)
        if cls is None:
            continue
        if el["type"] == "way":
            c = coords_of(el.get("geometry") or [])
            if len(c) < 2:
                continue
            if cls in ("road", "track"):
                if tags.get("area") == "yes" and closed(c):
                    add(cls, {"type": "Polygon", "coordinates": [c]}, el)
                else:
                    add(cls, {"type": "LineString", "coordinates": c}, el)
            elif cls == "waterway":
                width = parse_width(tags.get("width"), WATERWAYS[tags["waterway"]])
                add(cls, {"type": "LineString", "coordinates": c}, el, {"width": width})
            elif cls == "coastline":
                coast.append(c)
            elif cls == "cliff":
                add(cls, {"type": "LineString", "coordinates": c}, el)
            elif closed(c):
                add(cls, {"type": "Polygon", "coordinates": [c]}, el, building_tags(tags) if cls == "building" else None)
        elif el["type"] == "relation" and cls in ("water", "building"):
            outer = [coords_of(m.get("geometry") or []) for m in el.get("members", [])
                     if m.get("type") == "way" and m.get("role") in ("outer", "")]
            inner = [coords_of(m.get("geometry") or []) for m in el.get("members", [])
                     if m.get("type") == "way" and m.get("role") == "inner"]
            outer_rings, inner_rings = join_rings(outer), join_rings(inner)
            if outer_rings:
                add(cls, {"type": "MultiPolygon", "coordinates": with_holes(outer_rings, inner_rings)}, el,
                    building_tags(tags) if cls == "building" else None)

    if coast:
        rings = sea_polygons(coast, bbox)
        for r in rings:
            features.append({"type": "Feature", "properties": {"class": "water", "osm": "coastline", "name": "Sea"},
                             "geometry": {"type": "Polygon", "coordinates": [r]}})
        counts["sea"] = len(rings)
    return features, counts


def save(osm, bbox, out, source="OpenStreetMap via Overpass"):
    """Writes the terrain file for an Overpass answer, and returns how many of each class it found."""
    features, counts = build(osm, bbox)
    s, w, n, e = bbox
    doc = {
        "type": "FeatureCollection",
        "bbox": [round(w, 6), round(s, 6), round(e, 6), round(n, 6)],
        "haris": {
            "attribution": ATTRIBUTION,
            "generated": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%d"),
            "source": source,
            "note": "Generated by tools/terrain/make_terrain.py. Check before use; classes: road, track, building, "
                    "water (area), waterway (line with width in metres), cliff (line along the top edge).",
        },
        "features": features,
    }
    os.makedirs(os.path.dirname(os.path.abspath(out)), exist_ok=True)
    with open(out, "w", encoding="utf-8") as f:
        json.dump(doc, f, separators=(",", ":"))
        f.write("\n")
    return counts


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("scenario", nargs="?", help="scenario JSON file (for the area and the output name)")
    ap.add_argument("--margin", type=float, default=400.0)
    ap.add_argument("--bbox")
    ap.add_argument("--out")
    ap.add_argument("--raw")
    ap.add_argument("--from", dest="from_file")
    ap.add_argument("--overpass", default=DEFAULT_OVERPASS)
    a = ap.parse_args()

    if a.bbox:
        bbox = tuple(float(v) for v in a.bbox.split(","))
    elif a.scenario:
        with open(a.scenario, encoding="utf-8") as f:
            pts = scenario_points(json.load(f))
        if not pts:
            sys.exit("No points with lat/lng in the scenario; pass --bbox S,W,N,E")
        bbox = bbox_around(pts, a.margin)
    else:
        sys.exit("Give a scenario file or --bbox S,W,N,E")

    out = a.out
    if not out:
        if not a.scenario:
            sys.exit("Give --out when using --bbox without a scenario")
        name = os.path.splitext(os.path.basename(a.scenario))[0]
        out = os.path.join(ROOT, "server", "web", "terrain", name + ".geojson")

    if a.from_file:
        with open(a.from_file, encoding="utf-8") as f:
            osm = json.load(f)
    else:
        print("Downloading OpenStreetMap data for box S,W,N,E = %.5f,%.5f,%.5f,%.5f ..." % bbox)
        osm = download(a.overpass, overpass_query(bbox))
        if a.raw:
            with open(a.raw, "w", encoding="utf-8") as f:
                json.dump(osm, f)

    counts = save(osm, bbox, out, "OpenStreetMap via Overpass" if not a.from_file else "OpenStreetMap (saved Overpass answer)")
    size = os.path.getsize(out) / 1024
    print(f"Wrote {out} ({size:.0f} KB)")
    for k in ("road", "track", "building", "water", "waterway", "sea", "cliff"):
        print(f"  {k:9s} {counts.get(k, 0)}")
    if not counts.get("water") and not counts.get("waterway") and not counts.get("sea"):
        print("  No water in this area, so boats have nowhere to go here.")
    print("Check it before use: open the file in https://geojson.io, or tick 'Roads and water' on the HARIS map.")


if __name__ == "__main__":
    main()

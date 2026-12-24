#!/usr/bin/env python3
"""Takes a path that was flown with the remote out of the drone's own log, for HARIS to fly again.

  python tools/vehicles/flown_path.py                               # the newest log that the Drones page has read
  python tools/vehicles/flown_path.py some-log.bin --from 40 --to 95   # only that part, in seconds after take-off

Recording on the Mission page ("4. Repeat a path I've flown") is quicker, but it depends on the radio link. The drone's own
log has no gaps. This writes the same file, to local-data/missions/paths, and the page lists it. It never talks to a drone.
See docs/real-vehicles.md, "Repeat a path you have flown".
"""
import argparse
import json
import math
import sys
import time
from pathlib import Path

import drone_setup as ds

EVERY = 0.2                 # seconds between the positions that are kept
FLOOR = 0.5                 # metres: lower than this counts as on the ground, so the take-off and landing are cut off
STILL = 0.5                 # metres: hovering at either end is cut off to this


def apart(a, b, height=1):
    return math.hypot((a[1] - b[1]) * 111320, (a[2] - b[2]) * 111320 * math.cos(math.radians(a[1])), (a[3] - b[3]) * height)


def positions(rows):
    """The longest flight in a log as [seconds since it passed FLOOR, lat, lng, height above take-off]. rows are its POS records."""
    flights, now = [], []
    for x in rows:
        s, height = x.TimeUS / 1e6, x.RelHomeAlt
        if height < FLOOR:
            if now:
                flights.append(now)
            now = []
        elif not now or s - now[-1][0] >= EVERY:
            now.append([s, x.Lat, x.Lng, height])
    flights.append(now)
    best = max(flights, key=len)
    return [[round(p[0] - best[0][0], 2), *p[1:3], round(p[3], 2)] for p in best]


def trimmed(points):
    first, last = 0, len(points) - 1
    while first < last and apart(points[0], points[first + 1], 0) < STILL:
        first += 1
    while last > first and apart(points[-1], points[last - 1], 0) < STILL:
        last -= 1
    return points[first:last + 1]


def read(path):
    m = ds.mavutil.mavlink_connection(str(path))
    return positions(iter(lambda: m.recv_match(type="POS"), None))


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("log", nargs="?", help="a .bin log (default: the newest one the Drones page has read)")
    ap.add_argument("--from", dest="start", type=float, default=0, help="seconds after the drone passed 0.5 m")
    ap.add_argument("--to", dest="end", type=float, default=math.inf)
    ap.add_argument("--data", default=ds.DATA, help="where the Drones page keeps its files")
    ap.add_argument("--out", help="folder for the path (default: missions/paths in HARIS's local-data)")
    ap.add_argument("--name", default="Drone", help="the drone's name, for the list")
    a = ap.parse_args()
    logs = [Path(a.log)] if a.log else sorted((Path(a.data) / "logs").rglob("*.bin"), key=lambda f: f.stat().st_mtime)
    if not logs:
        sys.exit("No log on this computer yet. Read one on the Drones page first.")
    points = trimmed([p for p in read(logs[-1]) if a.start <= p[0] <= a.end])
    if len(points) < 2:
        sys.exit("There is no flight above %g m in %s" % (FLOOR, logs[-1].name))
    length = sum(apart(p, q) for p, q in zip(points, points[1:]))
    out = Path(a.out) if a.out else Path(a.data).parent / "missions" / "paths"
    out.mkdir(parents=True, exist_ok=True)
    file = out / (time.strftime("%Y-%m-%d-%H%M%S") + "-from-log.json")
    # An hour before the log was read, at the latest: the page warns about a path that isn't from this flight, and no path
    # from a log is
    file.write_text(json.dumps({"drone": a.name, "source": "log", "recordedAt": int(logs[-1].stat().st_mtime * 1000) - 3600000, "points": points}), encoding="utf-8")
    print("%s: from %.0f to %.0f s after passing %g m, about %.0f m flown, %.1f to %.1f m high." % (
        logs[-1].name, points[0][0], points[-1][0], FLOOR, length, min(p[3] for p in points), max(p[3] for p in points)))
    print("Saved for the Mission page as", file.name)


if __name__ == "__main__":
    main()

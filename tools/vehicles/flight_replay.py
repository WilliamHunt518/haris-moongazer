#!/usr/bin/env python3
"""Turns a drone's own log into a flight for the Recorded flights page, to watch it again in 3D.

  python tools/vehicles/flight_replay.py                     # the newest log that the Drones page has read
  python tools/vehicles/flight_replay.py some-log.bin --name "Drone 1"
  python tools/vehicles/flight_replay.py --all               # every log on this computer that hasn't been turned yet

HARIS keeps a mission by itself while it runs, but only as often as the radio link brings positions. The drone's own log
has no gaps, and it has flights that HARIS never saw. This takes the positions and the way the drone pointed, five times a
second, from just before the first take-off to just after the last landing.

The flight goes to local-data/flights, on this computer only: it holds where you were. It never talks to a drone.
See docs/recorded-flights.md.
"""
import argparse
import json
import math
import sys
from pathlib import Path

EVERY = 0.2                 # seconds between the positions that are kept
FLOOR = 0.3                 # metres above take-off: lower than this counts as on the ground
AROUND = 2.0                # seconds kept before the first take-off and after the last landing


def flight(positions, attitudes):
    """[seconds, lat, lng, metres above take-off, heading] from a log's POS and ATT records, or [] if it never left the ground."""
    yaws = sorted((a.TimeUS / 1e6, a.Yaw % 360) for a in attitudes)
    rows = sorted(((p.TimeUS / 1e6, p.Lat, p.Lng, p.RelHomeAlt) for p in positions if p.Lat or p.Lng), key=lambda r: r[0])
    up = [r[0] for r in rows if r[3] >= FLOOR]
    if not up:
        return []
    start, end, out, y, yaw = up[0] - AROUND, up[-1] + AROUND, [], 0, 0.0
    for s, lat, lng, height in rows:
        if s < start or s > end or (out and s - out[-1][0] < EVERY - 1e-6):
            continue
        while y < len(yaws) and yaws[y][0] <= s:
            yaw = yaws[y][1]
            y += 1
        out.append([s, lat, lng, max(0.0, height), yaw])
    first = out[0][0]
    return [[round(p[0] - first, 2), round(p[1], 7), round(p[2], 7), round(p[3], 2), round(p[4], 1)] for p in out]


def lines(points, name, started):
    """The flight as HARIS writes one: a line about it, then a line for each moment."""
    lats, lngs = [p[1] for p in points], [p[2] for p in points]
    head = {"harisFlight": 1, "name": name, "source": "drone log", "started": started,
            "centre": {"lat": (min(lats) + max(lats)) / 2, "lng": (min(lngs) + max(lngs)) / 2}, "hub": {"lat": points[0][1], "lng": points[0][2]}, "targets": []}
    yield json.dumps(head)
    for i, p in enumerate(points):
        yield json.dumps({"t": p[0], "v": {name: p[1:] + (["air", True] if i == 0 else [])}})


def read(path):
    import drone_setup as ds
    m = ds.mavutil.mavlink_connection(str(path))
    positions, attitudes = [], []
    for x in iter(lambda: m.recv_match(type=["POS", "ATT"]), None):
        (positions if x.get_type() == "POS" else attitudes).append(x)
    return flight(positions, attitudes)


def turned(log, out):
    return out / (log.stem + "-log-real.jsonl")


def main():
    here = Path(__file__).resolve().parent
    data = here.parent.parent / "local-data"
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("log", nargs="?", help="a .bin log (default: the newest one the Drones page has read)")
    ap.add_argument("--all", action="store_true", help="every log that hasn't been turned yet")
    ap.add_argument("--data", default=str(data), help="HARIS's local-data folder")
    ap.add_argument("--name", default="Drone", help="the drone's name, as it is shown")
    a = ap.parse_args()
    out = Path(a.data) / "flights"
    logs = [Path(a.log)] if a.log else sorted((Path(a.data) / "drones" / "logs").rglob("*.bin"), key=lambda f: f.stat().st_mtime)
    if not logs:
        sys.exit("No log on this computer yet. Read one on the Drones page first.")
    if a.all:
        logs = [f for f in logs if not turned(f, out).exists()]
    elif not a.log:
        logs = logs[-1:]
    out.mkdir(parents=True, exist_ok=True)
    for log in logs:
        points = read(log)
        if len(points) < 2:
            print("%s: the drone never left the ground." % log.name)
            continue
        file = turned(log, out)
        file.write_text("\n".join(lines(points, a.name, int(log.stat().st_mtime * 1000))) + "\n", encoding="utf-8")
        far = sum(math.hypot((q[1] - p[1]) * 111320, (q[2] - p[2]) * 111320 * math.cos(math.radians(p[1]))) for p, q in zip(points, points[1:]))
        print("%s: %.0f s, about %.0f m flown, up to %.1f m high. Saved as %s for the Recorded flights page." % (log.name, points[-1][0], far, max(p[3] for p in points), file.name))
    if not logs:
        print("Every log has been turned already.")


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""Checks that a drone's own log becomes a flight the Recorded flights page can read. No drone, no log file; a second.

  python tools/vehicles/check_flight_replay.py

The log's records are made up here, at a made-up place."""
import json
import sys
from types import SimpleNamespace

import flight_replay
import no_real_drones

no_real_drones.block()

failed = []


def check(what, ok, seen=""):
    print("  ok  " if ok else " FAIL ", what, "" if ok else seen, flush=True)
    if not ok:
        failed.append(what)


def height(s):
    """On the ground for 10 s, up to 6 m, down by 40 s, up again from 50 s to 70 s, then on the ground."""
    return max(0.0, min(6.0, (s - 10) * 2, (40 - s) * 2)) if s < 45 else max(0.0, min(3.0, (s - 50) * 2, (70 - s) * 2))


pos = [SimpleNamespace(TimeUS=s * 100000, Lat=10.0 + s * 1e-6, Lng=20.0, RelHomeAlt=height(s / 10) - 0.05) for s in range(0, 900)]
att = [SimpleNamespace(TimeUS=int(s * 1e6), Yaw=-90 if s < 30 else 45) for s in range(0, 90)]
pos.insert(0, SimpleNamespace(TimeUS=0, Lat=0, Lng=0, RelHomeAlt=0))      # before the GPS knew where it was

points = flight_replay.flight(pos, att)
check("it starts just before the first take-off and ends just after the last landing", abs(points[-1][0] - (69.8 - 10.2 + 4)) < 0.5, points[-1])
check("five positions a second", all(abs(b[0] - a[0] - 0.2) < 0.011 for a, b in zip(points, points[1:])), points[:3])
check("the time on the ground between two flights stays in", any(p[3] == 0 and 32 < p[0] < 40 for p in points))
check("heights are above take-off and never below the ground", max(p[3] for p in points) == 5.95 and min(p[3] for p in points) == 0, (max(p[3] for p in points), min(p[3] for p in points)))
check("the drone points the way the log says", points[0][4] == 270 and points[-1][4] == 45, (points[0], points[-1]))
check("a position of 0, 0 is left out", all(p[1] > 9 for p in points))
check("a log that never left the ground gives nothing", flight_replay.flight([p for p in pos if p.RelHomeAlt < 0.1], att) == [])

written = [json.loads(line) for line in flight_replay.lines(points, "Drone 1", 1000)]
check("the first line says what it is", written[0]["harisFlight"] == 1 and written[0]["source"] == "drone log" and written[0]["centre"]["lat"] > 9, written[0])
check("the drone is marked real, once", written[1]["v"]["Drone 1"][4:] == ["air", True] and len(written[2]["v"]["Drone 1"]) == 4, written[1:3])
check("its file name says it is real, so HARIS never tidies it away", str(flight_replay.turned(flight_replay.Path("a/00000012.bin"), flight_replay.Path("x"))).endswith("00000012-log-real.jsonl"))
print("%d failed" % len(failed) if failed else "all held")
sys.exit(1 if failed else 0)

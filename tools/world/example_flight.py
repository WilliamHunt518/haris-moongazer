#!/usr/bin/env python3
"""Writes the example for the Recorded flights page: two made-up drones over Southampton Common for three minutes.

  python3 tools/world/example_flight.py > server/web/recordings/Common-two-drones.jsonl

One searches a strip in rows at 40 m, the other climbs in a widening circle and comes back down. Nobody flew this: it is
arithmetic, at speeds a small drone has, so that there is something to watch before the first mission has been kept.
The format is the one HARIS writes itself (docs/recorded-flights.md)."""
import json
import math

CENTRE = (50.9294, -1.4080)
EVERY = 0.5


def at(north, east):
    return CENTRE[0] + north / 111320, CENTRE[1] + east / (111320 * math.cos(math.radians(CENTRE[0])))


def rows():
    """Corners of a search in rows 40 m apart, from the south-west of a strip 300 m by 200 m."""
    points = []
    for i in range(6):
        ends = [(-100 + 40 * i, -150), (-100 + 40 * i, 150)]
        points += ends if i % 2 == 0 else ends[::-1]
    return points


def along(points, speed, t):
    """(north, east, heading) after t seconds along the corners at a steady speed; it waits at the end."""
    for a, b in zip(points, points[1:]):
        leg = math.dist(a, b)
        heading = math.degrees(math.atan2(b[1] - a[1], b[0] - a[0])) % 360
        if t * speed <= leg:
            f = t * speed / leg
            return a[0] + (b[0] - a[0]) * f, a[1] + (b[1] - a[1]) * f, heading
        t -= leg / speed
    return *points[-1], heading


def spiral(t):
    """(north, east, height, heading): a circle that widens to 120 m while climbing from 20 m to 80 m, and back."""
    f = 1 - abs(t - 90) / 90                      # 0 at either end, 1 in the middle
    angle = 2 * math.pi * t / 45
    radius = 30 + 90 * f
    return 60 + radius * math.cos(angle), 200 + radius * math.sin(angle), 20 + 60 * f, (math.degrees(angle) + 90) % 360


print(json.dumps({"harisFlight": 1, "name": "Two drones over Southampton Common (made up)", "started": 1798156800000,
                  "centre": dict(zip(("lat", "lng"), CENTRE)), "hub": dict(zip(("lat", "lng"), at(-140, -170))),
                  "terrain": "terrain/Common.geojson", "targets": []}))
corners = rows()
for i in range(int(180 / EVERY) + 1):
    t = i * EVERY
    north, east, heading = along(corners, 12, t)
    lat, lng = at(north, east)
    a = [round(lat, 7), round(lng, 7), 40, round(heading, 1)]
    north, east, height, heading = spiral(t)
    lat, lng = at(north, east)
    b = [round(lat, 7), round(lng, 7), round(height, 2), round(heading, 1)]
    if i == 0:
        a += ["air", False]
        b += ["air", False]
    print(json.dumps({"t": t, "v": {"UAV-1": a, "UAV-2": b}}))

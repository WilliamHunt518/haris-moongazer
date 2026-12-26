#!/usr/bin/env python3
"""Stands in for the 3D companion (docs/companion.md): follows the mission and answers every scan with a picture.

The pictures are plain drawings seen straight down from the drone: a green field with a line every 10 m, and a marker
where the target is (orange if it is real, grey if it isn't). They show that the right picture came from the right
drone, place and height. Python 3 standard library only.

  python3 tools/world/test_companion.py                      # HARIS on http://localhost:44101
  python3 tools/world/test_companion.py --delay 3            # slow to draw
  python3 tools/world/test_companion.py --ignore 2           # never sends every second picture
"""
import argparse
import base64
import json
import math
import struct
import time
import urllib.error
import urllib.parse
import urllib.request
import zlib

FIELD_OF_VIEW = 70                                  # degrees, across
SIZES = {"low": (240, 135), "high": (960, 540)}
MARKER = 2.0                                        # metres across


class Haris:
    def __init__(self, base):
        self.base, self.token = base.rstrip("/"), None

    def call(self, method, path, body=None):
        req = urllib.request.Request(self.base + path, None if body is None else json.dumps(body).encode(), method=method,
                                     headers={"Content-Type": "application/json", "X-Companion": "1"})
        if self.token:
            req.add_header("X-Companion-Token", self.token)
        with urllib.request.urlopen(req, timeout=10) as r:
            text = r.read().decode()
        return json.loads(text) if text.startswith("{") else {}

    def connect(self, name):
        self.token = None
        self.token = self.call("POST", "/companion", {"protocol": 1, "name": name})["token"]


def png(width, height, rows):
    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(b"".join(b"\0" + bytes(r) for r in rows), 6)) + chunk(b"IEND", b""))


def draw(scan, real):
    """The ground straight below, the top of the picture being the way the drone points. Returns (png, boxes)."""
    width, height = SIZES[scan["detail"]]
    across = 2 * max(1, scan["height"]) * math.tan(math.radians(FIELD_OF_VIEW / 2))
    m = across / width                                                                        # metres per pixel
    north = (scan["targetAt"]["lat"] - scan["lat"]) * 111320
    east = (scan["targetAt"]["lng"] - scan["lng"]) * 111320 * math.cos(math.radians(scan["lat"]))
    s, c = math.sin(math.radians(scan["heading"])), math.cos(math.radians(scan["heading"]))
    x, y = width / 2 + (east * c - north * s) / m, height / 2 - (north * c + east * s) / m      # the target in the picture
    half = max(1.0, MARKER / 2 / m)
    line = max(1, round(0.3 / m))
    colour = (235, 120, 30) if real else (150, 150, 150)
    rows = []
    for j in range(height):
        row = bytearray()
        for i in range(width):
            if abs(i - x) <= half and abs(j - y) <= half:
                row += bytes(colour)
            elif (i - width // 2) % max(2, round(10 / m)) < line or (j - height // 2) % max(2, round(10 / m)) < line:
                row += b"\x5c\x8a\x4a"
            else:
                row += b"\x6e\xa0\x58"
        rows.append(row)
    seen = 0 <= x - half and x + half <= width and 0 <= y - half and y + half <= height
    box = [(x - half) / width, (y - half) / height, 2 * half / width, 2 * half / height]
    return png(width, height, rows), [{"label": "marker", "score": 1.0, "box": box}] if seen else []


def follow(haris, name, delay=0.0, ignore=0, say=print, stop=lambda: False):
    """Runs until stop() is true; connects again whenever HARIS restarts."""
    mission, world, done, count = None, {}, set(), 0
    while not stop():
        try:
            if not haris.token:
                haris.connect(name)
                mission = None
                say("Connected to", haris.base)
            now = haris.call("GET", "/companion/update")
            if (now["mission"], now["targets"]) != mission:
                world = haris.call("GET", "/companion/world")
                mission = (now["mission"], now["targets"])
                say("World:", world.get("name"), "with", len(world["targets"]), "targets,", len(now["vehicles"]), "vehicles")
            for view in now.get("cameras", []):
                # One frame per round is plenty to show that live views work: the drone as if it were scanning the spot below it
                v = next((v for v in now["vehicles"] if v["id"] == view["agent"]), None)
                if view.get("at"):      # a camera that is not on a vehicle, such as the hub's on its mast
                    v = {**view["at"], "heading": 0}
                if v:
                    picture, _ = draw({**v, "detail": "low", "targetAt": {"lat": v["lat"], "lng": v["lng"]}}, False)
                    try:
                        haris.call("POST", "/companion/cameras/" + urllib.parse.quote(view.get("id", view["agent"])), {"ms": 12, "picture": base64.b64encode(picture).decode(), "lat": v["lat"], "lng": v["lng"], "height": v["height"],
                                                                                       "heading": v["heading"], "tilt": view["tilt"]})
                    except urllib.error.HTTPError as e:
                        if e.code != 404:
                            raise
            for scan in now["scans"]:
                if scan["id"] in done:
                    continue
                done.add(scan["id"])
                count += 1
                if ignore and count % ignore == 0:
                    say(scan["id"], "ignored, as asked")
                    continue
                time.sleep(delay)
                real = any(t["id"] == scan["target"] and t.get("real") for t in world["targets"])
                picture, boxes = draw(scan, real)
                haris.call("POST", "/companion/scans/" + scan["id"],
                           {"picture": base64.b64encode(picture).decode(), "visible": 1.0 if boxes else 0.0, "detections": boxes})
                say("%s: %s of %s from %s at %.0f m" % (scan["id"], scan["detail"], scan["target"], scan["agent"], scan["height"]))
        except urllib.error.HTTPError as e:
            if e.code == 401:
                haris.token = None
            else:
                say("HARIS said", e.code, e.read().decode(errors="replace")[:200])
                time.sleep(1)
        except OSError as e:
            say("No answer from HARIS:", e)
            haris.token = None
            time.sleep(1)
        time.sleep(0.1)


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--haris", default="http://localhost:44101")
    p.add_argument("--name", default="Test companion")
    p.add_argument("--delay", type=float, default=0, help="seconds to wait before each picture")
    p.add_argument("--ignore", type=int, default=0, metavar="N", help="never send every Nth picture")
    a = p.parse_args()
    try:
        follow(Haris(a.haris), a.name, a.delay, a.ignore)
    except KeyboardInterrupt:
        pass

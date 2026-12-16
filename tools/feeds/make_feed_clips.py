#!/usr/bin/env python3
"""Makes the demo camera-feed clips for the sensor viewer from the staged scan images.

Each clip is a slow pass of a virtual drone camera across one staged high-resolution scan (the same composites the
scans use, so no new imagery is made), plus a time-synced detection track built from images/detections.json by
moving each box with the camera window. The clips are illustrative: the feeds in the demo scenario set
"simulated": true so the viewer says so.

Usage (from the repo root):  python3 tools/feeds/make_feed_clips.py
Writes server/web/videos/feeds/feed-<n>.mp4 and feed-<n>.detections.json. Needs Pillow and ffmpeg.
File names are neutral on purpose: scan file names encode the ground truth and must not reach the UI.
"""
import json
import math
import os
import subprocess
import sys

from PIL import Image

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
WEB = os.path.join(ROOT, "server", "web")
OUT = os.path.join(WEB, "videos", "feeds")

W, H, FPS, SECONDS = 1280, 720, 15, 20
TRACK_EVERY = 3            # one detection frame per 3 video frames (5 per second)
WINDOW = 0.42              # camera window width as a fraction of the scan (same aspect as the scan)

# (scan image relative to images/, which way the camera drifts: +1 left to right, -1 right to left)
CLIPS = [
    ("Complex/Complex - High Res/ComplexHighT6.png", 1),
    ("Non-Complex/Non-Complex - High Res/NonComplexHighT3.png", -1),
    ("Complex/Complex - High Res/ComplexHighNT3.png", 1),
]


def ease(u):
    return 0.5 - 0.5 * math.cos(math.pi * u)


def clamp(v, lo, hi):
    return max(lo, min(hi, v))


def windows(dets, direction, n):
    """Camera window (x, y, w, h as fractions) per frame: a straight pass over the first detection, or the middle."""
    if dets:
        b = dets[0]["box"]
        px, py = b[0] + b[2] / 2, b[1] + b[3] / 2
    else:
        px, py = 0.5, 0.5
    w = h = WINDOW
    x0, x1 = px - 0.33 * direction, px + 0.33 * direction
    y0, y1 = py + 0.07, py - 0.07
    out = []
    for i in range(n):
        u = ease(i / (n - 1)) * 0.15 + (i / (n - 1)) * 0.85   # mostly steady speed, soft start and stop
        cx, cy = x0 + (x1 - x0) * u, y0 + (y1 - y0) * u
        x = clamp(cx - w / 2, 0, 1 - w)
        y = clamp(cy - h / 2, 0, 1 - h)
        out.append((x, y, w, h))
    return out


def boxes_in(dets, win):
    x, y, w, h = win
    res = []
    for d in dets:
        bx, by, bw, bh = d["box"]
        cx, cy = bx + bw / 2, by + bh / 2
        if not (x <= cx <= x + w and y <= cy <= y + h):
            continue
        nx0, ny0 = clamp((bx - x) / w, 0, 1), clamp((by - y) / h, 0, 1)
        nx1, ny1 = clamp((bx + bw - x) / w, 0, 1), clamp((by + bh - y) / h, 0, 1)
        res.append({"label": d["label"], "score": d.get("score"),
                    "box": [round(nx0, 4), round(ny0, 4), round(nx1 - nx0, 4), round(ny1 - ny0, 4)]})
    return res


def main():
    with open(os.path.join(WEB, "images", "detections.json")) as f:
        manifest = json.load(f)
    os.makedirs(OUT, exist_ok=True)
    n = FPS * SECONDS
    for k, (rel, direction) in enumerate(CLIPS, 1):
        img = Image.open(os.path.join(WEB, "images", rel)).convert("RGB")
        iw, ih = img.size
        dets = manifest.get(rel, [])
        wins = windows(dets, direction, n)
        mp4 = os.path.join(OUT, "feed-%d.mp4" % k)
        ff = subprocess.Popen(["ffmpeg", "-hide_banner", "-loglevel", "error", "-y", "-f", "rawvideo", "-pix_fmt", "rgb24",
                               "-s", "%dx%d" % (W, H), "-r", str(FPS), "-i", "-", "-c:v", "libx264", "-preset", "slow",
                               "-crf", "28", "-pix_fmt", "yuv420p", "-movflags", "+faststart", "-an", mp4],
                              stdin=subprocess.PIPE)
        frames = []
        for i, win in enumerate(wins):
            x, y, w, h = win
            frame = img.transform((W, H), Image.Transform.EXTENT, (x * iw, y * ih, (x + w) * iw, (y + h) * ih),
                                  Image.Resampling.BICUBIC)
            ff.stdin.write(frame.tobytes())
            if i % TRACK_EVERY == 0:
                frames.append({"t": round(i / FPS, 3), "detections": boxes_in(dets, win)})
        ff.stdin.close()
        if ff.wait() != 0:
            sys.exit("ffmpeg failed on " + mp4)
        track = {
            "_about": {
                "what": "Time-synced detections for feed-%d.mp4: t in seconds of video, boxes [x, y, w, h] as fractions of the frame" % k,
                "source": "Boxes from images/detections.json (YOLO run on the staged scan), moved with the camera window",
                "simulated": True,
            },
            "fps": FPS / TRACK_EVERY,
            "frames": frames,
        }
        with open(os.path.join(OUT, "feed-%d.detections.json" % k), "w") as f:
            json.dump(track, f, separators=(",", ":"))
        print("wrote", os.path.relpath(mp4, ROOT), "%.1f MB" % (os.path.getsize(mp4) / 1e6))


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""
finish_studies.py <studies out dir> <deliverables dir> [clip ...]

From the 1080p masters that studies.js writes (<clip>.mp4 + <clip>.marks.json), make:
  - <clip>-poster.png       1920x1080 still of the most representative moment (POSTER below)
  - <paper-id>-loop.mp4     6 to 12 s, 1280x720, silent, under 8 MB (LOOP below)
  - site/demos/media/<clip>.mp4 and <clip>-poster.webp, smaller web copies for the demo pages
and copies the masters into the deliverables folder. Times are seconds in the master, either a number or
"<mark>+<offset>" using a mark the recorder saved.
"""
import json, os, shutil, subprocess, sys

HERE = os.path.dirname(os.path.abspath(__file__))
SITE_MEDIA = os.path.join(HERE, "..", "..", "site", "demos", "media")

# clip -> poster time
POSTER = {
    "paper-swarm-size-workload-task": "deg1+-1.0",
    "paper-swarm-size-workload-size-change": "deg2+-1.5",
    "paper-user-study-predictive-modelling-with-prediction": 45,
    "paper-user-study-predictive-modelling-without-prediction": 45,
    "paper-visualisation-quality-search-and-classify": "classify+-0.5",
    "paper-visualisation-quality-high-res-request": "highres+1.5",
    "paper-aamas-demo-overview": 14,
    "paper-aamas-demo-classify-early": "sharp+2.0",
    "paper-aamas-demo-human-vs-auto": 10,
    "paper-adaptive-workload-heatmap": "heat+3.0",
    "paper-digital-twin-operator": "overlays+2.0",
    "paper-digital-twin-analyst": "triage+-0.6",
    "paper-digital-twin-ground-teams": 20,
    "paper-digital-twin-roads-operator": "overlays+3.0",
    "paper-digital-twin-roads-analyst": "trucks+2.0",
    "paper-digital-twin-roads-ground-teams": "zoom+6.0",
}
# loop name -> (clip, start, end)
LOOP = {
    "paper-swarm-size-workload-loop": ("paper-swarm-size-workload-task", "deg1+-3.5", "deg1+4.0"),
    "paper-user-study-predictive-modelling-loop": ("paper-user-study-predictive-modelling-with-prediction", "add1+-1.0", "add1+10.0"),
    # low-resolution scan, then the same scan once the high-resolution image has arrived
    "paper-visualisation-quality-loop": ("paper-visualisation-quality-high-res-request", [("low+0.2", "low+3.2"), ("highres+0.0", "highres+4.5")]),
    "paper-aamas-demo-loop": ("paper-aamas-demo-classify-early", "open+0.0", "open+9.0"),
    "paper-adaptive-workload-loop": ("paper-adaptive-workload-heatmap", "heat+0.0", "heat+10.0"),
}


def ff(*args):
    subprocess.check_call(["ffmpeg", "-y", "-loglevel", "error", *args])


def at(marks, dur, spec):
    if isinstance(spec, (int, float)):
        t = float(spec)
    else:
        name, off = spec.split("+")
        if name not in marks:
            raise KeyError(f"mark {name} not recorded")
        t = marks[name] + float(off)
    return max(0.0, min(t, dur - 0.05))


def main():
    src, dst = sys.argv[1], sys.argv[2]
    only = set(sys.argv[3:])
    os.makedirs(dst, exist_ok=True)
    os.makedirs(SITE_MEDIA, exist_ok=True)
    for clip, pspec in POSTER.items():
        if only and clip not in only:
            continue
        m = os.path.join(src, clip + ".mp4")
        if not os.path.exists(m):
            print("missing", clip)
            continue
        info = json.load(open(os.path.join(src, clip + ".marks.json")))
        marks, dur = info["marks"], info["duration"]
        shutil.copy(m, os.path.join(dst, clip + ".mp4"))
        t = at(marks, dur, pspec)
        ff("-ss", f"{t:.3f}", "-i", m, "-frames:v", "1", os.path.join(dst, clip + "-poster.png"))
        ff("-i", m, "-vf", "scale=1280:720", "-an", "-c:v", "libx264", "-preset", "slow", "-crf", "27",
           "-pix_fmt", "yuv420p", "-movflags", "+faststart", os.path.join(SITE_MEDIA, clip + ".mp4"))
        ff("-ss", f"{t:.3f}", "-i", m, "-frames:v", "1", "-vf", "scale=1280:720", "-c:v", "libwebp", "-quality", "80",
           os.path.join(SITE_MEDIA, clip + "-poster.webp"))
        print("poster", clip, round(t, 1))
    for name, (clip, *span) in LOOP.items():
        if only and clip not in only:
            continue
        m = os.path.join(src, clip + ".mp4")
        if not os.path.exists(m):
            continue
        info = json.load(open(os.path.join(src, clip + ".marks.json")))
        segs = span[0] if len(span) == 1 else [tuple(span)]
        segs = [(at(info["marks"], info["duration"], a), at(info["marks"], info["duration"], b)) for a, b in segs]
        out = os.path.join(dst, name + ".mp4")
        inputs, parts = [], []
        for i, (t0, t1) in enumerate(segs):
            inputs += ["-ss", f"{t0:.3f}", "-t", f"{t1 - t0:.3f}", "-i", m]
            parts.append(f"[{i}:v]scale=1280:720,fps=30,setpts=PTS-STARTPTS[v{i}]")
        fc = ";".join(parts) + ";" + "".join(f"[v{i}]" for i in range(len(segs))) + f"concat=n={len(segs)}:v=1:a=0[out]"
        for crf in (23, 27, 31):
            ff(*inputs, "-filter_complex", fc, "-map", "[out]", "-an", "-c:v", "libx264", "-preset", "slow",
               "-crf", str(crf), "-pix_fmt", "yuv420p", "-movflags", "+faststart", out)
            if os.path.getsize(out) < 8 * 1024 * 1024:
                break
        t1, t0 = sum(b - a for a, b in segs), 0
        print("loop", name, round(t1 - t0, 1), "s", round(os.path.getsize(out) / 1e6, 1), "MB")


if __name__ == "__main__":
    main()

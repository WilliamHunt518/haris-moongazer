#!/usr/bin/env python3
"""Flies whole scan missions with the test companion, with one that sends no pictures, and without one, side by side.

  (cd server && ./gradlew installDist)
  python3 tools/world/check_companion.py

With the companion every scan must show its picture; in the other two every scan must show the scenario's own image.
Python 3 standard library only; about a minute. It starts its own HARIS servers, on ports 45310 to 45312."""
import json
import os
import pathlib
import subprocess
import sys
import tempfile
import threading
import time
import urllib.parse
import urllib.request

sys.path.insert(0, str(pathlib.Path(__file__).parent))
import test_companion  # noqa: E402

SERVER = pathlib.Path(__file__).resolve().parents[2] / "server"
SCENARIO = "ResolutionStudy_ComplexHigh.json"
failed = []


def check(what, ok, saw=None):
    print("  ok  " if ok else " FAIL ", what, "" if ok or saw is None else "\n        saw: %s" % (saw,), flush=True)
    if not ok:
        failed.append(what)


def http(base, path, **form):
    with urllib.request.urlopen(base + path, urllib.parse.urlencode(form).encode(), timeout=10) as r:
        return r.read().decode()


def get(url):
    with urllib.request.urlopen(url, timeout=10) as r:
        return r.headers["Content-Type"], r.read()


def picture(base, src):
    """A picture as the browser gets it, with what the operator may know about it."""
    kind, data = get(base + "/" + src)
    return kind, len(data), json.loads(get(base + "/" + src + "/about")[1])


def state(base):
    return json.loads(get(base + "/state.json")[1])


def fly(base, kind, targets, seen, seconds):
    """Sends the drones to scan the targets and notes each target's image for this kind of scan."""
    for t in targets:
        http(base, "/tasks", type=kind, lat=t["coordinate"]["latitude"], lng=t["coordinate"]["longitude"])
    ids, end, planned = {t["id"] for t in targets}, time.time() + seconds, 0
    while time.time() < end and not ids <= set(seen):
        s = state(base)
        for i, src in s["storedImages"].items():
            if i in ids and (kind == 5 or i in s["deepScannedIds"]):
                seen.setdefault(i, src)
        if time.time() - planned > 2:
            http(base, "/allocation/auto-allocate")
            http(base, "/allocation/confirm")
            planned = time.time()
        time.sleep(0.3)


def mission(name, port, companion):
    base, folder = "http://localhost:%d" % port, tempfile.mkdtemp()
    for f in ("web", "loggingForStudy.properties"):
        os.symlink(SERVER / f, folder + "/" + f)
    os.mkdir(folder + "/log")
    out = open(folder + "/server.out", "w")
    server = subprocess.Popen([str(SERVER / "build/install/haris-moongazer/bin/haris-moongazer"), str(port)], cwd=folder, stdout=out, stderr=out)
    stop, said, r = threading.Event(), [], {"name": name, "low": {}, "high": {}, "folder": folder}
    try:
        for _ in range(60):
            try:
                state(base)
                break
            except OSError:
                time.sleep(0.5)
        http(base, "/mode/scenario", **{"file-name": SCENARIO})
        if companion is not None:
            threading.Thread(target=test_companion.follow, args=(test_companion.Haris(base), name),
                             kwargs={"stop": stop.is_set, "say": lambda *a: said.append(" ".join(map(str, a))), **companion}, daemon=True).start()
        http(base, "/mode/scenario/registerUser", userName="check")
        http(base, "/mode/scenario/start")
        http(base, "/mode/timing", speed=8)
        r["altitude"] = {a["altitude"] for a in state(base)["agents"] if "altitude" in a}
        targets = state(base)["targets"][:5]
        fly(base, 5, targets, r["low"], 40)
        fly(base, 4, targets[:3], r["high"], 50)
        r["pictures"] = {src: picture(base, src) for src in [*r["low"].values(), *r["high"].values()] if src.startswith("companion/")}
        r["log"] = "".join(f.read_text(errors="replace") for f in pathlib.Path(folder, "log").glob("check-*.log"))
    finally:
        stop.set()
        server.terminate()
        server.wait(10)
    r["said"] = said
    results[name] = r


results = {}
runs = [("with a companion", {}), ("with one that sends nothing", {"ignore": 1}), ("without one", None)]
threads = [threading.Thread(target=mission, args=(name, 45310 + i, how)) for i, (name, how) in enumerate(runs)]
for t in threads:
    t.start()
for t in threads:
    t.join()

for name, _ in runs:
    r = results.get(name)
    print(name)
    if not r or "log" not in r:
        check("the mission ran", False, r)
        continue
    check("every low scan arrived (5)", len(r["low"]) == 5, r["low"])
    check("every high scan arrived (3)", len(r["high"]) == 3, r["high"])
    if name == "with a companion":
        check("each one shows the companion's own picture", len(r["pictures"]) == 8, [r["low"], r["high"]])
        check("the pictures are PNGs", all(p[0] == "image/png" and p[1] > 200 for p in r["pictures"].values()), r["pictures"])
        abouts = [p[2] for p in r["pictures"].values()]
        check("each was taken at 30 m with the target in view", all(a["height"] == 30 and len(a["detections"]) == 1 for a in abouts), abouts)
        check("the target is in the middle", all(abs(d["box"][0] + d["box"][2] / 2 - .5) < .2 and abs(d["box"][1] + d["box"][3] / 2 - .5) < .3
                                                 for a in abouts for d in a["detections"]), abouts)
        check("nothing tells the operator the truth", not any("real" in a or "visible" in a for a in abouts), abouts)
        check("the log ties each picture to its drone", r["log"].count("; CMPSCN; ") == 8, r["log"].count("; CMPSCN; "))
    else:
        check("each one shows the scenario's own image", all(p.startswith("images/") for p in [*r["low"].values(), *r["high"].values()]), [r["low"], r["high"]])
    if name == "without one":
        check("the log has nothing about companions", "; CMP" not in r["log"])
        check("drones keep the altitude they always had", r["altitude"] == {3.0}, r["altitude"])
    if any(f for f in failed):
        print("        server output and logs:", r["folder"], "\n        companion:", r["said"][-5:])
print("%d failed" % len(failed) if failed else "all held")
sys.exit(1 if failed else 0)

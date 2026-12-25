#!/usr/bin/env python3
"""Flies a simulated mission, then watches it again as the 3D companion would be shown it.

  (cd server && ./gradlew installDist)
  python3 tools/world/check_replay.py

The mission must be kept, listed and played back where it was flown; playing, pausing and moving about must work; the
mission that is running meanwhile must not notice; and a pretend real drone in the air must keep the 3D view for itself.
Python 3 standard library only; about a minute. It starts its own HARIS, on port 45320, with its own folder for flights."""
import json
import math
import os
import pathlib
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request

sys.path.insert(0, str(pathlib.Path(__file__).parent))
import test_companion  # noqa: E402

ROOT = pathlib.Path(__file__).resolve().parents[2]
SERVER = ROOT / "server"
SCENARIO = "Eardstapa_Test.json"
PORT = 45320
BASE = "http://localhost:%d" % PORT
failed = []


def check(what, ok, saw=None):
    print("  ok  " if ok else " FAIL ", what, "" if ok or saw is None else "\n        saw: %s" % (saw,), flush=True)
    if not ok:
        failed.append(what)


def form(path, **fields):
    with urllib.request.urlopen(BASE + path, urllib.parse.urlencode(fields).encode(), timeout=10) as r:
        return r.read().decode()


def get(path):
    with urllib.request.urlopen(BASE + path, timeout=10) as r:
        return json.loads(r.read())


def post(path, **body):
    """(status, answer) of a request as the Recorded flights page makes it."""
    req = urllib.request.Request(BASE + path, json.dumps(body).encode(), headers={"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=10) as r:
            return r.status, json.loads(r.read())
    except urllib.error.HTTPError as e:
        return e.code, json.loads(e.read() or b"{}")


def metres(a, b):
    return math.hypot((a["lat"] - b["lat"]) * 111320, (a["lng"] - b["lng"]) * 111320 * math.cos(math.radians(a["lat"])))


def fly(seconds, tasks=4):
    """Starts the scenario and sends its drones to the first targets, for so many seconds of the clock on the wall."""
    form("/mode/scenario", **{"file-name": SCENARIO})
    form("/mode/scenario/start")
    form("/mode/timing", speed=8)
    for t in get("/state.json")["targets"][:tasks]:
        form("/tasks", type=5, lat=t["coordinate"]["latitude"], lng=t["coordinate"]["longitude"])
    form("/allocation/auto-allocate")
    form("/allocation/confirm")
    time.sleep(seconds)


def raw(file):
    """The flight as it was written: {id: [(seconds, lat, lng, height, heading), ...]}."""
    lines = [json.loads(line) for line in file.read_text().splitlines()]
    first, ways = lines[1]["t"], {}
    for line in lines[1:]:
        for i, p in line.get("v", {}).items():
            ways.setdefault(i, []).append((line["t"] - first, *p[:4]))
    return lines[0], ways


folder = tempfile.mkdtemp()
for f in ("web", "loggingForStudy.properties"):
    os.symlink(SERVER / f, folder + "/" + f)
os.mkdir(folder + "/log")
flights = pathlib.Path(folder, "local-data", "flights")
out = open(folder + "/server.out", "w")
server = subprocess.Popen([str(SERVER / "build/install/haris-moongazer/bin/haris-moongazer"), str(PORT)], cwd=folder, stdout=out, stderr=out,
                          env={**os.environ, "HARIS_LOCAL_DATA": folder + "/local-data"})
drone = None
try:
    for _ in range(60):
        try:
            get("/state.json")
            break
        except OSError:
            time.sleep(0.5)

    print("Keeping a mission")
    fly(1)
    form("/reset")
    check("a mission of a few seconds isn't kept", not list(flights.glob("*.jsonl")), list(flights.glob("*")))
    fly(9)
    drones = len([a for a in get("/state.json")["agents"] if a.get("type") != "hub"])
    listed = get("/recordings")["flights"]
    check("it isn't offered while it is still being written", not [f for f in listed if f["source"] == "mission"], listed)
    form("/reset")
    files = list(flights.glob("*.jsonl"))
    check("one file is kept, on this computer only", len(files) == 1 and "Eardstapa-test" in files[0].name and "-real" not in files[0].name, files)
    head, ways = raw(files[0])
    check("it says the place, for the companion", head.get("terrain") == "terrain/Common.geojson" and head.get("centre") and len(head.get("targets", [])) > 3, head)
    listed = [f for f in get("/recordings")["flights"] if f["source"] == "mission"]
    check("the page lists it, with how long and how many", len(listed) == 1 and listed[0]["vehicles"] == drones == len(ways) and 40 < listed[0]["duration"] < 120
          and not listed[0]["real"] and listed[0]["metres"] > 50, (drones, listed))
    examples = [f for f in get("/recordings")["flights"] if f["source"] == "example"]
    check("and an example that comes with HARIS", len(examples) >= 1 and all(f["id"].startswith("example/") for f in examples), examples)

    print("Watching it again")
    haris = test_companion.Haris(BASE)
    haris.connect("check")
    before = haris.call("GET", "/companion/update")
    check("with nothing open, the companion is shown the mission", "recorded" not in before and before["vehicles"] == [], before)
    for bad in ("flight/nothing.jsonl", "flight/../../web/scenarios/Eardstapa_Test.json", "../server.out", ""):
        check("a file that wasn't listed can't be opened: %r" % bad, post("/recordings/open", id=bad)[0] == 404)
    status, now = post("/recordings/open", id=listed[0]["id"])
    check("it opens and plays", status == 200 and now["playing"] and now["speed"] == 1 and len(now["vehicles"]) == drones, now)
    update = haris.call("GET", "/companion/update")
    world = haris.call("GET", "/companion/world")
    check("the companion is told to read the place again", update["mission"] != before["mission"], (before["mission"], update["mission"]))
    check("and gets the flight's place and targets", world.get("recorded") and world["name"].startswith("Recorded: ") and world["terrain"] == "terrain/Common.geojson"
          and len(world["targets"]) == len(head["targets"]) and world["mission"] == update["mission"], world)
    check("and the flight's vehicles, with no scans to take", update.get("recorded") and len(update["vehicles"]) == drones and update["scans"] == []
          and all(set(v) >= {"id", "kind", "real", "lat", "lng", "height", "heading"} for v in update["vehicles"]), update)

    check("and each vehicle's whole way, for a line in the air", len(world["paths"]) == drones and all(set(p["points"][0]) == {"lat", "lng", "height", "t"} for p in world["paths"]), world.get("paths"))
    one = update["vehicles"][0]["id"]
    check("the page says which vehicle the 3D window follows", post("/recordings/set", follow=one)[1].get("follow") == one and haris.call("GET", "/companion/update").get("follow") == one
          and "follow" not in post("/recordings/set", follow="")[1] and "follow" not in haris.call("GET", "/companion/update"))
    worst = 0
    for t in (0, 7.5, 20.25, 33.1, listed[0]["duration"]):
        post("/recordings/set", playing=False, t=t)
        update = haris.call("GET", "/companion/update")
        for v in update["vehicles"]:
            # Where the file has it: on the line between the positions before and after
            way = ways[v["id"]]
            a = max((p for p in way if p[0] <= t + 1e-6), key=lambda p: p[0])
            later = [p for p in way if p[0] > t + 1e-6]
            b = min(later, key=lambda p: p[0]) if later and min(later, key=lambda p: p[0])[0] - a[0] <= 2 else a
            f = (t - a[0]) / (b[0] - a[0]) if b is not a else 0
            worst = max(worst, metres(v, {"lat": a[1] + (b[1] - a[1]) * f, "lng": a[2] + (b[2] - a[2]) * f}))
        check("paused at %.1f s, the clock stands there" % t, abs(update["time"] - t) < 1e-6 and update["running"] is False, update["time"])
    check("every vehicle is where the file has it (worst %.2f m)" % worst, worst < 0.05, worst)
    moved = max(metres(ways[i][0] and {"lat": ways[i][0][1], "lng": ways[i][0][2]}, {"lat": ways[i][-1][1], "lng": ways[i][-1][2]}) for i in ways)
    check("and the drones did go somewhere (%.0f m)" % moved, moved > 50, moved)
    check("a drone flies at the scenario's height", all(v["height"] == 40 for v in update["vehicles"] if v["kind"] == "air"), update["vehicles"])

    post("/recordings/set", t=5, speed=10, playing=True)
    time.sleep(1.5)
    t = get("/recordings/now")["t"]
    check("at ten times the speed, a second and a half is about 15 s (%.1f)" % (t - 5), 12 < t - 5 < 22, t)
    check("a speed that isn't offered is refused", post("/recordings/set", speed=1000)[0] == 400)
    post("/recordings/set", t=listed[0]["duration"] - 1)
    time.sleep(0.5)
    now = get("/recordings/now")
    check("it stops at the end", not now["playing"] and abs(now["t"] - listed[0]["duration"]) < 1e-6, now)
    check("and play starts it again from the beginning", post("/recordings/set", playing=True)[1]["t"] < 5)
    tracks = get("/recordings/tracks")
    check("the page gets each vehicle's way to draw", len(tracks["tracks"]) == drones and all(k["points"] for k in tracks["tracks"]) and max(len(k["points"]) for k in tracks["tracks"]) > 5, tracks)
    check("asking for the view from a vehicle of the flight", post("/recordings/look", agent=update["vehicles"][0]["id"], view="chase")[0] == 200
          and [c for c in haris.call("GET", "/companion/update")["cameras"] if c["agent"] == update["vehicles"][0]["id"] and c.get("view") == "chase"])
    check("but not from one that isn't in it", post("/recordings/look", agent="Nobody")[0] == 404)

    print("The mission meanwhile")
    post("/recordings/set", playing=False, t=10)
    shown = haris.call("GET", "/companion/update")["vehicles"]
    fly(3)
    live = [a for a in get("/state.json")["agents"] if a.get("type") != "hub"]
    again = haris.call("GET", "/companion/update")
    check("a mission can run while a flight is watched, and the companion keeps the flight", again.get("recorded") and again["vehicles"] == shown and len(live) == drones, again)
    status, now = post("/recordings/close")
    update = haris.call("GET", "/companion/update")
    check("closing it gives the companion the mission back", status == 200 and "open" not in now and "recorded" not in update and len(update["vehicles"]) == drones
          and update["mission"] != again["mission"] and update["running"], update)
    form("/reset")

    print("A real drone")
    form("/mode/scenario", **{"file-name": "RealVehicles_Test.json"})
    form("/mode/scenario/start")
    status, now = post("/recordings/open", id=listed[0]["id"])
    check("a flight is open", status == 200, now)
    drone = subprocess.Popen([sys.executable, str(ROOT / "tools/vehicles/fake_drone.py"), "--server", BASE, "--name", "Pretend"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    flying = None
    for _ in range(80):
        flying = get("/recordings/now").get("flying")
        if flying:
            break
        time.sleep(0.25)
    now = get("/recordings/now")
    update = haris.call("GET", "/companion/update")
    check("when a real drone takes off, the flight closes by itself", flying and "open" not in now, now)
    check("and the companion draws the real drone", "recorded" not in update and [v for v in update["vehicles"] if v["real"]], update)
    status, answer = post("/recordings/open", id=listed[0]["id"])
    check("no flight can be opened while it is in the air", status == 409 and flying in answer.get("error", ""), (status, answer))
    time.sleep(6)
    drone.terminate()
    drone.wait(10)
    form("/reset")
    real = [f for f in get("/recordings")["flights"] if f["real"]]
    check("a mission with a real drone in it is kept under a name that says so", len(real) == 1 and real[0]["id"].endswith("-real.jsonl"), [f["id"] for f in get("/recordings")["flights"]])
    log = "".join(f.read_text(errors="replace") for f in pathlib.Path(folder, "log").glob("*.log*"))
    check("the log has the opening and closing", log.count("; RPLON; ") == 2 and log.count("; RPLOFF; ") == 2 and "a real drone took off" in log, log.count("; RPLON; "))
finally:
    if drone and drone.poll() is None:
        drone.kill()
    server.terminate()
    server.wait(10)
if failed:
    print("        server output and logs:", folder)
print("%d failed" % len(failed) if failed else "all held")
sys.exit(1 if failed else 0)

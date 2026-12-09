#!/usr/bin/env python3
"""
Record a scenario run for the static demo (GitHub Pages).

Drives a running HARIS Moongazer server (./gradlew run, port 44101): loads a scenario, starts it, optionally runs
auto-allocation, and samples /state.json at a fixed rate of simulated time. Writes a gzipped JSON file that
server/web/app/replay.js plays back in the real interface.

Format: {"version":1, "id", "file", "title", "hz", "duration", "frames":[{"t": sim_seconds, "d": {changed keys}}]}
The first frame holds the full state; later frames hold only the top-level keys that changed.

Usage: python3 tools/record_replay.py --file PFM_SFV.json --id pfm-live --seconds 150 --out server/web/replays
       [--operator targets] [--allocate-every 15] [--hz 4]

--operator targets: a scripted operator adds a waypoint task on every target (or a ring of waypoints around the map
centre when the scenario has no targets) two seconds in, then runs auto-allocation and confirms it, and repeats the
allocation every --allocate-every seconds. PFM missions allocate themselves and need no operator.

--operator spread: large search areas, patrols and waypoints placed through the run at the times in SPREAD, each batch
allocated as it goes in, so the drones keep getting new work through the run (the operator-lens loops use this).

--operator banner: the digital twin chapter figure (two patrol loops and three search regions, BANNER below), placed
two seconds in and allocated, for the LinkedIn banner shot.

--operator pfmadd: for the package delivery missions (PFM_*.json), adds --adds drones from the hub early on, as the
operator's Add Agent button does, so more drones are out delivering (the LinkedIn banner shot).

--operator teams: for the team heatmaps (heatmapUI "teams" or "lens"), every --allocate-every seconds each team with
nothing to do is sent to the nearest mission (spawn batch) that no team is on, the way an operator drags it there.

--operator triage: for scan review and triage (usecase.json). Like "targets", plus what the browser and operator do in a
live run: a target is revealed (scanned) once a drone flies within 50 m of it, and each scan that arrives is triaged
--triage-delay seconds later, cycling high, medium and low priority, so the ground vehicles respond.
"""
import argparse, gzip, json, math, os, time, urllib.parse, urllib.request

BASE = "http://localhost:44101"
# Keys that the client never needs, or that change every frame without being drawn
DROP = {"prov_doc", "userName", "loggingById", "nextFileName"}
# Large keys that change often but only feed slow overlays: keep at most one update per this many sim seconds
THROTTLE = {"hazardHits": 15.0}


def post(path, data=None):
    body = urllib.parse.urlencode(data or {}).encode()
    req = urllib.request.Request(BASE + path, data=body, method="POST")
    with urllib.request.urlopen(req, timeout=30) as r:
        return r.read()


def state():
    with urllib.request.urlopen(BASE + "/state.json", timeout=30) as r:
        return json.loads(r.read())


def operator_tasks(s):
    """Waypoint tasks for the scripted operator: one per target, else a ring around the map centre."""
    pts = [(t["coordinate"]["latitude"], t["coordinate"]["longitude"]) for t in s.get("targets") or []]
    if not pts:
        c = s.get("gameCentre") or (s.get("hub") or {}).get("coordinate") or {}
        lat, lng = c.get("latitude"), c.get("longitude")
        if lat is None:
            return []
        r = 300.0
        for i in range(8):
            a = 2 * math.pi * i / 8
            pts.append((lat + r * math.cos(a) / 111320.0, lng + r * math.sin(a) / (111320.0 * math.cos(math.radians(lat)))))
    return pts


# --operator spread: (sim second, kind, centre metres east, metres north, size) from the scenario centre. Large search
# areas over the fires in Demos/OperatorLenses.json, a patrol and the odd waypoint; drones left without a task flock.
SPREAD = [(2, "region", -195, 135, 170), (2, "region", 195, 165, 160), (2, "region", 135, -170, 170),
          (2, "patrol", -190, -150, 160), (2, "patrol", 30, 20, 200), (20, "region", -45, 250, 140), (26, "wp", 285, 0, 0),
          (32, "region", 300, -60, 130), (38, "wp", -300, 15, 0), (44, "patrol", -40, -280, 150)]


# --operator banner: the digital twin chapter figure, staged on Demos/OperatorLenses.json for the LinkedIn banner shot.
# Two closed patrol loops (the last point repeats the first) that share a middle leg and run through the fires, and three search regions; (sim second, kind,
# points in metres east and north of the scenario centre), a region as (centre east, centre north, size).
BANNER = [(2, "patrol", [(-290, 150), (-40, 200), (-40, -230), (-250, -160), (-290, 150)]),
          (2, "patrol", [(-40, 200), (210, 200), (240, -110), (-40, -110), (-40, 200)]),
          (2, "region", (-165, 10, 130)), (2, "region", (105, 60, 150)), (2, "region", (95, -210, 120))]


def banner_tasks(s):
    c = s.get("gameCentre") or (s.get("hub") or {}).get("coordinate") or {}
    lat, lng = c.get("latitude"), c.get("longitude")
    k = 111320.0 * math.cos(math.radians(lat))
    pt = lambda e, n: (lat + n / 111320.0, lng + e / k)
    out = []
    for at, kind, geo in BANNER:
        if kind == "patrol":
            out.append((at, "/tasks/patrol", {"path": ",".join(str(v) for e, n in geo for v in pt(e, n))}))
        else:
            e, n, size = geo
            corners = [pt(e - size / 2, n + size / 2), pt(e + size / 2, n + size / 2), pt(e + size / 2, n - size / 2), pt(e - size / 2, n - size / 2)]
            out.append((at, "/tasks/region", {"corners": ",".join(str(v) for p in corners for v in p)}))
    return out


def spread_tasks(s):
    c = s.get("gameCentre") or (s.get("hub") or {}).get("coordinate") or {}
    lat, lng = c.get("latitude"), c.get("longitude")
    k = 111320.0 * math.cos(math.radians(lat))
    out = []
    for at, kind, e, n, size in SPREAD:
        la, ln = lat + n / 111320.0, lng + e / k
        h, w = size / 2 / 111320.0, size / 2 / k
        corners = (la + h, ln - w, la + h, ln + w, la - h, ln + w, la - h, ln - w)
        if kind == "wp":
            out.append((at, "/tasks", {"type": 0, "lat": la, "lng": ln}))
        elif kind == "patrol":
            out.append((at, "/tasks/patrol", {"path": ",".join(str(v) for v in corners)}))
        else:
            out.append((at, "/tasks/region", {"corners": ",".join(str(v) for v in corners)}))
    return out


def allocate():
    post("/allocation/auto-allocate")
    post("/allocation/confirm")


def send_idle_teams(s):
    """Scripted operator for the team heatmaps: send each idle team to the nearest uncovered mission."""
    alloc = s.get("allocation") or {}
    teams = {}
    for ag in s.get("agents") or []:
        if ag.get("hub"):
            continue
        key = ",".join(sorted(ag.get("agentTeam") or [ag["id"]]))
        teams.setdefault(key, []).append(ag)
    missions = {}
    for t in s.get("tasks") or []:
        g = t.get("taskGroup", -1)
        if g is not None and g >= 0:
            missions.setdefault(g, []).append(t)
    covered = {next((t["taskGroup"] for t in s["tasks"] if t["id"] == tid), None) for tid in alloc.values()}
    for key, ags in teams.items():
        if any(a["id"] in alloc or a.get("taskQueue") for a in ags):
            continue
        lat = sum(a["coordinate"]["latitude"] for a in ags) / len(ags)
        lng = sum(a["coordinate"]["longitude"] for a in ags) / len(ags)
        free = [g for g in missions if g not in covered]
        if not free:
            return
        g = min(free, key=lambda g: sum((t["coordinate"]["latitude"] - lat) ** 2 + (t["coordinate"]["longitude"] - lng) ** 2 for t in missions[g]))
        ids = ",".join(a["id"] for a in ags)
        if s.get("heatmapUI") == "lens":
            post("/allocation/teamAllocate", {"agentIds": ids, "taskGroup": g})
        else:  # the 2024 team heatmap's drag
            post("/allocation/groupAllocate", {"agentIds": ids, "taskGroupIndex": g})
        covered.add(g)


def dist_m(a, b):
    lat = math.radians((a["latitude"] + b["latitude"]) / 2)
    dy = (a["latitude"] - b["latitude"]) * 111320.0
    dx = (a["longitude"] - b["longitude"]) * 111320.0 * math.cos(lat)
    return math.hypot(dx, dy)


class Triage:
    """Scripted reveal and triage, as the browser and the operator do it in a live run."""
    REVEAL_M = 50  # MapTargetController.revealDistance

    def __init__(self, delay):
        self.delay, self.revealed, self.seen, self.n = delay, set(), {}, 0

    def step(self, s, t):
        scouts = [a for a in s.get("agents") or [] if a.get("type") not in ("programmed", "groundAgent", "hub") and not a.get("hub")]
        for tg in s.get("targets") or []:
            if tg["id"] in self.revealed or tg.get("visible"):
                continue
            if any(dist_m(a["coordinate"], tg["coordinate"]) < self.REVEAL_M for a in scouts):
                self.revealed.add(tg["id"])
                post("/targets/reveal/" + urllib.parse.quote(tg["id"]))
        for tid, ref in list((s.get("storedImages") or {}).items()):
            first = self.seen.setdefault(tid, t)
            if t - first >= self.delay:
                prio = (3, 2, 1)[self.n % 3]
                self.n += 1
                try:
                    post("/review/classify", {"ref": ref, "priority": prio})
                except Exception as e:
                    print("not triaged:", e)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--file", required=True, help="scenario file in server/web/scenarios")
    ap.add_argument("--id", required=True, help="replay id (file name without extension)")
    ap.add_argument("--title", default=None)
    ap.add_argument("--seconds", type=float, default=120, help="simulated seconds to record")
    ap.add_argument("--hz", type=float, default=4, help="frames per simulated second")
    ap.add_argument("--speed", type=float, default=1, help="simulation speed while recording")
    ap.add_argument("--operator", choices=["none", "targets", "spread", "teams", "triage", "banner", "pfmadd"], default="none")
    ap.add_argument("--hazard-every", type=float, default=15, help="sim seconds between hazard heatmap updates")
    ap.add_argument("--allocate-every", type=float, default=15)
    ap.add_argument("--triage-delay", type=float, default=4, help="seconds a scan waits before the operator triages it")
    ap.add_argument("--adds", type=int, default=6, help="--operator pfmadd: drones to add from the hub")
    ap.add_argument("--out", default="server/web/replays")
    a = ap.parse_args()

    post("/reset")
    post("/mode/scenario", {"file-name": a.file})
    # Record faster than real time where nothing depends on wall-clock time (PFM's PRISM calls do, so use 1 there)
    post("/mode/timing", {"speed": a.speed, "tickRate": 10})
    post("/mode/scenario/registerUser", {"userName": "replay"})
    first = {k: v for k, v in state().items() if k not in DROP}  # before start: shows the briefing panel
    post("/mode/scenario/start")

    next_alloc = 2.0 if a.operator in ("targets", "teams", "triage") else float("inf")
    spread = []  # --operator spread: tasks still to place
    THROTTLE["hazardHits"] = a.hazard_every
    triage = Triage(a.triage_delay) if a.operator == "triage" else None
    placed = False
    adds = 0
    last_sent = {}
    frames = [{"t": 0, "d": first}]
    prev = {k: json.dumps(v, sort_keys=True) for k, v in first.items()}
    step, next_t = 1.0 / a.hz, 0.0
    while True:
        s = state()
        t = s.get("time", 0)
        if t + 1 < frames[-1]["t"]:
            break  # the scenario hit its own time limit and the server reset it
        if triage:
            triage.step(s, t)
        if t >= next_alloc and a.operator == "teams":
            send_idle_teams(s)
            next_alloc = t + min(a.allocate_every, 5)
        elif a.operator == "pfmadd":
            if adds < a.adds and t >= 3 + 2 * adds:
                post("/agents/hubspawn")
                adds += 1
        elif a.operator in ("spread", "banner"):
            if not placed:
                spread, placed = (banner_tasks(s) if a.operator == "banner" else spread_tasks(s)), True
            if spread and t >= spread[0][0]:
                try:
                    while spread and t >= spread[0][0]:
                        post(*spread.pop(0)[1:])
                    allocate()
                except Exception as e:
                    print("task not added:", e)
        elif t >= next_alloc:
            if not placed:
                for lat, lng in operator_tasks(s):
                    try:
                        post("/tasks", {"type": 0, "lat": lat, "lng": lng})
                    except Exception as e:
                        print("task not added:", e)
                placed = True
            allocate()
            next_alloc = t + a.allocate_every
        if t >= next_t or not s.get("inProgress", True):
            s = {k: v for k, v in s.items() if k not in DROP}
            enc = {k: json.dumps(v, sort_keys=True) for k, v in s.items()}
            d = {}
            for k in s:
                if prev.get(k) == enc[k]:
                    continue
                if k in THROTTLE and t - last_sent.get(k, -1e9) < THROTTLE[k]:
                    continue  # leave prev as it was so the change goes out later
                d[k] = s[k]
                prev[k] = enc[k]
                last_sent[k] = t
            frames.append({"t": round(t, 2), "d": d})
            next_t = t + step
            if t >= a.seconds or not s.get("inProgress", True):
                break
        time.sleep(0.02)

    # End of the recording: the interface shows its normal end-of-scenario panel
    frames.append({"t": frames[-1]["t"] + step, "d": {"inProgress": False}})
    out = {"version": 1, "id": a.id, "file": a.file, "title": a.title or first.get("gameId", a.id),
           "hz": a.hz, "duration": frames[-1]["t"], "frames": frames}
    os.makedirs(a.out, exist_ok=True)
    path = os.path.join(a.out, a.id + ".json.gz")
    with gzip.open(path, "wt", encoding="utf-8", compresslevel=9) as f:
        json.dump(out, f, separators=(",", ":"))
    post("/reset")
    post("/mode/timing", {"speed": 1})
    print(f"{path}: {len(frames)} frames, {frames[-1]['t']:.0f} s, {os.path.getsize(path) / 1024:.0f} KB")


if __name__ == "__main__":
    main()

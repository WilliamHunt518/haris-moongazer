"""The test flight screen's thinking (watch.html, through fleet.py): is it ready to go, how is it flying, and what flew before.

It only reads what each radio link's adapter last reported. It sends nothing to a drone.

  * go(): the list a pilot goes through on the ground. What HARIS can see is filled in; the rest is the pilot's to tick.
  * verdict(): one plain line about a flight in progress. The radio link brings tilt a few times a second, which shows
    drifting, wandering height and slow rocking. Fast shaking doesn't show at that rate: only the drone's own log has it.
  * Flights: every armed spell of every drone, kept as local-data/drones/flights/<board>/<when>.json. No positions in it,
    only distances from where the drone was armed.

The limits below are first guesses for a 3 inch quad at head height. Change them as flights show what is normal.
"""
import json
import re
import time
from pathlib import Path

HEARD = 3.0             # seconds since the drone was last heard that still count as a live link
SATELLITES, HDOP = 8, 1.5
BATTERY = 0.5           # below this share, don't start a test flight
GROUND = 0.3            # metres: lower than this is "on the ground"
TILT_RATE = 2.0         # tilt readings a second needed to say anything about rocking
STEADY, GENTLE, A_LOT = 6.0, 15.0, 30.0         # degrees a tilt swings within five seconds
TURNS = 3               # changes of direction within five seconds that make a swing "rocking" and not leaning into a move
HOLDING, WANDERING = 0.5, 1.5                   # metres the height swings within five seconds


def go(link, drone):
    """The list before a flight: [{"what", "ok": True, False or None (can't tell), "note"}], and whether HARIS sees a reason to wait."""
    k, rows = link or {}, []

    def row(what, ok, note=""):
        rows.append({"what": what, "ok": ok, "note": note})
    still = [w for w in drone.get("open") or [] if "calibrated" not in w] + ["calibrate the " + c for c in drone.get("calibrate") or []]
    row("Ready-to-fly list complete", not still, "Still to do: %s. Plug it in by USB." % "; ".join(still).lower() if still else "")
    heard = k.get("heard") is not None and k["heard"] <= HEARD
    row("Heard on its radio link", heard, "" if heard else "Nothing is arriving from the drone. Is its battery in, and is the remote on?")
    if not heard:
        return rows, "Not yet: HARIS can't hear the drone, so it can't check the rest."
    gps = (k.get("fix") or 0) >= 3 and (k.get("satellites") or 0) >= SATELLITES and (k.get("hdop") or 99) <= HDOP
    row("GPS: %d satellites, %s" % (k.get("satellites") or 0, "3D position" if (k.get("fix") or 0) >= 3 else "no position yet"), gps,
        "" if gps else "Wait outdoors with a clear view of the sky. Loiter and the geofence need a good position.")
    battery = k.get("battery")
    row("Battery %s" % ("%d%%" % round(battery * 100) if battery is not None else "unknown"), None if battery is None else battery >= BATTERY,
        "The drone doesn't report its battery level. Check the pack yourself." if battery is None
        else "" if battery >= BATTERY else "Start a test flight on a fuller pack.")
    for text in k.get("prearm") or []:
        row("The drone says: \"%s\"" % text, False, "Its own check before arming. It won't arm until this clears.")
    if not k.get("prearm"):
        row("No complaint from the drone's own checks in the last 45 seconds", True)
    row("Mode switch reads %s" % (k.get("mode") or "?"), None, "Start in the mode you mean to fly.")
    row("Disarmed", not k.get("armed"), "It is armed." if k.get("armed") else "")
    bad = [r for r in rows if r["ok"] is False]
    return rows, "Not yet. First: %s" % (bad[0]["note"] or bad[0]["what"]) if bad else None


def verdict(k):
    """One plain line about a drone that is armed, and how worrying it is: (text, "ok", "warn" or "bad"). None when disarmed."""
    if not k.get("armed"):
        return None
    if k.get("heard") is None or k["heard"] > HEARD:
        return "Nothing heard for %d seconds. Fly it by eye." % round(k.get("heard") or 0), "bad"
    s, height = k.get("steady") or {}, k.get("alt")
    if height is None or height < GROUND:
        return "Armed, on the ground.", "ok"
    swing = s.get("height")
    climb = s.get("climb") or 0.0
    if swing is not None and swing > HOLDING and abs(climb) >= 0.8 * swing:
        up, tone = ("Climbing" if climb > 0 else "Coming down"), "ok"         # one way only: on purpose, as far as can be seen
    else:
        up = ("Holding height" if swing is not None and swing <= HOLDING else "Height wandering by %.1f m" % swing if swing is not None
              and swing <= WANDERING else "Height swinging by %.1f m" % swing if swing is not None else "Height unknown")
        tone = "ok" if swing is not None and swing <= HOLDING else "warn"
    if (s.get("rate") or 0) < TILT_RATE:
        return up + ". Tilt isn't arriving often enough to judge rocking; the log will tell.", tone
    roll, pitch = s.get("roll") or 0.0, s.get("pitch") or 0.0
    way = "side to side" if roll >= pitch else "forwards and back"
    most = max(roll, pitch)
    if most <= STEADY:
        return up + ". Level and steady.", tone
    if (s.get("rollTurns" if roll >= pitch else "pitchTurns") or 0) < TURNS:
        # A lean one way and back: what moving off, stopping or a gust looks like
        return up + ". Leaning %s%s." % ("hard " if most > A_LOT else "", "to one side" if roll >= pitch else "forwards or back"), "warn" if most > A_LOT or tone == "warn" else "ok"
    if most <= GENTLE:
        return up + ". Rocking gently %s." % way, "warn" if tone == "warn" else "ok"
    if most <= A_LOT:
        return up + ". Rocking a lot %s." % way, "warn"
    return up + ". Tilting hard %s: think about landing." % way, "bad"


class Flights:
    """Every armed spell of every drone heard on a link, written down as it happens."""

    def __init__(self, folder):
        self.folder, self.now, self.goals, self.read = Path(folder), {}, {}, {}

    def goal(self, board, text):
        self.goals[board] = str(text or "").strip()[:200]

    def sample(self, links):
        """Called once a second with what each link's adapter last reported."""
        for k in links:
            board = k.get("board")
            if not board or k.get("heard") is None:
                continue
            f = self.now.get(board)
            if k.get("armed") and k["heard"] <= HEARD:
                if not f:
                    f = self.now[board] = {"drone": k.get("name"), "board": board, "began": time.strftime("%Y-%m-%d %H:%M:%S"), "started": time.time(),
                                           "goal": self.goals.get(board, ""), "batteryStart": k.get("battery"), "rows": [], "said": {}}
                s, said = k.get("steady") or {}, verdict(k)
                f["rows"].append({"t": round(time.time() - f["started"]), "height": k.get("alt"), "tilt": s.get("tilt"), "roll": s.get("roll"),
                                  "pitch": s.get("pitch"), "heightSwing": s.get("height"), "drift": k.get("drift"), "mode": k.get("mode"),
                                  "battery": k.get("battery"), "said": said[0] if said else None})
                if said and (k.get("alt") or 0) >= GROUND:
                    f["said"][said[0]] = f["said"].get(said[0], 0) + 1
                f["batteryEnd"] = k.get("battery")
                if len(f["rows"]) % 10 == 1:
                    self.write(f)                   # so that a flat laptop battery loses ten seconds at most
            elif f and not k.get("armed"):
                self.write(self.now.pop(board))

    @staticmethod
    def summary(f):
        up = [r for r in f["rows"] if (r["height"] or 0) >= GROUND]
        most = lambda key: max([r[key] for r in up if r[key] is not None], default=None)
        return {"began": f["began"], "goal": f.get("goal", ""), "armedSeconds": f["rows"][-1]["t"] if f["rows"] else 0, "airSeconds": len(up),
                "highest": most("height"), "mostTilt": most("tilt"), "farthest": most("drift"),
                "modes": sorted({r["mode"] for r in up if r["mode"]}),
                "batteryUsed": round((f["batteryStart"] - f["batteryEnd"]) * 100) if f.get("batteryStart") is not None and f.get("batteryEnd") is not None else None,
                "mostlySaid": max(f["said"], key=f["said"].get) if f.get("said") else None}

    def path(self, board):
        return self.folder / re.sub(r"[^\w-]", "_", board)

    def write(self, f):
        folder = self.path(f["board"])
        folder.mkdir(parents=True, exist_ok=True)
        out = dict({k: v for k, v in f.items() if k != "started"}, summary=self.summary(f))
        (folder / (f["began"].replace(":", "") + ".json")).write_text(json.dumps(out, indent=1), encoding="utf-8")

    def earlier(self, board, most=6):
        """The last few flights of this drone, newest first: their summaries."""
        files = sorted(self.path(board).glob("*.json"), reverse=True)[:most] if self.path(board).exists() else []
        stamp = [(f.name, f.stat().st_mtime) for f in files]
        if self.read.get(board, (None,))[0] == stamp:       # asked twice a second; read only when a file has changed
            return self.read[board][1]
        out = []
        for file in files:
            try:
                out.append(json.loads(file.read_text(encoding="utf-8"))["summary"])
            except (OSError, ValueError, KeyError):
                pass
        self.read[board] = (stamp, out)
        return out

    def view(self, link, drone):
        """What the test flight screen shows for one drone."""
        board = drone["board"]
        said = verdict(link) if link else None
        before, wait = go(link, drone)
        return {"go": before, "wait": wait, "said": said, "goal": self.goals.get(board, ""), "earlier": self.earlier(board)}

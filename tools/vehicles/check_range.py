#!/usr/bin/env python3
"""Checks the range walk (range_walk.py and mavlink_adapter.py) against fake_walk.py. No hardware; takes about a minute.

  python tools/vehicles/check_range.py
"""
import csv
import subprocess
import sys
import tempfile
import time
from pathlib import Path
from types import SimpleNamespace

import fleet
import range_walk as rw
from mavlink_adapter import radio_dbm
import no_real_drones

no_real_drones.block()

HERE = Path(__file__).resolve().parent
failed = []


def check(what, ok, seen=""):
    print("  ok  " if ok else " FAIL ", what, "" if ok else seen, flush=True)
    if not ok:
        failed.append(what)


def states():
    s = {"silent": 0.2, "radioSilent": 0.3, "down": -70, "up": -68, "received": 100}
    check("good signal", rw.contact(True, s) == "good")
    check("weak in one direction is weak", rw.contact(True, dict(s, up=-100)) == "weak")
    check("many lost messages is weak", rw.contact(True, dict(s, received=60)) == "weak")
    check("remote heard, drone silent: the drone is lost", rw.contact(True, dict(s, silent=4)) == "lost")
    check("both silent: the laptop has lost the remote, not the drone", rw.contact(True, dict(s, silent=4, radioSilent=4)) == "noRadio")
    check("a module that never says it is there: can't tell", rw.contact(True, dict(s, silent=4, radioSilent=None)) == "silent")
    check("remote heard, no drone yet", rw.contact(True, dict(s, silent=None)) == "waiting")
    check("no adapter", rw.contact(False, {}) == "off")
    check("dBm: ends and unknown", [radio_dbm(v) for v in (0, 127, 254, 255)] == [-120, -85, -50, None])


def phone_walk(tmp):
    """The remote moves and the drone stays: distance comes from the phone and is known while the drone is lost."""
    w = rw.Walk(tmp / "phone", "x", "Drone 1", "remote")
    here = (51.0, -1.0)
    s = {"silent": 0.1, "position": here, "down": -70, "up": -70, "received": 100}
    w.add("good", s, (51.0 + 50 / 111320, -1.0))
    w.add("lost", dict(s, silent=3.1), (51.0 + 80 / 111320, -1.0))
    check("phone walk: distance from the phone", [x[2] for x in w.samples] == [50.0, 80.0], w.samples)
    check("phone walk: lost after 50 m", w.losses[0]["at"] == 50.0, w.losses)
    w.stop()


def drone_walk(tmp):
    """The drone moves. Coming back into range, something else of the drone's can get through before its position does."""
    w = rw.Walk(tmp / "drone", "x", "Drone 1", "drone")
    at = lambda m: (51.0 + m / 111320, -1.0)
    s = {"silent": 0.1, "down": -70, "up": -70, "received": 100}
    w.add("good", dict(s, position=at(0)), None)
    w.add("weak", dict(s, position=at(110)), None)
    w.add("lost", dict(s, silent=3.1, position=None), None)
    w.add("weak", dict(s, position=None), None)
    check("drone walk: back in contact before its position is known", w.losses[0]["until"] is not None and w.losses[0]["back"] is None, w.losses)
    w.add("weak", dict(s, position=at(100)), None)
    w.add("good", dict(s, position=at(60)), None)
    check("drone walk: where it came back is the first position after that", w.losses[0]["back"] == 100.0, w.losses)
    w.add("lost", dict(s, silent=3.1, position=None), None)
    w.add("weak", dict(s, position=None), None)
    w.add("lost", dict(s, silent=3.1, position=None), None)
    w.add("good", dict(s, position=at(20)), None)
    check("drone walk: lost again before a position came, each loss keeps its own", [x["back"] for x in w.losses] == [100.0, None, 20.0], w.losses)
    w.stop()


def full_walk(tmp):
    """Out of range and back, with the radio itself also off for a while near the start."""
    a = SimpleNamespace(server="http://127.0.0.1:9", data=tmp, key=None)
    link, rec = fleet.Link("udpin:127.0.0.1:14556", a), rw.Recorder(tmp / "range-walks")
    fake = subprocess.Popen([sys.executable, str(HERE / "fake_walk.py"), "--to", "udpout:127.0.0.1:14556", "--speed", "10", "--wait", "18",
                             "--out", "250", "--range", "120", "--radio-off", "10", "6"])
    try:
        t0, begun = time.time(), False
        while time.time() - t0 < 72:
            link.tend(keep=rec.recording(link.address))
            if not begun and rec.state(link)[2] in rw.IN_CONTACT:
                rec.act({"type": "walkStart", "address": link.address, "moving": "drone"}, [link])
                begun = True
            rec.sample([link])
            time.sleep(1)
        w = rec.walk
        check("the walk started", w is not None)
        if not w:
            return print("\n".join(link.log))
        seen = [x[1] for x in w.samples]
        check("the radio going quiet isn't counted as losing the drone", "noRadio" in seen and len(w.losses) == 1, (seen, w.losses))
        loss = w.losses[0] if w.losses else {"at": 0, "back": 0}
        check("lost near 120 m", loss["at"] and 95 <= loss["at"] <= 121, loss)
        check("back near 120 m", loss["back"] and 80 <= loss["back"] <= 121, loss)
        check("weak before it was lost", "weak" in seen[:seen.index("lost")] if "lost" in seen else False)
        check("the adapter kept going while the drone was away", sum("listening on" in x for x in link.log) <= 1 and "off" not in seen, seen)
        near = [x[3] for x in w.samples if x[2] is not None and x[2] < 5 and x[3]]
        far = [x[3] for x in w.samples if x[2] is not None and x[2] > 80 and x[3]]
        check("the signal falls with distance", near and far and min(near) > max(far), (near, far))
        rec.act({"type": "walkMark", "walk": w.id}, [link])
        rec.act({"type": "walkStop", "walk": w.id}, [link])
        rows = list(csv.DictReader(open(w.path, encoding="utf-8")))
        check("every sample is in the file, and the mark", len(rows) == len(w.samples) + 1 and rows[-1]["mark"] == "Mark 1", len(rows))
    finally:
        fake.kill()
        link.stop()


if __name__ == "__main__":
    tmp = Path(tempfile.mkdtemp(prefix="range-check-"))
    states()
    phone_walk(tmp)
    drone_walk(tmp)
    full_walk(tmp)
    print("FAILED: " + ", ".join(failed) if failed else "All good")
    sys.exit(bool(failed))

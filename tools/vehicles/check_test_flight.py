#!/usr/bin/env python3
"""Checks test_flight.py: the list before a flight, the line during it, and the record kept of it. No drone, no simulator.

  python tools/vehicles/check_test_flight.py
"""
import json
import sys
import tempfile
from pathlib import Path

import test_flight as tf

failed = []


def check(what, ok, output=""):
    print("  ok  " if ok else " FAIL ", what, flush=True)
    if not ok:
        failed.append(what)
        print("      ", output)


def link(**more):
    """A drone on the ground with everything in order, as its adapter reports it."""
    return dict({"board": "B1", "name": "Drone 1", "heard": 0.2, "fix": 3, "satellites": 14, "hdop": 0.8, "battery": 0.96, "prearm": [],
                 "mode": "ALT_HOLD", "armed": False, "alt": 0.0, "drift": None,
                 "steady": {"rate": 4.0, "tilt": 1.0, "tiltMost": 2.0, "roll": 1.0, "pitch": 1.0, "height": 0.1}}, **more)


drone = {"board": "B1", "open": [], "calibrate": []}
rows, wait = tf.go(link(), drone)
check("before: nothing in the way when all that HARIS sees is in order", wait is None and not [r for r in rows if r["ok"] is False], (rows, wait))
check("before: the mode is shown, not judged", [r for r in rows if "ALT_HOLD" in r["what"]][0]["ok"] is None, rows)
rows, wait = tf.go(link(prearm=["Need Position Estimate"]), drone)
check("before: the drone's own complaint is passed on in its words, and holds the flight", "Need Position Estimate" in str(rows) and wait and wait.startswith("Not yet"), (rows, wait))
rows, wait = tf.go(link(satellites=5), drone)
check("before: too few satellites", wait and "view of the sky" in wait, wait)
rows, wait = tf.go(link(battery=0.3), drone)
check("before: a low battery", wait and "fuller pack" in wait, wait)
rows, wait = tf.go(link(battery=None), drone)
check("before: an unknown battery is neither passed nor failed", wait is None and [r for r in rows if "Battery" in r["what"]][0]["ok"] is None, rows)
rows, wait = tf.go(link(), dict(drone, open=["Motor check"]))
check("before: an open ready-to-fly line", wait and "motor check" in wait, wait)
rows, wait = tf.go(None, drone)
check("before: a drone that isn't heard stops the list there", len(rows) == 2 and "can't hear" in wait, (rows, wait))
rows, wait = tf.go(link(heard=20), drone)
check("before: old news doesn't count as heard", "can't hear" in wait, wait)

steady = lambda **s: dict({"rate": 4.0, "tilt": 3.0, "tiltMost": 4.0, "roll": 2.0, "pitch": 2.0, "height": 0.2, "climb": 0.0,
                           "rollTurns": 5, "pitchTurns": 5}, **s)
air = lambda **more: link(**dict({"armed": True, "alt": 1.2}, **more))
check("during: nothing is said about a disarmed drone", tf.verdict(link()) is None)
check("during: armed on the ground", tf.verdict(link(armed=True)) == ("Armed, on the ground.", "ok"))
check("during: a steady hover", tf.verdict(air(steady=steady())) == ("Holding height. Level and steady.", "ok"), tf.verdict(air(steady=steady())))
check("during: gentle rocking, and which way", tf.verdict(air(steady=steady(roll=11.0))) == ("Holding height. Rocking gently side to side.", "ok"))
check("during: a lot of rocking the other way is a warning", tf.verdict(air(steady=steady(pitch=22.0))) == ("Holding height. Rocking a lot forwards and back.", "warn"))
check("during: hard tilting says to think about landing", tf.verdict(air(steady=steady(roll=45.0)))[1] == "bad" and "landing" in tf.verdict(air(steady=steady(roll=45.0)))[0])
check("during: wandering height", tf.verdict(air(steady=steady(height=1.1))) == ("Height wandering by 1.1 m. Level and steady.", "warn"))
check("during: a lean one way and back is not called rocking", tf.verdict(air(steady=steady(pitch=22.0, pitchTurns=1))) == ("Holding height. Leaning forwards or back.", "ok"),
      tf.verdict(air(steady=steady(pitch=22.0, pitchTurns=1))))
check("during: going up on purpose is not called swinging", tf.verdict(air(steady=steady(height=2.0, climb=1.9)))[0].startswith("Climbing.")
      and tf.verdict(air(steady=steady(height=2.0, climb=-1.8)))[0].startswith("Coming down."), tf.verdict(air(steady=steady(height=2.0, climb=1.9))))
check("during: up and down again is", tf.verdict(air(steady=steady(height=2.0, climb=0.2))) == ("Height swinging by 2.0 m. Level and steady.", "warn"))
said = tf.verdict(air(steady=steady(rate=0.6, roll=40.0)))
check("during: with too few tilt readings it doesn't guess", "the log will tell" in said[0] and "Rocking" not in said[0] and "Tilting" not in said[0], said)
check("during: a link that went quiet in the air", tf.verdict(air(heard=12))[1] == "bad" and "by eye" in tf.verdict(air(heard=12))[0])

tmp = Path(tempfile.mkdtemp(prefix="test-flight-check-"))
flights = tf.Flights(tmp)
flights.goal("B1", "Hover for 30 seconds at 1 m")
flights.sample([link()])
check("record: nothing is kept while it is disarmed", not flights.now and not list(tmp.rglob("*.json")))
flights.sample([link(armed=True)])
for n in range(12):
    flights.sample([air(alt=1.0 + n / 10, drift=0.2 * n, battery=0.96 - n / 100, steady=steady(roll=11.0, tilt=5.0 + n))])
check("record: written while still flying", len(list(tmp.rglob("*.json"))) == 1)
flights.sample([link(battery=0.84)])
files = list(tmp.rglob("*.json"))
kept = json.loads(files[0].read_text())
s = kept["summary"]
check("record: one file for the flight, closed when it disarms", len(files) == 1 and not flights.now, files)
check("record: goal, time in the air, highest, most tilt, farthest, battery used and what was mostly said",
      s["goal"] == "Hover for 30 seconds at 1 m" and s["airSeconds"] == 12 and abs(s["highest"] - 2.1) < 1e-6 and s["mostTilt"] == 16.0
      and abs(s["farthest"] - 2.2) < 1e-6 and s["batteryUsed"] == 11 and s["mostlySaid"] == "Holding height. Rocking gently side to side.", s)
check("record: no position is kept", "position" not in files[0].read_text() and "lat" not in files[0].read_text())
view = flights.view(link(), drone)
check("screen: the earlier flight is listed for that drone only", len(view["earlier"]) == 1 and not flights.view(None, dict(drone, board="B2"))["earlier"], view)

import flight_log as fl

log = lambda **more: dict({"airSeconds": 45, "steadySeconds": 12, "flights": 1, "shakeRoll": 6.0, "shakePitch": 5.0, "shakeYaw": 2.0, "leanError": 1.5,
                           "hoverThrottle": 0.38, "vibration": 8.0, "clipping": 0, "lowestVolts": 15.1, "errors": [], "modes": ["Alt Hold"],
                           "ratePerSecond": 400}, **more)
rows, remarks, step = fl.words(log())
check("log: a short calm flight is asked for a longer hover next", "for 30 seconds or more" in step and "AltHold" in step and dict((r[0], r[1]) for r in rows)["Shaking, side to side"] == "low (6)", (rows, step))
check("log: a long level hover moves on to the noise filter", "noise filter" in fl.words(log(steadySeconds=40))[2])
check("log: heavy shaking comes before a longer hover", "shaking a lot" in fl.words(log(shakeRoll=140.0))[2] and "approve" in fl.words(log(shakeRoll=140.0))[2])
check("log: vibration comes before tuning", fl.words(log(shakeRoll=140.0, vibration=70.0))[2].startswith("Deal with the vibration"))
check("log: an error the drone logged comes first, in words", fl.words(log(shakeRoll=140.0, vibration=70.0, errors=["a battery failsafe"]))[2].startswith("The drone logged a battery failsafe"))
check("log: slow logging is pointed out, since quick shaking may be missed", "only 10 times a second" in " ".join(fl.words(log(ratePerSecond=10))[1]))
check("log: compared with the flight before", "clearly less" in " ".join(fl.words(log(), log(shakeRoll=60.0))[1]) and fl.words(log(), log(shakeRoll=60.0))[0][2][2] == "high (60)")
seen = {"name": "x", "rows": [["In the air", "43 s", ""]], "remarks": [], "next": "halve the gains", "tuning": {"ATC_RAT_RLL_P": 0.135, "INS_GYRO_FILTER": 20.0}}
same_now, new_now = fl.now_differs(seen, {"ATC_RAT_RLL_P": 0.135, "INS_GYRO_FILTER": 20.0}), fl.now_differs(seen, {"ATC_RAT_RLL_P": 0.0675, "INS_GYRO_FILTER": 80.0})
check("log: with the settings as it flew, the advice stands", same_now["next"] == "halve the gains" and not same_now["remarks"])
check("log: with the tuning changed since the flight, the next step is to fly again", new_now["next"].startswith("The settings have changed since this flight")
      and "2 tuning settings have been changed" in new_now["remarks"][0] and "roll gain p" in new_now["remarks"][0], new_now)
check("log: a report from before the settings were kept is left alone", fl.now_differs(dict(seen, tuning=None), {"ATC_RAT_RLL_P": 1})["next"] == "halve the gains")
check("log: the flight modes are a row of the report", ["Flight modes", "Alt Hold", "–"] in [list(r) for r in fl.words(log())[0]])
check("log: a log with no flight says so", not fl.words(log(airSeconds=0))[0] and "no flight" in fl.words(log(airSeconds=0))[1][0])

print("\n%s" % ("%d FAILED" % len(failed) if failed else "All passed"))
sys.exit(bool(failed))

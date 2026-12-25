#!/usr/bin/env python3
"""Checks test_flight.py: the list before a flight, the line during it, and the record kept of it. No drone, no simulator.

  python tools/vehicles/check_test_flight.py
"""
import json
import sys
import tempfile
from pathlib import Path

import test_flight as tf
import no_real_drones

no_real_drones.block()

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
flights.goal("B1", "Hover for 30 seconds at about 1.5 m")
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
      s["goal"] == "Hover for 30 seconds at about 1.5 m" and s["airSeconds"] == 12 and abs(s["highest"] - 2.1) < 1e-6 and s["mostTilt"] == 16.0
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
heard = {"freq": 283, "level": 5.4, "clear": 5.9, "throttle": 0.365, "batches": 29, "rate": 1000, "afterFilter": False, "notch": None, "left": None}
check("log: with no motor noise recorded, the next hover is asked for and the reason given", "starting values" in fl.words(log(noise={"why": "off"}))[2].lower())
check("log: a hover with clear motor noise moves on to the noise filter", "283 Hz" in fl.words(log(noise=heard))[2] and "Noise filter" in fl.words(log(noise=heard))[2])
check("log: faint motor noise is not something to aim a filter at", "Noise filter" not in fl.words(log(noise=dict(heard, clear=1.4)))[2])
quiet = dict(heard, afterFilter=True, notch=283.0, left=0.1)
check("log: with the filter on, a Loiter hold is asked for next", "switch to Loiter" in fl.words(log(noise=quiet))[2])
check("log: a Loiter hold that wandered is tried again before any tuning in the air",
      "wandered 3.2 m" in fl.words(log(noise=quiet, loiterSeconds=25, loiterError=3.2))[2])
check("log: a steady Loiter hold with the filter on moves on to the tune in the air",
      "Tune in the air" in fl.words(log(noise=quiet, loiterSeconds=25, loiterError=0.6))[2] and fl.holds(log(loiterSeconds=25, loiterError=0.6))
      and not fl.holds(log(loiterSeconds=12, loiterError=0.2)))
check("log: a good hover is level for 20 seconds without heavy shaking or errors", fl.hovers(log(steadySeconds=22)) and not fl.hovers(log())
      and not fl.hovers(log(steadySeconds=40, shakeRoll=90.0)) and not fl.hovers(log(steadySeconds=40, errors=["a battery failsafe"])))
check("log: the motor noise row says what was heard", dict((r[0], r[1]) for r in fl.words(log(noise=heard))[0])["Motor noise"] == "283 Hz, clear (5.4)"
      and "0.1 left at 283 Hz" in dict((r[0], r[1]) for r in fl.words(log(noise=quiet))[0])["Motor noise"])

import math
tone = [math.sin(2 * math.pi * 200 * i / 1000) * 3 + math.sin(2 * math.pi * 15 * i / 1000) * 20 for i in range(1024)]
found = fl.noise([{"at": i, "mul": 1, "rate": 1000.0, "throttle": 0.36, "xyz": (tone, tone, tone)} for i in range(8)], {"INS_LOG_BAT_MASK": 1})
check("noise: a 200 Hz buzz is found under a much bigger slow wobble", abs(found["freq"] - 200) <= 2 and found["clear"] > 10 and not found["afterFilter"], found)
check("noise: fast logging and slow logging measure the same wobble", abs(fl.rms([r[1] for r in fl.slowed([(i / 400, 10 * math.sin(2 * math.pi * 2 * i / 400)
      + 50 * math.sin(2 * math.pi * 200 * i / 400 + 1), 0, 0) for i in range(4000)])]) - 7.07) < 1.2)
check("noise: too few batches, or none recorded, says why", fl.noise([], {})["why"] == "off" and fl.noise([], {"INS_LOG_BAT_MASK": 1})["why"] == "none")

import noise_filter, quicktune, battery_values
c = noise_filter.choice({}, {"log": {"noise": heard, "name": "x"}})
check("filter: aimed at the measured pitch, half as wide, at the measured throttle", noise_filter.values(c, {"INS_LOG_BAT_OPT": 0}) == {
    "INS_HNTCH_ENABLE": 1, "INS_HNTCH_MODE": 1, "INS_HNTCH_FREQ": 283, "INS_HNTCH_BW": 142, "INS_HNTCH_REF": 0.36, "INS_LOG_BAT_OPT": 2})
check("filter: a log recorded after filtering can't aim it", noise_filter.choice({}, {"log": {"noise": quiet}}) is None)
ready = {"passed": {"hover": "a", "hold": "b"}}
check("tune in the air: locked until a good hover and a filtered Loiter hold are on record",
      quicktune.choice({"channel": 7, "axes": 1}, {"passed": {"hover": "a"}}) is None and quicktune.choice({"channel": 7, "axes": 1}, {}) is None
      and quicktune.choice({"channel": 7, "axes": 1}, ready) == {"channel": 7, "axes": 1, "positions": 3})
check("tune in the air: only a spare channel and a known part can be chosen", quicktune.choice({"channel": 3, "axes": 1}, ready) is None
      and quicktune.choice({"channel": 7, "axes": 5}, ready) is None)
v = quicktune.values({"channel": 7, "axes": 1, "positions": 3}, {})
check("tune in the air: the settings switch scripts on, bind the switch and name the part", v["SCR_ENABLE"] == 1 and v["RC7_OPTION"] == 300 and v["QUIK_AXES"] == 1
      and v["QUIK_AUTO_SAVE"] == 0 and quicktune.values({"channel": 7, "axes": 7, "positions": 2}, {})["QUIK_AUTO_SAVE"] == 10)
check("tune in the air: a 70 second battery gets one part a flight, over several batteries", quicktune.plan(70) == ([1, 2, 4], 3, 8)
      and "between 3 and 8 batteries" in quicktune.plan_words(70) and "switch high first" in quicktune.plan_words(70))
check("tune in the air: a long battery gets it all at once, a very short one is told what fits instead", quicktune.plan(300) == ([7], 1, 1)
      and quicktune.plan(45) is None and "bigger battery" in quicktune.plan_words(45))
check("tune in the air: the script is fetched for the drone's own firmware", quicktune.SOURCE % quicktune.version("ArduCopter 4.7.2")
      == "https://raw.githubusercontent.com/ArduPilot/ardupilot/Copter-4.7.2/libraries/AP_Scripting/applets/VTOL-quicktune.lua")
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

# A log that begins with the drone already armed has no record of the arming in it (seen on Drone 1's log 48, 24 Dec 2026)
import types
import drone_setup as _ds


def _log(with_arming):
    """A made-up log: 41 s in the air in Loiter, with or without the record that says it was armed."""
    rows = [types.SimpleNamespace(t="MODE", TimeUS=0, Mode=5)]
    if with_arming:
        rows.append(types.SimpleNamespace(t="ARM", TimeUS=1, ArmState=1))
    for i in range(400):
        us = int(i * 1e5)
        rows.append(types.SimpleNamespace(t="CTUN", TimeUS=us, ThO=0.35))
        rows.append(types.SimpleNamespace(t="ATT", TimeUS=us, DesRoll=0, Roll=1, DesPitch=0, Pitch=1))
    rows.append(types.SimpleNamespace(t="CTUN", TimeUS=int(41e6), ThO=0.0))
    for r in rows:
        r.get_type = lambda r=r: r.t

    class Reader:
        def __init__(self, path):
            self.rows = iter(rows)

        def recv_match(self, type=None):
            return next(self.rows, None)
    return Reader


_real = _ds.mavutil.mavlink_connection
try:
    _ds.mavutil.mavlink_connection = _log(True)
    with_it = fl.analyse("made up")
    _ds.mavutil.mavlink_connection = _log(False)
    without = fl.analyse("made up")
finally:
    _ds.mavutil.mavlink_connection = _real
check("log: a flight is found in a log that begins already armed, the same as in one that records the arming",
      with_it["airSeconds"] == 41 and without["airSeconds"] == 41 and without["modes"] == ["Loiter"] and without["flights"] == 1, (with_it, without))

print("\n%s" % ("%d FAILED" % len(failed) if failed else "All passed"))
sys.exit(bool(failed))

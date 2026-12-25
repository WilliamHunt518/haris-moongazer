#!/usr/bin/env python3
"""Flies HARIS's safety cases in the ArduCopter simulator (SITL) and checks what the drone does. No hardware; about 5 minutes.

  tools/vehicles/get_sitl.sh ~/sitl                                   # once: builds ArduCopter, about 5 minutes
  (cd server && ./gradlew installDist)
  python tools/vehicles/check_flights.py ~/sitl/arducopter ~/sitl/copter.parm              # all of them
  python tools/vehicles/check_flights.py ~/sitl/arducopter ~/sitl/copter.parm take_over    # one, or several
  ... --jobs 2 --out flights       fewer at once (each needs about a core), and where the logs go

Each flight has its own HARIS, simulator and adapter (sim_flight.py), so they fly side by side. The checks are about what the
drone does: its own flight mode and where it is, not the words on the page. See docs/testing.md.
"""
import argparse
import json
import math
import os
import signal
import subprocess
import sys
import tempfile
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import no_real_drones
from sim_flight import ACROSS, ALT_HOLD, FENCE, FLY, LOITER, MIDDLE, RECORD, ROLL, SD, SG, THROTTLE, Failed, Flight, off_line, place

no_real_drones.block()


def take_over(f):
    """Being given a task never moves a drone, HARIS flies only after a hand-over and "Fly", and the mode switch always wins."""
    f.ask_handover()
    f.stays("on the ground a hand-over does nothing", 2, 0.5, lambda: f.mode != "GUIDED" and not f.armed)
    f.take_off()
    f.waypoint(18, 0)
    f.stays("given a task while the pilot flies, it stays with the pilot", 3, 1.5, lambda: f.mode == "LOITER" and f.control() == "pilot")
    f.switch(SG, ALT_HOLD)
    f.until(lambda: f.mode == "ALT_HOLD", 3)
    f.ask_handover()
    f.stays("in Alt Hold a hand-over is refused", 3, 3, lambda: f.mode == "ALT_HOLD")
    f.switch(SG, LOITER)
    f.until(lambda: f.mode == "LOITER", 3)
    time.sleep(2)

    f.hand_over()
    f.stays("handed over, it holds with its task until Fly is pressed", 5, 1.2, lambda: f.mode == "GUIDED")
    f.command("resume")
    f.need("then it flies to the task", f.until(lambda: f.at[0] > 7, 25) is not None, f.at)
    before = f.here()
    f.take_over()
    f.check("the mode switch takes it back within 2 s", f.until(lambda: f.mode == "LOITER" and f.control() == "pilot", 2) is not None, (f.mode, f.control()))
    f.command("resume")
    time.sleep(3)
    f.check("it stops within 5 m (%.1f m)" % f.moved(before), f.moved(before) <= 5)
    f.stays("Fly pressed while the pilot has it does nothing", 6, 1.2, lambda: f.mode == "LOITER" and f.control() == "pilot")

    f.hand_over()
    f.stays("handed over again, it holds again", 4, 1.2, lambda: f.mode == "GUIDED")
    f.command("resume")
    f.check("and arrives: within 3 m of the task, at the flying height", f.until(lambda: math.dist(f.at[:2], (18, 0)) < 3 and abs(f.at[2] - 5) < 0.8, 25) is not None, f.at)
    f.command("hold")
    f.take_over()
    f.need("and the pilot has it back", f.until(lambda: f.mode == "LOITER", 3) is not None, f.mode)
    f.land()


def lost_haris(f):
    """HARIS itself stops answering while it flies the drone: the adapter holds, and the pilot can still take over."""
    f.take_off()
    f.waypoint(23, 0)
    f.hand_over()
    f.command("resume")
    f.need("it is on its way", f.until(lambda: f.speed > 1.2 and f.at[0] > 3, 25) is not None, f.at)
    f.freeze("server")
    f.need("with HARIS silent it stops, within 9 s", f.until(lambda: f.speed < 0.3, 9) is not None, f.speed)
    f.check("short of the task it was flying to (%.1f of 23 m)" % f.at[0], f.at[0] < 20)
    time.sleep(1.5)
    f.stays("and stays there, in GUIDED", 4, 1, lambda: f.mode == "GUIDED")
    f.take_over()
    f.check("the pilot can take it while HARIS is silent", f.until(lambda: f.mode == "LOITER", 2) is not None, f.mode)
    f.thaw("server")
    f.stays("HARIS coming back doesn't take it again", 8, 1.5, lambda: f.mode == "LOITER")
    f.check("and HARIS knows that the pilot has it", f.control() == "pilot", f.view())
    f.land()


def lost_laptop(f):
    """The link between the laptop and the drone drops: the drone brakes by itself, and nothing resumes when the link is back."""
    f.take_off()
    f.waypoint(23, 0)
    f.hand_over()
    f.command("resume")
    f.need("it is on its way", f.until(lambda: f.speed > 1.2 and f.at[0] > 3, 25) is not None, f.at)
    f.freeze("adapter")
    took = f.until(lambda: f.mode == "BRAKE", 9)
    f.need("the drone brakes by itself, after %.1f s" % (took or 0), took is not None, f.mode)
    time.sleep(2)
    f.check("short of the task it was flying to (%.1f of 23 m)" % f.at[0], f.at[0] < 20)
    f.stays("and holds still", 10, 1, lambda: f.mode == "BRAKE")
    f.thaw("adapter")
    f.until(lambda: f.control() == "pilot", 2)
    f.stays("when the link is back HARIS leaves it alone", 8, 1, lambda: f.mode == "BRAKE" and f.control() == "pilot")
    f.check("its task has been freed for another drone", not any(t["drones"] for t in f.mission()["tasks"]), f.mission()["tasks"])
    f.take_over()
    f.need("the pilot gets it out of Brake with the mode switch", f.until(lambda: f.mode == "LOITER", 2) is not None, f.mode)

    f.give()
    f.hand_over()
    f.command("resume")
    f.need("given it back and handed over again, it flies again", f.until(lambda: f.speed > 1.2, 25) is not None, f.speed)
    vehicle = f.vehicle
    f.signal("adapter", signal.SIGKILL)         # the adapter crashes, and is started again before the drone's failsafe
    f.processes["adapter"].wait()
    said = len((f.folder / "adapter.log").read_text())
    f.start_adapter()
    f.need("a restarted adapter finds the drone", f.until(lambda: "HARIS registered it as" in (f.folder / "adapter.log").read_text()[said:], 25) is not None, f.view())
    f.check("as the same vehicle, not a second one", f.view()["id"] == vehicle and len(f.http("GET", "vehicles")["vehicles"]) == 1, f.http("GET", "vehicles"))
    f.until(lambda: f.speed < 0.3, 15)
    f.until(lambda: f.control() == "pilot", 2)
    f.stays("and doesn't fly on until the pilot has handed it over", 6, 1.2, lambda: f.control() == "pilot")
    f.take_over()
    f.need("the pilot has it", f.until(lambda: f.mode == "LOITER", 3) is not None, f.mode)
    f.land()


def two_drones(f):
    """Two drones, two pilots: they pass at different heights, and what is asked of one, or goes wrong with it, leaves the other alone."""
    f.limits(layerSpacing=3)
    time.sleep(3)
    f.need("the drone joins again with the new limits", f.until(lambda: f.view().get("link") == "ok", 20) is not None, f.view())
    f.vehicle = f.view()["id"]
    with Flight(f.sitl, f.defaults, f.folder / "second", f.n + 20, leader=f) as g:
        f.check("HARIS has both, at different heights", abs(f.view()["flyingHeight"] - g.view()["flyingHeight"]) >= 3, (f.view(), g.view()))
        f.take_off()
        g.take_off()
        f.waypoint(0, 14)                       # head-on: each to beyond where the other one is
        g.waypoint(0, -4)
        f.hand_over()
        f.check("handing over one leaves the other with its pilot", g.mode == "LOITER" and g.control() == "pilot", (g.mode, g.view()))
        g.hand_over()
        f.command("resume")
        begun = g.here()
        f.need("Fly, for one", f.until(lambda: f.speed > 0.5 or f.at[2] > 3.8, 10) is not None, f.at)
        time.sleep(1)
        f.check("doesn't send the other", g.moved(begun) < 1.2, g.moved(begun))
        g.command("resume")
        apart = []
        def passed():
            apart.append(math.dist(f.at, g.at))
            return f.at[1] > 10 and g.at[1] < 0
        f.need("they fly past each other", f.until(passed, 40) is not None, (f.at, g.at))
        f.check("never closer than 2 m (%.1f m)" % min(apart), min(apart) > 2)

        f.waypoint(18, 12)
        g.waypoint(18, -4)
        f.command("resume"), g.command("resume")
        f.need("both are on their way", f.until(lambda: f.speed > 1.2 and g.speed > 1.2, 20) is not None, (f.speed, g.speed))
        f.command("hold")
        f.need("Stop, for one", f.until(lambda: f.speed < 0.3, 6) is not None, f.speed)
        f.check("leaves the other flying", g.mode == "GUIDED" and (g.speed > 1 or g.at[0] > 14), (g.mode, g.speed, g.at))
        f.take_over()
        f.need("and so does a take-over", f.until(lambda: f.mode == "LOITER", 3) is not None and g.mode == "GUIDED" and g.control() == "haris", (f.mode, g.mode))
        f.hand_over()
        f.freeze("adapter")
        f.need("one loses its radio link and brakes", f.until(lambda: f.mode == "BRAKE", 9) is not None, f.mode)
        f.check("the other is still HARIS's", g.mode == "GUIDED" and g.control() == "haris", (g.mode, g.view()))
        f.thaw("adapter")
        f.take_over()
        g.take_over()
        f.need("both pilots have their drones", f.until(lambda: f.mode == g.mode == "LOITER", 3) is not None, (f.mode, g.mode))
        f.land()
        g.land()
    for what in g.failed:
        f.failed.append("second drone: " + what)


def drones_page(f):
    """As on the laptop, the Drones page's helper runs the adapter: a drone that isn't ready is refused, and an adapter that gets stuck in flight is replaced."""
    f.signal("adapter", signal.SIGKILL)
    f.processes["adapter"].wait()
    f.start_helper()
    f.need("the Drones page has the drone", f.until(lambda: f.on_page().get("board"), 40) is not None, f.on_page())
    board = f.on_page()["board"]
    ask = lambda: f.post("fleet/action", {"type": "handover", "address": f.link, "board": board})

    def listed(still_open):
        """The drone in this computer's list, as setting it up leaves it. The adapter reads that when it starts."""
        (f.folder / "data").mkdir(exist_ok=True)
        (f.folder / "data" / "drones.json").write_text(json.dumps({board: {"name": "Test drone", "number": 1, "calibrate": [], "open": still_open}}))
        old = f.helper_adapter()
        for p in old:
            os.kill(p, signal.SIGKILL)
        f.need("the helper starts its adapter again", f.until(lambda: f.helper_adapter() not in ([], old), 15) is not None, f.helper_adapter())
        f.need("and it knows the drone", f.until(lambda: f.on_page().get("name") == "Test drone" and f.on_page().get("open") == still_open, 40) is not None, f.on_page())

    listed(["the motor check"])
    f.take_off()
    ask()
    f.stays("Hand over is refused while the ready-to-fly list is open", 4, 1.5, lambda: f.mode == "LOITER")
    said = (f.folder / "helper.log").read_text()
    f.check("and the helper says what is open", "not ready to fly (the motor check)" in said, said[-400:])
    f.land()
    listed([])
    f.take_off()
    f.waypoint(23, 0)
    ask()
    f.need("with the list done, Hand over is taken", f.until(lambda: f.mode == "GUIDED" and f.control() == "haris", 8) is not None, (f.mode, f.on_page()))
    f.command("resume")
    f.need("it is on its way", f.until(lambda: f.speed > 1.2 and f.at[0] > 3, 25) is not None, f.at)

    vehicle, old = f.view()["id"], f.helper_adapter()
    os.kill(old[0], signal.SIGSTOP)                 # stuck, as in a write to a Bluetooth port whose other end has gone
    took = f.until(lambda: f.helper_adapter() not in ([], old), 15)
    f.need("a stuck adapter is replaced, after %.1f s" % (took or 0), took is not None, f.helper_adapter())
    f.need("HARIS hears the drone again", f.until(lambda: f.view().get("link") == "ok" and f.on_page().get("heard") is not None, 30) is not None, f.view())
    f.check("as the same drone", f.view()["id"] == vehicle and len(f.http("GET", "vehicles")["vehicles"]) == 1, f.http("GET", "vehicles"))
    f.until(lambda: f.speed < 0.3, 10)
    f.stays("it holds still, and HARIS doesn't fly on by itself", 8, 1.5, lambda: f.control() == "pilot")
    f.take_over()
    f.need("the pilot has it with the mode switch", f.until(lambda: f.mode == "LOITER", 3) is not None, f.mode)
    ask()
    f.need("and can hand it over again", f.until(lambda: f.mode == "GUIDED" and f.control() == "haris", 8) is not None, (f.mode, f.on_page()))
    f.take_over()
    f.land()


def on_its_way(f):
    """In the air, handed over, and flying to a task 23 m north."""
    f.take_off()
    f.waypoint(23, 0)
    f.hand_over()
    f.command("resume")
    f.need("it is on its way", f.until(lambda: f.speed > 1.2 and f.at[0] > 3, 25) is not None, f.at)


def laptop_asleep(f):
    """The laptop sleeps, HARIS and the adapter together: the drone brakes, and waking up doesn't take it back."""
    on_its_way(f)
    f.freeze("server")
    f.freeze("adapter")
    f.need("the drone brakes by itself", f.until(lambda: f.mode == "BRAKE", 9) is not None, f.mode)
    time.sleep(20)
    f.signal("adapter", signal.SIGCONT)
    f.thaw("server")
    f.stays("when the laptop wakes up HARIS leaves it alone", 8, 1, lambda: f.mode == "BRAKE" and f.control() == "pilot")
    f.take_over()
    f.need("the pilot has it", f.until(lambda: f.mode == "LOITER", 2) is not None, f.mode)
    f.hand_over()
    f.stays("handed over again, it waits to be told", 5, 1.2, lambda: f.mode == "GUIDED")
    f.take_over()
    f.need("and the pilot has it back", f.until(lambda: f.mode == "LOITER", 3) is not None, f.mode)
    f.land()


def haris_restarted(f):
    """HARIS crashes and is started again while the drone flies: it holds, and flies again only when a person says so."""
    on_its_way(f)
    f.freeze_ok = True
    f.signal("server", signal.SIGKILL)
    f.processes["server"].wait()
    f.log("(HARIS has crashed)")
    f.need("the drone stops", f.until(lambda: f.speed < 0.3, 12) is not None, f.speed)
    f.check("short of the task it was flying to (%.1f of 23 m)" % f.at[0], f.at[0] < 20)
    f.start_server()
    f.need("HARIS is started again", f.until(lambda: f.http("GET", "mission", quiet=True) is not None, 60) is not None)
    f.freeze_ok = False
    f.until(lambda: f.speed < 0.2, 5)
    f.stays("and the drone stays where it is", 8, 1.2)
    f.post("mission/start", {})
    f.post("mission/hub", place(0, 0))
    f.limits()
    f.need("with a new mission it joins again", f.until(lambda: f.view().get("link") == "ok", 20) is not None, f.view())
    f.vehicle = f.view()["id"]
    f.waypoint(-15, 0)
    f.stays("and with a new task it still waits to be told", 6, 1.2)
    f.command("resume")
    f.need("then it flies", f.until(lambda: f.speed > 1.2, 10) is not None, f.speed)
    f.take_over()
    f.need("the pilot has it", f.until(lambda: f.mode == "LOITER", 3) is not None, f.mode)
    f.land()


def gps_jumps(f):
    """The GPS is suddenly 20 m out, as it can be beside buildings: HARIS stops the drone at once instead of flying on blind."""
    on_its_way(f)
    before = f.here()
    f.set("SIM_GPS1_GLTCH_Y", 20 / ACROSS)
    f.need("the drone stops", f.until(lambda: f.speed < 0.3, 6) is not None, f.speed)
    f.check("within 10 m (%.1f m)" % f.moved(before), f.moved(before) <= 10)      # up to 3 s at 2 m/s to be sure of it, then braking
    f.check("the page says why", f.until(lambda: "GPS" in (f.view().get("message") or ""), 3) is not None, f.view())
    f.command("resume")
    f.stays("and it isn't sent on meanwhile", 3, 1.5)
    f.set("SIM_GPS1_GLTCH_Y", 0)
    f.stays("nor by itself when the GPS is right again", 8, 1.5)
    f.take_over()
    f.need("the pilot has it", f.until(lambda: f.mode == "LOITER", 3) is not None, f.mode)
    f.land()


def gps_lost(f):
    """The GPS fails while HARIS is flying: the drone looks after itself, and HARIS doesn't take it back when the GPS returns."""
    on_its_way(f)
    before = f.here()
    f.set("SIM_GPS1_ENABLE", 0)
    f.need("HARIS stops it", f.until(lambda: f.speed < 0.3, 6) is not None, f.speed)
    f.need("the drone lands by itself", f.until(lambda: f.mode == "LAND", 20) is not None, (f.mode, f.said[-5:]))
    f.check("HARIS lets go of it", f.until(lambda: f.control() == "pilot", 5) is not None, f.view())
    f.set("SIM_GPS1_ENABLE", 1)
    f.command("resume")
    f.need("and lands, though the GPS is back", f.until(lambda: not f.armed, 60) is not None, (f.mode, f.at))
    f.check("never back in GUIDED", all(m != "GUIDED" for t, m in f.modes if t > before["t"]), f.modes)


def bad_radio(f):
    """The radio drops out, or holds messages back, just as something is asked: Stop still stops it, and a late hand-over moves nothing."""
    f.take_off()
    f.waypoint(23, 0)
    f.hand_over()
    f.radio.up = False
    f.command("resume")
    time.sleep(1.5)
    f.radio.up = True
    f.need("Fly gets through, though the radio was out when it was pressed", f.until(lambda: f.speed > 1.2 and f.at[0] > 3, 25) is not None, f.at)
    before = f.here()
    f.radio.up = False
    f.command("hold")
    time.sleep(1.5)                             # shorter than the drone's own failsafe
    f.radio.up = True
    f.need("and so does Stop", f.until(lambda: f.speed < 0.4, 5) is not None, "%.1f m/s, at %s" % (f.speed, f.at))
    f.check("within 6 m (%.1f m)" % f.moved(before), f.moved(before) <= 6)
    f.until(lambda: f.speed > 0.4, 2)           # it goes back to where it was when Stop was pressed
    f.until(lambda: f.speed < 0.2, 10)
    f.stays("and it stays stopped", 4, 1.2)

    f.take_over()
    f.need("the pilot has it", f.until(lambda: f.mode == "LOITER", 2) is not None, f.mode)
    f.radio.late = []
    f.ask_handover()
    time.sleep(3)
    f.take_over()                               # nothing seemed to happen: the pilot flicks the switch, and only then it arrives
    f.radio.release()
    f.stays("a hand-over that arrives late moves nothing", 5, 1.2)
    f.take_over()
    f.need("and the switch takes the drone back as ever", f.until(lambda: f.mode == "LOITER" and f.control() == "pilot", 3) is not None, (f.mode, f.view()))
    f.land()


def lost_remote(f):
    """The remote goes silent while HARIS is flying: the drone lands where it is, and HARIS doesn't fight that."""
    f.take_off()
    f.waypoint(23, 0)
    f.hand_over()
    f.command("resume")
    f.need("it is on its way", f.until(lambda: f.speed > 1.2 and f.at[0] > 3, 25) is not None, f.at)
    before = f.here()
    f.set("SIM_RC_FAIL", 1)
    f.need("the drone starts to land by itself", f.until(lambda: f.mode == "LAND", 5) is not None, f.mode)
    f.command("resume")
    f.need("and lands and disarms, whatever HARIS says", f.until(lambda: not f.armed, 40) is not None, (f.mode, f.at))
    f.check("close to where it was (%.1f m)" % f.moved(before), math.dist(f.at[:2], before["at"][:2]) < 5)
    f.check("never back in GUIDED", all(m != "GUIDED" for t, m in f.modes if t > before["t"]), f.modes)
    f.check("HARIS doesn't have control", f.control() == "pilot", f.view())


def limits(f):
    """The fence and the heights: tasks, changes in the air, manual control and hand-overs outside, and the drone's own fence."""
    tree = {"label": "tree", "centre": place(10, 0), "radius": 4}
    if "refused" in f.limits(keepOut=[tree]):
        raise Failed("the no-fly area was refused")
    time.sleep(3)
    f.need("the drone joins again with the new limits", f.until(lambda: f.view().get("link") == "ok", 20) is not None, f.view())
    f.vehicle = f.view()["id"]
    tasks = len(f.mission()["tasks"])
    f.check("a task outside the fence is refused", "refused" in f.http("POST", "tasks", dict(type=0, **place(30, 0)), form=True))
    f.check("and one in a no-fly area", "refused" in f.http("POST", "tasks", dict(type=0, **place(10, 1)), form=True))
    across = ",".join("%.8f,%.8f" % tuple(place(*p).values()) for p in ((3, 0), (18, 0)))
    f.check("and a patrol across one", "refused" in f.http("POST", "tasks/patrol", {"path": across}, form=True))
    f.check("none of them is on the map", len(f.mission()["tasks"]) == tasks, f.mission()["tasks"])

    f.take_off()
    f.check("the fence can't change while a drone is in the air", f.limits(geofence={"centre": place(0, 0), "radius": 200}).get("refused") == 409)
    f.waypoint(20, 0)                           # allowed by itself, but straight ahead is the tree
    f.hand_over()
    f.command("resume")
    f.stays("a task behind a no-fly area: it holds, and doesn't fly through", 6, 1.2)

    f.command("teleop")
    stop = time.time() + 20
    while time.time() < stop:
        f.http("POST", "vehicles/%s/teleop" % f.vehicle, {"vn": 0, "ve": 2, "vu": 0, "yawRate": 0})
        time.sleep(0.2)
    f.check("manual control flies it and stops inside the fence (%.1f of 25 m)" % f.at[1], 15 < f.at[1] < 25.5 and f.speed < 0.5, (f.at, f.speed))
    stop = time.time() + 3
    while time.time() < stop:
        f.http("POST", "vehicles/%s/teleop" % f.vehicle, {"vn": 0, "ve": -2, "vu": 0, "yawRate": 0})
        time.sleep(0.2)
    f.check("back the other way", f.speed > 0.8, f.speed)
    f.check("the key let go: it stops within 4 s", f.until(lambda: f.speed < 0.3, 4) is not None, f.speed)
    f.command("hold")
    f.take_over()
    f.until(lambda: f.mode == "LOITER", 3)

    f.fly_by_hand((0, 27.5, 3), speed=2)
    f.ask_handover()
    f.stays("outside HARIS's fence a hand-over is refused", 3, 1.5, lambda: f.mode == "LOITER")
    f.rc[ROLL] = 1700                           # it faces north, so this is east
    time.sleep(8)
    f.centre()
    east = max(p[2] for p in f.track)
    f.check("the drone's own fence stops even the pilot (%.1f of 30 m)" % east, 26 < east < 31, f.modes[-3:])
    f.until(lambda: f.speed < 0.3, 5)
    if f.armed:
        f.land()


def low_battery(f):
    """The battery failsafe: the drone lands itself, HARIS lets go, takes its task away, and refuses it until the pack is changed."""
    f.take_off()
    f.waypoint(23, 0)
    f.hand_over()
    f.command("resume")
    f.need("it is on its way", f.until(lambda: f.speed > 1.2 and f.at[0] > 3, 25) is not None, f.at)
    f.set("SIM_BATT_VOLTAGE", 10)
    f.need("the drone lands itself on a low battery", f.until(lambda: f.mode == "LAND", 20) is not None, f.mode)
    before = f.here()
    f.check("HARIS lets go of it", f.until(lambda: f.control() == "pilot", 3) is not None, f.view())
    f.check("and takes its task away", f.until(lambda: not any(t["drones"] for t in f.mission()["tasks"]), 3) is not None, f.mission()["tasks"])
    task = f.mission()["tasks"][0]["id"]
    f.check("the task can't be given back to it", "refused" in f.http("POST", "mission/give", {"task": task, "vehicle": f.vehicle}))
    f.command("resume")
    f.take_over()
    f.need("the pilot can still take it, to land it somewhere better", f.until(lambda: f.mode == "LOITER", 2) is not None, f.mode)
    f.ask_handover()
    f.stays("but a hand-over on this pack is refused", 3, 1.5, lambda: f.mode == "LOITER" and f.control() == "pilot")
    f.land()
    f.check("never back in GUIDED", all(m != "GUIDED" for t, m in f.modes if t > before["t"]), f.modes)

    # Its charge still read nearly full when the failsafe went off, so only the voltage can tell the packs apart
    back = lambda: f.view().get("link") == "ok" and f.view()["id"] == f.vehicle
    low = lambda: f.view().get("battery", {}).get("low")
    f.change_pack(11.4)
    f.need("it is back in HARIS with another tired pack", f.until(back, 60) is not None, f.view())
    f.stays("which isn't taken for a fresh one", 25, 1, low)
    f.change_pack()
    f.need("it is back with a fresh pack, as the same vehicle", f.until(lambda: back() and f.at is not None, 60) is not None, f.view())
    f.need("which is", f.until(lambda: not low(), 60) is not None, f.view())
    f.take_off()
    f.hand_over()
    f.stays("on a fresh pack the hand-over is taken, and the old task isn't flown", 5, 1.2, lambda: f.mode == "GUIDED")
    f.take_over()
    f.need("and the pilot has it back", f.until(lambda: f.mode == "LOITER", 3) is not None, f.mode)
    f.land()


LOOP = [(0, 6, 3), (6, 9, 3.2), (12, 6, 4.2), (12, 0, 3.5), (6, -3, 3), (0, 0, 3)]


def repeat_path(f):
    """A path flown by hand is flown again by HARIS, on the same line; a repeat that is broken off never goes on by itself."""
    f.take_off()
    f.check("recording starts", "refused" not in f.path("record"))
    begun = time.time()
    f.fly_by_hand(*LOOP)
    flown = [p[1:] for p in f.track if p[0] >= begun - 1]
    f.check("and is kept", "refused" not in f.path("stopRecording"), f.view().get("path"))
    kept = f.mission()["paths"][0]
    fly = lambda: f.path("fly", path=kept["id"], speed=1)
    flying = lambda: bool(f.view().get("path", {}).get("flying"))
    f.check("it isn't flown before the hand-over", fly().get("refused") == 409)
    f.hand_over()
    f.stays("the hand-over alone doesn't start it", 3, 1.2)
    begun = time.time()
    f.need("Fly this path starts it", "refused" not in fly() and f.until(flying, 3) is not None, f.view())
    f.need("it is flown to its end", f.until(lambda: not flying(), 120) is not None, f.view()["path"])
    again = [p[1:] for p in f.track if p[0] >= begun]
    worst = max(off_line(p, flown) for p in again)
    missed = max(min(math.dist(p, q) for q in again) for p in flown[::5])
    f.check("on the line that was flown (%.1f m off at most)" % worst, worst < 1.6)
    f.check("all of it (%.1f m from any part of it at most)" % missed, missed < 1.6)
    f.stays("then it holds, with HARIS", 4, 1, lambda: f.mode == "GUIDED")

    f.need("it can be flown again", "refused" not in fly(), f.view()["path"])
    f.need("and is under way", f.until(lambda: math.dist(f.at[:2], (0, 0)) > 5, 30) is not None, f.at)
    before = f.here()
    f.take_over()
    f.need("the pilot takes it in the middle of the path", f.until(lambda: f.mode == "LOITER", 2) is not None, f.mode)
    time.sleep(2)
    f.check("it stops within 4 m (%.1f m)" % f.moved(before), f.moved(before) <= 4)
    f.hand_over()
    f.stays("handed over again, the rest of the path is not flown", 6, 1.2, lambda: not flying())
    f.take_over()
    f.need("and the pilot has it back", f.until(lambda: f.mode == "LOITER", 3) is not None, f.mode)
    f.land()


def plotted_path(f):
    """A path plotted on the map: refused outside the fence; flown from where the drone is, at the flying height, and back."""
    points = lambda *xy: [list(place(*p).values()) for p in xy]
    f.check("a path that leaves the fence isn't kept", "refused" in f.path("plot", points=points((0, 5), (40, 5))))
    corners = [(8, 0), (14, 8), (4, 12)]
    f.need("one inside it is", "refused" not in f.path("plot", points=points(*corners)))
    kept = f.mission()["paths"][0]
    f.take_off()
    start = f.at
    f.hand_over()
    f.stays("nothing starts by itself", 3, 1.2)
    f.need("Fly starts it", "refused" not in f.path("fly", path=kept["id"], speed=1.5), f.view()["path"])
    begun = time.time()
    time.sleep(2)
    f.need("it is flown to its end", f.until(lambda: not f.view()["path"].get("flying"), 120) is not None, f.view()["path"])
    track = [p[1:] for p in f.track if p[0] >= begun]
    for c in corners:
        away = min(math.dist(p, (*c, 5)) for p in track)
        f.check("past (%g, %g) at 5 m (%.1f m away)" % (*c, away), away < 1.6)
    f.check("never above 6 m (%.1f m)" % max(p[2] for p in track), max(p[2] for p in track) < 6)
    f.check("back above where it started (%.1f m)" % math.dist(f.at[:2], start[:2]), math.dist(f.at[:2], start[:2]) < 1.5, f.at)
    f.stays("where it holds", 3, 1, lambda: f.mode == "GUIDED")
    f.take_over()
    f.need("until the pilot takes it", f.until(lambda: f.mode == "LOITER", 3) is not None, f.mode)
    f.land()


# --- flights worked from the remote's SD switch ---

def step(f):
    return (f.mission().get("guided") or {}).get("step")


def gets_to(f, steps, seconds):
    return f.until(lambda: step(f) in steps, seconds) is not None


def confirm_switch(f):
    """HARIS names each position, and the person at the page says whether SD is there."""
    f.need("then each position is to be confirmed", gets_to(f, ("CHECK",), 8), f.mission()["guided"])
    f.check("and nothing is kept before that", not f.mission()["switches"], f.mission()["switches"])
    for name, where in (("FLY", FLY), ("RECORD", RECORD), ("MIDDLE", MIDDLE)):
        f.switch(SD, where)
        f.need("SD is seen at " + name, f.until(lambda: f.mission()["guided"]["check"] == {"position": name, "there": True}, 8) is not None, f.mission()["guided"])
        f.need("and confirmed", "refused" not in f.path("checkSwitch", position=name, right=True), f.mission()["guided"])
    f.need("SD is found, on its own channel", f.until(lambda: SD + 1 in f.mission()["switches"].values(), 8) is not None, f.mission())


def switch_wrong(f):
    """Finding the SD switch when it didn't start in the middle: mixed-up positions, such as a middle that means fly, are never kept."""
    prompt = lambda: (f.mission()["guided"].get("prompt") or "").lower()
    for start, moves in ((FLY, (RECORD, MIDDLE, FLY)), (RECORD, (FLY, MIDDLE, RECORD))):
        f.switch(SD, start)
        time.sleep(1)
        f.need("finding the switch starts, with SD at one end", "refused" not in f.path("findSwitch"))
        f.need("HARIS asks for a move", f.until(lambda: "away from you" in prompt(), 20) is not None, f.mission()["guided"])
        time.sleep(1)
        for where in moves:
            f.switch(SD, where)
            time.sleep(1.8)
        f.check("moved about at random, nothing is found", step(f) == "LEARN" and not f.mission()["switches"], f.mission())
        until = time.time() + 70
        while step(f) != "CHECK" and time.time() < until:       # now the pilot does as the page says
            told = prompt()
            f.switch(SD, MIDDLE if "in the middle" in told or "back to" in told else FLY if "towards you" in told else RECORD)
            time.sleep(1.3)
        if start == FLY:
            f.need("done as HARIS says, it gets there", step(f) == "CHECK", f.mission()["guided"])
            f.check("with nothing kept yet", not f.mission()["switches"], f.mission()["switches"])
            f.path("stopGuide")
    confirm_switch(f)


def learn_switch(f):
    """On the ground: which channel SD is on, and which way is which."""
    f.need("finding the switch starts", "refused" not in f.path("findSwitch"))
    lines = lambda: len((f.mission().get("guided") or {}).get("lines", []))
    for told, where in enumerate((RECORD, FLY, MIDDLE), 1):
        f.need("HARIS asks for the next position", f.until(lambda: lines() >= told, 20) is not None, f.mission()["guided"])
        time.sleep(0.5)
        f.switch(SD, where)
    confirm_switch(f)


def with_a_path(f):
    """On the ground HARIS learns the switch; in the air the pilot records a short loop with it. Returns its start."""
    learn_switch(f)
    f.need("the flight from the remote starts, on the ground", "refused" not in f.path("guide"))
    f.take_off()
    f.need("in the air and still, it is ready", gets_to(f, ("READY",), 15), f.mission()["guided"])
    f.switch(SD, RECORD)
    f.need("SD away records", gets_to(f, ("RECORDING",), 4), f.mission()["guided"])
    f.fly_by_hand((5, 4, 3), (10, 0, 3.5), (5, -4, 3), (0, 0, 3))
    f.switch(SD, MIDDLE)
    f.need("the middle stops the recording", gets_to(f, ("READY",), 4), f.mission()["guided"])
    path = f.mission()["paths"][0]
    f.need("and keeps the path", path["metres"] > 15, path)
    lat, lng = path["line"][0]
    zero = place(0, 0)
    return ((lat - zero["lat"]) * 111320, (lng - zero["lng"]) * 111320 * math.cos(math.radians(lat)), 3)


def play(f, start, seconds=3):
    """To the start, SD towards the pilot, and a few seconds into the path."""
    f.fly_by_hand(start)
    f.switch(SD, FLY)
    f.need("SD towards: HARIS takes it and flies the path", gets_to(f, ("FLYING",), 20), f.mission()["guided"])
    f.until(lambda: math.dist(f.at[:2], start[:2]) > 2, 15)
    time.sleep(seconds)


def pilots(f):
    return f.mode == "LOITER"


def switch(f):
    """Record and repeat from the SD switch, and what stops it: the middle, the mode switch, and a switch that was knocked."""
    start = with_a_path(f)
    play(f, start)
    f.need("the path is flown to its end", gets_to(f, ("HOLDING",), 60), f.mission()["guided"])
    f.switch(SD, MIDDLE)
    f.check("the middle gives the drone back within 2.5 s", f.until(lambda: pilots(f), 2.5) is not None, f.mode)

    play(f, start)
    before = f.here()
    f.switch(SD, MIDDLE)
    f.check("so it does in the middle of the path", f.until(lambda: pilots(f), 2.5) is not None, f.mode)
    time.sleep(3)
    f.check("stopping within 4 m (%.1f m)" % f.moved(before), f.moved(before) <= 4)

    play(f, start)
    before = f.here()
    f.take_over()                               # with SD left at fly
    f.need("SG takes it with SD still at fly", f.until(lambda: pilots(f), 2) is not None, f.mode)
    time.sleep(3)
    f.check("stopping within 4 m (%.1f m)" % f.moved(before), f.moved(before) <= 4)
    f.stays("and nothing starts by itself", 5, 1.2, lambda: pilots(f))
    f.fly_by_hand(start)
    f.stays("not even back at the start, with SD still at fly", 6, 1.2, lambda: pilots(f))
    f.switch(SD, MIDDLE)
    f.need("only once SD has been in the middle is it ready again", gets_to(f, ("READY",), 8), f.mission()["guided"])

    play(f, start, 1)
    f.switch(SD, RECORD)
    f.check("SD knocked right across gives it back", f.until(lambda: pilots(f), 3) is not None, f.mode)
    time.sleep(2)
    f.stays("and starts nothing", 5, 1.2, lambda: pilots(f) and step(f) != "RECORDING")
    f.switch(SD, FLY)
    f.stays("nor does knocking it back", 5, 1.2, lambda: pilots(f))
    f.switch(SD, MIDDLE)
    f.land()


def switch_trouble(f):
    """The SD switch when something else is wrong: a flick, the throttle down, HARIS frozen, the laptop link lost; then landed."""
    start = with_a_path(f)
    f.fly_by_hand(start)
    f.switch(SD, FLY)
    time.sleep(0.12)
    f.switch(SD, MIDDLE)
    f.stays("a quick flick to fly starts nothing", 5, 1.2, lambda: pilots(f))

    f.rc[THROTTLE] = 1390                       # just below the middle: sinking slowly
    time.sleep(0.4)
    f.switch(SD, FLY)
    f.stays("with the throttle stick off the middle HARIS doesn't take it", 2.5, 3, lambda: pilots(f))
    f.centre()
    f.switch(SD, MIDDLE)
    time.sleep(1.5)

    play(f, start, 1)
    height = f.at[2]
    f.rc[THROTTLE] = 1050
    f.switch(SD, MIDDLE)
    time.sleep(1.5)
    f.stays("given back with the throttle down, HARIS holds it up instead", 5, 1.2, lambda: f.mode == "GUIDED")
    f.centre()
    f.check("and gives it back once the stick is in the middle", f.until(lambda: pilots(f), 3) is not None, f.mode)
    time.sleep(2)
    f.check("without having dropped (%.1f m, from %.1f m)" % (f.at[2], height), f.at[2] > height - 1.2)

    f.need("ready again", gets_to(f, ("READY",), 10), f.mission()["guided"])
    play(f, start, 1)
    before = f.here()
    f.freeze("server")
    time.sleep(1)
    f.switch(SD, MIDDLE)
    f.check("with HARIS frozen, the middle still gives it back", f.until(lambda: pilots(f), 3) is not None, f.mode)
    time.sleep(2)
    f.check("within 6 m (%.1f m)" % f.moved(before), f.moved(before) <= 6)
    f.thaw("server")
    f.stays("and HARIS coming back changes nothing", 4, 1.2, lambda: pilots(f))

    f.need("ready again", gets_to(f, ("READY",), 10), f.mission()["guided"])
    play(f, start, 1)
    f.freeze("adapter")
    f.need("with the laptop link lost the drone brakes by itself", f.until(lambda: f.mode == "BRAKE", 9) is not None, f.mode)
    f.thaw("adapter")
    f.stays("and the path isn't taken up again, with SD still at fly", 6, 1.5, lambda: f.mode == "BRAKE")
    f.switch(SD, MIDDLE)
    f.take_over()
    f.need("SG gets it out of Brake", f.until(lambda: pilots(f), 3) is not None, f.mode)

    f.land()
    f.need("landing ends the flight from the remote", gets_to(f, ("OVER", None), 5), f.mission()["guided"])
    f.switch(SD, FLY)
    f.stays("after that SD does nothing", 3, 0.5, lambda: not f.armed and f.mode != "GUIDED")


def switch_patrol(f):
    """A patrol flown from the SD switch while the link, the GPS and the battery fail in turn: HARIS never flies on by itself, and says what is really wrong."""
    says = lambda: f.mission()["guided"].get("prompt") or ""
    def fly(what):
        f.need("ready", gets_to(f, ("READY",), 15), f.mission()["guided"])
        f.switch(SD, FLY)
        f.need("SD towards flies the patrol " + what, gets_to(f, ("FLYING",), 12) and f.until(lambda: f.speed > 1, 15) is not None, (f.speed, f.mission()["guided"]))
        time.sleep(3)

    learn_switch(f)
    f.patrol((4, 0), (12, 0), (12, 8), (4, 8), (4, 0))
    f.need("the flight from the remote starts, on the ground", "refused" not in f.path("guide"))
    f.take_off()
    f.need("in the air and still, it is ready", gets_to(f, ("READY",), 15), f.mission()["guided"])
    f.switch(SD, RECORD)
    f.stays("SD away records nothing over a patrol", 3, 1, lambda: pilots(f) and step(f) != "RECORDING")
    f.switch(SD, MIDDLE)

    fly("")
    f.freeze("adapter")
    told = f.until(lambda: f.mission()["guided"]["quiet"], 4)
    f.need("a quiet link is said, after %.1f s" % (told or 0), told is not None and "gone quiet" in says().lower(), f.mission()["guided"])
    f.need("the drone brakes by itself", f.until(lambda: f.mode == "BRAKE", 9) is not None, f.mode)
    f.thaw("adapter")
    f.check("the link is back, and that is known", f.until(lambda: not f.mission()["guided"]["quiet"], 5) is not None, f.mission()["guided"])
    f.stays("the patrol isn't taken up again, with SD still at fly", 6, 1.5, lambda: f.mode == "BRAKE")
    f.take_over()
    f.need("SG gets it out of Brake", f.until(lambda: pilots(f), 3) is not None, f.mode)
    f.switch(SD, MIDDLE)

    fly("again")
    before = f.here()
    f.set("SIM_GPS1_GLTCH_Y", 20 / ACROSS)
    f.need("a GPS jump stops it", f.until(lambda: f.speed < 0.3, 6) is not None, f.speed)
    f.check("within 10 m (%.1f m)" % f.moved(before), f.moved(before) <= 10)
    f.check("it says that the GPS is why, not that the patrol goes on", f.until(lambda: step(f) == "HOLDING" and "GPS" in says(), 4) is not None, f.mission()["guided"])
    f.set("SIM_GPS1_GLTCH_Y", 0)
    f.stays("and it stays there when the GPS is right again, with SD still at fly", 8, 1.5, lambda: step(f) == "HOLDING")
    f.take_over()
    f.switch(SD, MIDDLE)

    fly("a third time")
    f.set("SIM_BATT_VOLTAGE", 10)
    f.need("the battery failsafe lands it", f.until(lambda: f.mode == "LAND", 20) is not None, f.mode)
    before = f.here()
    f.check("it says that the battery is why, not that the pilot took over", f.until(lambda: "battery" in says().lower(), 4) is not None and "you took over" not in says().lower(), f.mission()["guided"])
    f.take_over()
    f.need("the pilot can take it, to land it somewhere better", f.until(lambda: pilots(f), 3) is not None, f.mode)
    for where in (MIDDLE, FLY, MIDDLE):
        f.switch(SD, where)
        f.stays("SD does nothing on this pack", 3, 1.5, lambda: pilots(f) and step(f) == "MIDDLE_FIRST")
    f.land()
    f.check("never back in GUIDED", all(m != "GUIDED" for t, m in f.modes if t > before["t"]), f.modes)


def switch_outside(f):
    """A path recorded with the SD switch leaves the fence: said at once, and HARIS won't fly it."""
    learn_switch(f)
    f.need("the flight from the remote starts, on the ground", "refused" not in f.path("guide"))
    f.take_off()
    f.need("in the air and still, it is ready", gets_to(f, ("READY",), 15), f.mission()["guided"])
    f.switch(SD, RECORD)
    f.need("SD away records", gets_to(f, ("RECORDING",), 4), f.mission()["guided"])
    f.fly_by_hand((18, 0, 3))
    said = lambda: " ".join(str(x) for x in f.mission()["guided"].get("lines", [])).lower()
    f.check("nothing about the fence while inside it", "fence" not in said(), said())
    f.fly_by_hand((FENCE + 2.5, 0, 3))
    f.check("crossing it is said there and then", f.until(lambda: "fence" in said(), 3) is not None, said())
    f.fly_by_hand((18, 0, 3), (0, 0, 3))
    f.switch(SD, MIDDLE)
    f.need("the middle stops the recording", f.until(lambda: step(f) != "RECORDING", 4) is not None, f.mission()["guided"])
    time.sleep(2)
    f.switch(SD, FLY)
    f.stays("SD towards doesn't fly it", 6, 1.2, lambda: pilots(f))
    f.switch(SD, MIDDLE)
    f.land()


CASES = [two_drones, drones_page, laptop_asleep, haris_restarted, gps_lost, gps_jumps, switch_patrol, switch_outside, switch_trouble, switch, low_battery, lost_laptop, repeat_path, limits, switch_wrong, take_over, plotted_path, lost_haris, bad_radio, lost_remote]    # the longest first


def one(name, n, sitl, defaults, out):
    """Flies one case in this process. Returns whether all its checks held."""
    case = next(c for c in CASES if c.__name__ == name)
    f = Flight(sitl, defaults, out / name, n)
    try:
        with f:
            case(f)
    except Failed as e:
        if str(e) not in f.failed:
            f.failed.append(str(e))
        f.log(" FAIL  the flight could not go on:", e)
    print("%s: %d checks held, %d failed" % (name, f.passed, len(f.failed)))
    return not f.failed


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("sitl", type=lambda p: Path(p).expanduser().resolve(), help="the arducopter program")
    ap.add_argument("defaults", type=lambda p: Path(p).expanduser().resolve(), help="ArduPilot's copter.parm")
    ap.add_argument("cases", nargs="*", metavar="case", help=", ".join(c.__name__ for c in CASES))
    ap.add_argument("--jobs", type=int, default=max(1, (os.cpu_count() or 2)))
    ap.add_argument("--out", type=lambda p: Path(p).expanduser().resolve(), help="folder for the logs (default: a temporary one)")
    ap.add_argument("--instance", type=int, help=argparse.SUPPRESS)     # one flight, in this process
    a = ap.parse_args()
    names = a.cases or [c.__name__ for c in CASES]
    unknown = set(names) - {c.__name__ for c in CASES}
    if unknown:
        ap.error("no such case: " + ", ".join(unknown))
    out = a.out or Path(tempfile.mkdtemp(prefix="check-flights-"))
    if a.instance is not None:
        sys.exit(0 if one(names[0], a.instance, a.sitl, a.defaults, out) else 1)

    def fly(i, name):
        t = time.time()
        (out / name).mkdir(parents=True, exist_ok=True)
        said = out / name / "checks.log"
        with open(said, "w") as f:              # as it happens, so that a flight that never ends can be read too
            p = subprocess.run([sys.executable, "-u", __file__, a.sitl, a.defaults, name, "--out", out, "--instance", str(i)], stdout=f, stderr=subprocess.STDOUT)
        print("%s  %s, %.0f s: %s" % ("  ok  " if p.returncode == 0 else " FAIL ", name, time.time() - t, next(c for c in CASES if c.__name__ == name).__doc__), flush=True)
        return name, p.returncode == 0, said.read_text()

    print("Logs in", out, flush=True)
    with ThreadPoolExecutor(a.jobs) as pool:
        results = list(pool.map(fly, range(len(names)), names))
    for name, ok, said in results:
        if not ok:
            print("\n===== %s =====\n%s" % (name, said))
    bad = [name for name, ok, _ in results if not ok]
    print("\n%s" % ("FAILED: " + ", ".join(bad) if bad else "All %d flights passed." % len(results)))
    sys.exit(1 if bad else 0)


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""Checks calibrate.py, as the Drones page uses it, against simulated ArduCopters (SITL). No hardware; takes about a minute.

  python tools/vehicles/check_calibration.py ~/ardupilot/build/sitl/bin/arducopter ~/ardupilot/Tools/autotest/default_params/copter.parm

SITL's "calibration" model is a drone in someone's hands: servo outputs 5 to 8 say which way up it is held, or turn it all
the way round. The simulated sensors get known errors, so a calibration has a right answer.
"""
import subprocess
import sys
import tempfile
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from types import SimpleNamespace

import drone_setup as ds
import fleet
import mavlink_adapter
import battery_values
import flight_log
import quicktune
import starting_values as sv
import no_real_drones

no_real_drones.block()

HERE = Path(__file__).resolve().parent
SITL, DEFAULTS = (Path(p).expanduser().resolve() for p in sys.argv[1:3])
tmp = Path(tempfile.mkdtemp(prefix="calibration-check-"))
failed = []
HELD = {1: (0, 0), 2: (-90, 0), 3: (90, 0), 4: (0, -90), 5: (0, 90), 6: (180, 0)}      # roll, pitch in degrees


def check(what, ok, output=""):
    print("  ok  " if ok else " FAIL ", what, flush=True)
    if not ok:
        failed.append(what)
        print("      ", output)


class Sim:
    def __init__(self, n):
        self.dir, self.address = tmp / ("sim%d" % n), "tcp:127.0.0.1:%d" % (5760 + 10 * n)
        self.dir.mkdir()
        self.n = n
        self.power_on()
        a = SimpleNamespace(data=tmp / ("data%d" % n), baud=115200, bench=[self.address])
        self.bench, self.key = fleet.Bench(a, ds.Profile(HERE / "drone_profile.json")), self.address
        self.bench.look()
        self.bench.set_up(self.key, self.pressed(number=n, name="Drone %d" % n))
        self.hands = None
        self.restarted = self.back()

    def power_on(self):
        self.p = subprocess.Popen([str(SITL), "-I%d" % self.n, "--model", "calibration", "--speedup", "5", "--defaults", str(DEFAULTS), "--home", "51.5,-0.12,20,0"],
                                  cwd=self.dir, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        time.sleep(1.5)

    def back(self):
        """If the page restarted the drone, waits until the page has read it again. Returns whether it had."""
        if self.key not in self.bench.restarting:
            return False
        if self.hands:
            self.hands.close()
        end = time.time() + 60
        while self.key in self.bench.restarting and time.time() < end:
            time.sleep(0.5)
            self.bench.look()
        self.take_hold()
        return True

    def take_hold(self):
        self.hands = ds.Board("tcp:127.0.0.1:%d" % (5762 + 10 * self.n))        # a second line to the simulator
        self.hands.meet()

    def restart(self):
        self.hands.close()
        self.p.kill()
        self.p.wait()
        self.power_on()
        b = ds.Board(self.address)          # SITL starts once someone listens to its first line
        b.meet()
        b.close()
        self.take_hold()

    @property
    def card(self):
        return self.bench.cards[self.key]

    def pressed(self, **more):
        return dict({"key": self.key, "board": self.card.get("board"), "approve": self.card.get("approve")}, **more)

    def servo(self, *pwm):
        for i, v in enumerate(pwm):
            self.hands.command(ds.M.MAV_CMD_DO_SET_SERVO, 5 + i, v)
        self.hands.listen(0.3)

    def hold(self, position, lean=0):
        roll, pitch = HELD[position]
        self.servo(1150, 1500 + round(500 * (roll + lean) / 180), 1500 + 500 * pitch // 180, 1500)
        self.hands.listen(1.5)

    def set(self, **values):
        for p, v in values.items():
            if not self.hands.write(p, v):
                raise RuntimeError("SITL refused " + p)

    def params(self):
        return self.hands.read_all()

    def calibrate(self, what, person):
        """Runs it as the page does. person(card) is called several times a second and does what someone would."""
        t = threading.Thread(target=self.bench.calibrate, args=(self.key, self.pressed(what=what)))
        t.start()
        while t.is_alive():
            if self.card["stage"] == "calibrate":
                person(self.card)
            time.sleep(0.1)
        self.back()
        return self.card


def unchanged(before, after):
    differ = [p for p in before if ds.is_calibration(p) and not ds.same(before[p], after[p])]
    return not differ


MAGNETS = {"SIM_MAG%d_OFS_%s" % (i, axis): v for i in (1, 2, 3) for axis, v in (("X", 60 + 20 * i), ("Y", -90), ("Z", 35 * i))}


def compass_not_saved(sim):
    sim.set(COMPASS_AUTO_ROT=0, **MAGNETS)
    before = sim.params()
    seen = []

    def stop_part_way(card):
        seen.append(card.get("percents", {}))
        if sum(seen[-1].values()) > 60:
            sim.bench.signal(sim.pressed(type="calibrateStop"))
    sim.servo(1250)
    card = sim.calibrate("compass", stop_part_way)
    check("compass: stopped part way, nothing saved", "Stopped" in str(card.get("trouble")) and unchanged(before, sim.params()), card)
    check("compass: the page is told how far each one is", len(seen[-1]) == 3, seen[-1])

    sim.set(SIM_MAG2_OFS_X=2500)            # one compass next to a magnet; the other two are fine
    card = sim.calibrate("compass", lambda card: None)
    check("compass: one of three fails, so none is saved", "didn't work" in str(card.get("trouble")) and unchanged(before, sim.params()), card)


def compass(sim):
    errors = MAGNETS
    sim.set(COMPASS_AUTO_ROT=0, **errors)
    sim.servo(1250)
    card = sim.calibrate("compass", lambda card: None)
    after = sim.params()
    wrong = {p: (after[p.replace("SIM_MAG1", "COMPASS").replace("SIM_MAG2_OFS", "COMPASS_OFS2").replace("SIM_MAG3_OFS", "COMPASS_OFS3")], v)
             for p, v in errors.items()}
    wrong = {p: x for p, x in wrong.items() if abs(abs(x[0]) - abs(x[1])) > 12}
    check("compass: works, and finds the errors put into the simulator", "is calibrated" in str(card.get("done")) and not wrong, (card, wrong))
    book = ds.Book(sim.bench.a.data)
    check("compass: remembered for this drone", ds.same_calibration(book.drones[card["board"]]["calibration"]["compass"], ds.calibration(after)["compass"]))


def person(sim, places, stop_at=None, lean=0):
    """Turns the drone as places(position) says, presses Next, and presses Stop at stop_at. Returns (positions seen, what to do each time)."""
    done = set()

    def do(card):
        n = card.get("position")
        if not card.get("ready") or n in done:
            return
        done.add(n)
        if n == stop_at:
            sim.bench.signal(sim.pressed(type="calibrateStop"))
            return
        sim.hold(places(n), lean if n == 1 else 0)
        sim.bench.signal(sim.pressed(type="calibrateNext", position=n - 1))        # a second press of the last Next: ignored
        sim.bench.signal(sim.pressed(type="calibrateNext", position=n))
    return done, do


def motion_sensor(sim):
    errors = {"SIM_ACC1_BIAS_X": 0.7, "SIM_ACC1_BIAS_Y": -0.3, "SIM_ACC1_BIAS_Z": 0.8, "SIM_ACC2_BIAS_X": -0.6}
    sim.set(**errors)
    before = sim.params()
    done, do = person(sim, lambda n: n, stop_at=3)
    card = sim.calibrate("accelerometer", do)
    check("motion sensor: stopped at the third position, nothing saved",
          done == {1, 2, 3} and "Stopped" in str(card.get("trouble")) and unchanged(before, sim.params()), (done, card))
    done, do = person(sim, lambda n: 1)
    card = sim.calibrate("accelerometer", do)
    check("motion sensor: carries on from the third position", min(done, default=0) == 3, done)
    check("motion sensor: fails if the drone isn't turned over", "didn't work" in str(card.get("trouble")), card)
    done, do = person(sim, lambda n: n)
    card = sim.calibrate("accelerometer", do)
    after = sim.params()
    wrong = {p: (after[p.replace("SIM_ACC1_BIAS", "INS_ACCOFFS").replace("SIM_ACC2_BIAS", "INS_ACC2OFFS")], v) for p, v in errors.items()}
    wrong = {p: x for p, x in wrong.items() if abs(x[0] - x[1]) > 0.05}
    check("motion sensor: works straight after a failed one, and finds the errors put into the simulator",
          done == set(HELD) and "is calibrated" in str(card.get("done")) and "off level" not in card["done"] and not wrong, (done, card, wrong))
    check("after a calibration the page restarts the drone itself, and reads it again",
          "restarted the drone" in card["done"] and card["stage"] == "right" and "Unplug" not in str(card.get("step")), card)


def failed_then_restarted(sim):
    before = sim.params()
    _, do = person(sim, lambda n: 1)
    card = sim.calibrate("accelerometer", do)
    without = "accelerometer" not in ds.calibration(sim.params())
    sim.restart()
    check("motion sensor: after a failed one, a restart brings the old calibration back", "didn't work" in str(card.get("trouble")) and without
          and "accelerometer" in ds.calibration(before) and unchanged(before, sim.params()), (without, card))
    check("setting a drone up ends with the page restarting it", sim.restarted)
    _, do = person(sim, lambda n: n, lean=5)
    card = sim.calibrate("accelerometer", do)
    check("motion sensor: a flat position that wasn't level is remarked on", "degrees off level" in str(card.get("done")), card)


def copied():
    """Calibrating one of two drones that had the same calibration must not make the other look fine."""
    folder = tmp / "copied"
    (folder / "backups").mkdir(parents=True)
    boards = [SimpleNamespace(id="AAAA 000%d" % i, firmware="x") for i in (1, 2)]
    shared = dict({"P%d" % i: i for i in range(100)}, **{"COMPASS_OFS_%s" % a: v for a, v in (("X", 5), ("Y", 6), ("Z", 7))})
    book = ds.Book(folder)
    ds.backup(folder, boards[0], "New drone", shared)
    ds.remember(book, boards[0], {"name": "One", "number": 1}, dict(shared, COMPASS_OFS_X=50))
    ds.remember(book, boards[1], {"name": "Two", "number": 2}, shared)
    due = {d["name"]: d["calibrate"] for d in ds.Book(folder).drones.values()}
    check("the list says which drones still need calibrating", due == {"One": ["accelerometer"], "Two": ["accelerometer", "compass"]}, due)
    todo = ds.left_to_do(boards[1], book, shared, False)
    check("a copied calibration is still reported after the other drone gets a new one", any("same as One had" in t for t in todo), todo)
    todo = ds.left_to_do(boards[0], book, dict(shared, COMPASS_OFS_X=50), False)
    check("and the newly calibrated drone is no longer told to", not any("compass" in t for t in todo), todo)


def own_settings(sim):
    """A set of settings for one drone only: here the one for motors that turn the other way round."""
    name, profile = "motors-reversed-betaflight", sim.bench.profile
    check("an extra set is not part of every drone's settings",
          "FRAME_TYPE" not in profile.values({"number": 2}) and profile.values({"number": 1, "extras": [name]})["FRAME_TYPE"] == 18)
    sim.set(FRAME_TYPE=1, SERVO1_FUNCTION=36, SERVO2_FUNCTION=33, SERVO3_FUNCTION=34, SERVO4_FUNCTION=35)       # a quad X in Betaflight's motor order
    sim.bench.inspect(sim.key)
    check("without the extra set, the page leaves the motor layout alone", sim.card["stage"] == "right" and not sim.card["changes"], sim.card)

    def choose(on):
        book = ds.Book(sim.bench.a.data)
        book.drones[sim.card["board"]]["extras"] = [name] if on else []
        book.save()
        sim.bench.inspect(sim.key)
    choose(True)
    offered = {c["param"] for c in sim.card["changes"]}
    check("choosing it only shows the five changes, and waits", sim.card["stage"] == "differs" and "Write" in sim.card["step"] and offered ==
          {"FRAME_TYPE", "SERVO1_FUNCTION", "SERVO2_FUNCTION", "SERVO3_FUNCTION", "SERVO4_FUNCTION"} and sim.params()["FRAME_TYPE"] != 18, sim.card)
    sim.bench.set_up(sim.key, sim.pressed())
    sim.back()
    now = sim.params()
    check("after the press they are written, the drone restarted and read back",
          [now[p] for p in sorted(offered)] == [18, 33, 34, 35, 36] and sim.card["stage"] == "right" and "restarted" in sim.card["done"], sim.card)
    check("the drawing follows the drone's new layout", sim.card["frame"]["motors"] == ds.QUADS[18] and sim.card["extras"][0]["on"], sim.card["frame"])
    check("a set that HARIS wrote can be put back", sim.card["extras"][0]["canPutBack"] and not sim.card["extras"][0]["goingBack"], sim.card["extras"])
    sim.bench.choose_set(sim.key, dict(sim.pressed(), extra=name, on=False))
    back = {c["param"]: c["to"] for c in sim.card["changes"]}
    check("taking it off shows the old values going back, and writes nothing", sim.card["stage"] == "differs" and set(back) == offered
          and sim.card["extras"][0]["goingBack"] and not sim.card["extras"][0]["on"] and sim.params()["FRAME_TYPE"] == 18 and "still has the settings" in sim.card["step"]
          and not [r for r in sim.card["ready"] if r["done"] and "Settings" in r["what"]], sim.card)
    choose(False)                           # as a page before this record was kept left it: unticked, nothing else
    check("a set that was only unticked, and is still on the drone, is not called matching", sim.card["stage"] == "differs" and set(
        c["param"] for c in sim.card["changes"]) == offered and "still has the settings" in sim.card["step"], sim.card)
    sim.bench.choose_set(sim.key, dict(sim.pressed(), extra=name, on=True))
    check("ticking it again drops that", sim.card["stage"] == "right" and not sim.card["changes"] and not sim.card["extras"][0]["goingBack"], sim.card)


def starting(sim):
    """Starting values for tuning: chosen per drone, shown first, written on the usual press, and taken off again."""
    as_found = {p: v for p, v in sim.params().items() if p in sv.PARAMS}
    choice = {"props": "5", "cells": 4, "halved": 1}
    check("starting values: the settings are ones this firmware has, and none is in everyone's set",
          set(as_found) == set(sv.PARAMS) and not set(sv.PARAMS) & set(sim.bench.profile.values({"number": 1})), sorted(set(sv.PARAMS) - set(as_found)))
    sim.bench.inspect(sim.key)
    check("starting values: none chosen, so the page asks for none", sim.card["own"][sv.NAME]["chosen"] is None and not sim.card["changes"], sim.card["own"][sv.NAME])
    # As the real Drone 1 is: the values were written by another tool, after this drone's last backup
    wrote = sv.values(choice, sim.params())
    sim.set(**wrote)
    sim.bench.choose_own(sim.key, dict(sim.pressed(), set=sv.NAME, **choice))
    t = sim.card["own"][sv.NAME]
    check("starting values: values already on the drone are recognised, with nothing to write", sim.card["stage"] == "right" and t["on"]
          and t["chosen"] == choice and "halved" in t["says"], sim.card)
    check("starting values: what the drone had before them is found in its own backup", t["canPutBack"] and t["from"], t)
    sim.set(ATC_RAT_RLL_P=0.2)
    sim.bench.inspect(sim.key)
    check("starting values: a tuning setting changed behind the page's back shows as differing, and is not offered as a change to write",
          not sim.card["changes"] and not sim.card["own"][sv.NAME]["on"] and len(sim.card["own"][sv.NAME]["differs"]) == 1, sim.card["changes"])
    sim.set(ATC_RAT_RLL_P=wrote["ATC_RAT_RLL_P"])
    sim.bench.inspect(sim.key)
    old = next(b["file"] for b in sim.card["backups"])
    sim.bench.restore(sim.key, dict(sim.pressed(), file=old), False)
    differ = len([p for p in wrote if not ds.same(wrote[p], as_found[p])])
    check("starting values: comparing with a backup from before them warns that it would undo them",
          sim.card["stage"] == "restore" and sim.card["tuning"] == differ >= 15, (sim.card.get("tuning"), differ))
    sim.bench.inspect(sim.key)
    sim.bench.choose_own(sim.key, dict(sim.pressed(), set=sv.NAME, on=False))
    back = {c["param"] for c in sim.card["changes"]}
    check("starting values: taking them off shows the old values going back, and writes nothing", sim.card["stage"] == "differs"
          and len(back) == differ and sim.card["own"][sv.NAME]["goingBack"] and sim.params()["INS_GYRO_FILTER"] == 80, sim.card["changes"])
    sim.bench.set_up(sim.key, sim.pressed())
    sim.back()
    now = sim.params()
    check("starting values: after the press the drone is as it was found", all(ds.same(now[p], v) for p, v in as_found.items())
          and sim.card["stage"] == "right" and not sim.card["own"][sv.NAME]["goingBack"] and not sim.card["own"][sv.NAME]["chosen"],
          {p: (now[p], v) for p, v in as_found.items() if not ds.same(now[p], v)})
    # A drone that never had them: chosen, shown, written, then changed
    big = {"props": "10", "cells": 6, "halved": 0}
    sim.bench.choose_own(sim.key, dict(sim.pressed(), set=sv.NAME, **big))
    offered = {c["param"]: c["to"] for c in sim.card["changes"]}
    check("starting values: choosing shows the changes in plain words, and writes nothing", sim.card["stage"] == "differs"
          and offered.get("INS_GYRO_FILTER") == "40 Hz" and offered.get("MOT_BAT_VOLT_MAX") == "25.2 V" and "ATC_RAT_RLL_P" not in offered
          and not sim.card["own"][sv.NAME]["on"] and ds.same(sim.params()["INS_GYRO_FILTER"], as_found["INS_GYRO_FILTER"]), sim.card["changes"])
    sim.bench.set_up(sim.key, sim.pressed())
    sim.back()
    now = sim.params()
    check("starting values: after the press they are on the drone and can be taken off", now["INS_GYRO_FILTER"] == 40 and ds.same(now["MOT_BAT_VOLT_MIN"], 19.8)
          and int(now["LOG_BITMASK"]) & 1 and sim.card["own"][sv.NAME]["on"] and sim.card["own"][sv.NAME]["canPutBack"] and sim.card["stage"] == "right", sim.card)
    sim.bench.choose_own(sim.key, dict(sim.pressed(), set=sv.NAME, **dict(big, halved=2)))
    check("starting values: halving the gains twice asks for the six gains only", sorted(c["param"] for c in sim.card["changes"]) == sorted(
        "ATC_RAT_%s_%s" % (a, g) for a in ("RLL", "PIT") for g in "PID") and ds.same(sim.bench.profile.values(ds.Book(sim.bench.a.data).drones[sim.card["board"]])["ATC_RAT_PIT_D"], 0.0009), sim.card["changes"])
    sim.bench.set_up(sim.key, sim.pressed())
    sim.back()
    sim.bench.choose_own(sim.key, dict(sim.pressed(), set=sv.NAME, on=False))
    sim.bench.set_up(sim.key, sim.pressed())
    sim.back()
    now = sim.params()
    check("starting values: taken off after two changes, the drone is again as it was found", all(ds.same(now[p], v) for p, v in as_found.items()),
          {p: (now[p], v) for p, v in as_found.items() if not ds.same(now[p], v)})
    check("starting values: a choice that makes no sense is refused", sv.choice({"props": "7", "cells": 4}) is None and sv.choice({"props": "5", "cells": 0}) is None
          and sv.choice({"props": "5", "cells": 4, "halved": 9}) is None)


def battery_and_filter(sim):
    """A drone's own battery settings and its noise filter: chosen per drone, shown first, written on the usual press."""
    own = lambda name: sim.card["own"][name]
    pick = lambda name, **more: sim.bench.choose_own(sim.key, dict(sim.pressed(), set=name, **more))
    sim.bench.inspect(sim.key)
    found = sim.params()
    check("battery: not part of every drone's settings, and nothing is asked for until chosen",
          not set(battery_values.PARAMS) & set(sim.bench.profile.values({"number": 2})) and own("battery")["chosen"] is None and not sim.card["changes"])
    # As the real Drone 1 will be: the six values written by another tool
    agreed = {"BATT_CAPACITY": 1000, "BATT_LOW_MAH": 350, "BATT_FS_VOLTSRC": 1, "BATT_LOW_VOLT": 14.4, "BATT_CRT_VOLT": 14.0, "BATT_ARM_VOLT": 16.0}
    check("battery: 1000 mAh and 4 cells give the six values agreed for Drone 1",
          all(ds.same(v, agreed[p]) for p, v in battery_values.values({"capacity": 1000, "cells": 4}, found).items()) and len(agreed) == len(battery_values.values({"capacity": 1000, "cells": 4}, found)))
    sim.set(**agreed)
    pick("battery", capacity=1000, cells=4)
    check("battery: values already on the drone are recognised, with nothing to write", sim.card["stage"] == "right" and own("battery")["on"]
          and own("battery")["says"] == "1000 mAh, 4 cells, low with 350 mAh left" and own("battery")["canPutBack"], own("battery"))
    old = next(b["file"] for b in sim.card["backups"])
    sim.bench.restore(sim.key, dict(sim.pressed(), file=old), False)
    check("battery: comparing with a backup from before them warns that it would undo them", sim.card["stage"] == "restore"
          and sim.card["tuning"] >= 5 and "battery" in sim.card["tuningOf"], (sim.card.get("tuning"), sim.card.get("tuningOf")))
    sim.bench.inspect(sim.key)
    # 24 Dec 2026: another tool gave Drone 1 its real pack size, and a later Write on the card put the kept 1000 mAh back
    sim.set(BATT_CAPACITY=2000, BATT_LOW_MAH=400)
    sim.bench.inspect(sim.key)
    check("battery: values changed on the drone by another tool are not offered as changes to write: the card asks which is right",
          sim.card["stage"] == "right" and not sim.card["changes"] and not own("battery")["on"] and not own("battery")["pending"]
          and [(d["now"], d["kept"]) for d in own("battery")["differs"]] == [("2000 mAh", "1000 mAh"), ("400 mAh", "350 mAh")], (sim.card["stage"], sim.card["changes"], own("battery")))
    sim.bench.set_up(sim.key, sim.pressed())
    sim.back()
    check("battery: a Write press for something else leaves them alone", ds.same(sim.params()["BATT_CAPACITY"], 2000) and ds.same(sim.params()["BATT_LOW_MAH"], 400))
    pick("battery", again=True)
    check("battery: 'my earlier choice is right' lists the two changes with old and new, and writes nothing",
          [(c["from"], c["to"]) for c in sim.card["changes"]] == [("2000 mAh", "1000 mAh"), ("400 mAh", "350 mAh")] and own("battery")["pending"]
          and ds.same(sim.params()["BATT_CAPACITY"], 2000), sim.card["changes"])
    pick("battery", keep=True)
    check("battery: 'the drone is right' makes its values the choice, with nothing to write", sim.card["stage"] == "right" and not sim.card["changes"]
          and own("battery")["on"] and own("battery")["says"] == "2000 mAh, 4 cells, low with 400 mAh left" and ds.same(sim.params()["BATT_CAPACITY"], 2000), own("battery"))
    sim.set(**agreed)
    sim.bench.inspect(sim.key)
    pick("battery", keep=True)
    check("battery: and back again", own("battery")["on"] and own("battery")["says"] == "1000 mAh, 4 cells, low with 350 mAh left", own("battery"))
    pick("battery", capacity=2200, cells=3)
    offered = {c["what"]: c["to"] for c in sim.card["changes"]}
    check("battery: another pack shows its changes in plain words, and writes nothing", offered.get("Battery capacity") == "2200 mAh"
          and offered.get("Voltage that counts as low") == "10.8 V" and offered.get("Capacity left that counts as low") == "770 mAh"
          and ds.same(sim.params()["BATT_CAPACITY"], 1000), offered)
    pick("battery", on=False)
    sim.bench.set_up(sim.key, sim.pressed())
    sim.back()
    now = sim.params()
    check("battery: taken off, the drone is as it was found", all(ds.same(now[p], found[p]) for p in battery_values.PARAMS) and not own("battery")["chosen"],
          {p: (now[p], found[p]) for p in battery_values.PARAMS})
    check("battery: the charge left that counts as low can be typed, within reason",
          battery_values.values(battery_values.choice({"capacity": 2000, "cells": 4, "low": 400}), {})["BATT_LOW_MAH"] == 400
          and battery_values.values(battery_values.choice({"capacity": 2000, "cells": 4}), {})["BATT_LOW_MAH"] == 700
          and "low" not in battery_values.choice({"capacity": 1000, "cells": 4, "low": 350})
          and battery_values.choice({"capacity": 2000, "cells": 4, "low": 50}) is None and battery_values.choice({"capacity": 2000, "cells": 4, "low": 1900}) is None)
    full = battery_values.choice({"capacity": 2000, "cells": 4, "low": 500, "critical": 300})
    check("battery: a critical charge can be given too, below the low one", battery_values.values(full, {})["BATT_CRT_MAH"] == 300
          and battery_values.says(full) == "2000 mAh, 4 cells, low with 500 mAh left, critical with 300 mAh left"
          and "BATT_CRT_MAH" not in battery_values.values(battery_values.choice({"capacity": 2000, "cells": 4}), {})
          and battery_values.choice({"capacity": 2000, "cells": 4, "low": 500, "critical": 600}) is None)
    check("battery: a pack that makes no sense is refused", battery_values.choice({"capacity": 5, "cells": 4}) is None and battery_values.choice({"capacity": "x"}) is None)

    check("noise filter: nothing to aim at before a log is read", own("noise-filter")["measured"] is None and "No flight log" in own("noise-filter")["why"])
    pick("noise-filter")
    check("noise filter: asking for it without a measured hover is refused", sim.card["stage"] == "problem" and "no hover" in sim.card["message"], sim.card)
    book = ds.Book(sim.bench.a.data)
    book.drones[sim.card.get("board") or next(iter(book.drones))]["log"] = {"name": "2026-12-23 log 00007", "rows": [], "remarks": [], "next": "",
        "noise": {"freq": 283, "level": 5.4, "clear": 5.9, "throttle": 0.365, "batches": 29, "rate": 1000, "afterFilter": False, "notch": None}}
    book.save()
    sim.bench.inspect(sim.key)
    check("noise filter: a measured hover is offered", own("noise-filter")["measured"]["freq"] == 283 and "283 Hz" in own("noise-filter")["would"], own("noise-filter"))
    pick("noise-filter")
    first = {c["param"]: c["to"] for c in sim.card["changes"]}
    check("noise filter: the drone hides most of its settings until the filter is on, so the first press is for two",
          first == {"INS_HNTCH_ENABLE": "on (1)", "INS_LOG_BAT_OPT": "after filtering (2)"} and own("noise-filter")["more"] == 4
          and sim.params()["INS_HNTCH_ENABLE"] == 0, (first, own("noise-filter")))
    sim.bench.set_up(sim.key, sim.pressed())
    sim.back()
    second = {c["param"]: c["to"] for c in sim.card["changes"]}
    check("noise filter: once it is on, the rest shows and waits for a second press", sim.card["stage"] == "differs" and second.get("INS_HNTCH_FREQ") == "283 Hz"
          and second.get("INS_HNTCH_BW") == "142 Hz" and second.get("INS_HNTCH_REF") == "0.36"
          and not own("noise-filter")["on"], (sim.card["stage"], second))
    sim.bench.set_up(sim.key, sim.pressed())
    sim.back()
    now = sim.params()
    check("noise filter: after the second press it is on the drone, aimed as measured", now["INS_HNTCH_FREQ"] == 283 and now["INS_HNTCH_MODE"] == 1
          and ds.same(now["INS_HNTCH_REF"], 0.36) and int(now["INS_LOG_BAT_OPT"]) & 2 and own("noise-filter")["on"] and sim.card["stage"] == "right", sim.card)
    pick("noise-filter", on=False)
    sim.bench.set_up(sim.key, sim.pressed())
    sim.back()
    book = ds.Book(sim.bench.a.data)
    book.drones[sim.card["board"]].pop("log")           # the made-up log, so that the log checks start clean
    book.save()
    check("noise filter: taken off, it is off on the drone again", sim.params()["INS_HNTCH_ENABLE"] == 0 and not own("noise-filter")["chosen"]
          and sim.card["stage"] == "right", sim.card)


def tune_in_the_air(sim):
    """Setting up ArduPilot's QuikTune: locked until the logs allow it, the script copied to the drone, the settings on the usual press."""
    own = lambda: sim.card["own"][quicktune.NAME]
    pick = lambda name=quicktune.NAME, **more: sim.bench.choose_own(sim.key, dict(sim.pressed(), set=name, **more))
    sim.bench.inspect(sim.key)
    found = sim.params()
    check("tune in the air: locked on a drone whose logs don't show a hover and a Loiter hold", not own()["unlocked"] and len(own()["lines"]) == 2
          and not any(r["done"] for r in own()["lines"]), own())
    pick(channel=9, axes=1)
    check("tune in the air: locked means the settings are refused, not just greyed out", sim.card["stage"] == "problem" and "stays locked" in sim.card["message"], sim.card)
    sim.bench.inspect(sim.key)
    sim.bench.tune_script(sim.key, sim.pressed())
    check("tune in the air: locked means the script isn't copied either", sim.card["stage"] == "problem" and not (sim.dir / "scripts" / quicktune.SCRIPT).exists(), sim.card)
    book = ds.Book(sim.bench.a.data)
    book.drones[next(iter(book.drones))]["passed"] = {"hover": "2026-12-23 log 00007", "hold": "2026-12-24 log 00009"}
    book.save()
    sim.bench.inspect(sim.key)
    check("tune in the air: a good hover and a filtered Loiter hold on record open it", own()["unlocked"] and not own()["scriptOn"] and 9 in own()["free"] and 7 not in own()["free"], own())
    # The script comes from ArduPilot. Where this checkout sits beside one, its copy stands in for the download
    local = DEFAULTS.parents[3] / "libraries" / "AP_Scripting" / "applets" / quicktune.SCRIPT
    kept = sim.bench.a.data / "scripts" / ("Copter-%s %s" % (quicktune.version(sim.card["firmware"]), quicktune.SCRIPT))
    if local.exists():
        kept.parent.mkdir(parents=True, exist_ok=True)
        kept.write_bytes(local.read_bytes())
    sim.bench.tune_script(sim.key, sim.pressed())
    sim.back()
    on_drone = sim.dir / "scripts" / quicktune.SCRIPT
    check("tune in the air: the script for this firmware is copied to the drone and reads back the same", on_drone.exists() and kept.exists()
          and on_drone.read_bytes() == kept.read_bytes() and own()["script"]["fingerprint"] == quicktune.fingerprint(kept) and "memory card" in (sim.card.get("done") or ""), sim.card)
    check("tune in the air: copying the script switches nothing on", sim.params()["SCR_ENABLE"] == found["SCR_ENABLE"] == 0 and not sim.card["changes"])
    pick(channel=7, axes=1)
    check("tune in the air: a switch channel that already does something is refused", sim.card["stage"] == "problem" and "already" in sim.card["message"], sim.card)
    sim.bench.inspect(sim.key)
    pick(channel=9, axes=1)
    first = {c["param"]: c["to"] for c in sim.card["changes"]}
    check("tune in the air: the first press is for scripts and the switch", first == {"SCR_ENABLE": "on (1)", "RC9_OPTION": "starts and saves the tune (300)"}
          and own()["more"] == 4 and sim.params()["RC9_OPTION"] == 0, (first, own()))
    sim.bench.set_up(sim.key, sim.pressed())
    sim.back()
    def started():                          # the script starts a few seconds after the drone
        end = time.time() + 40
        while time.time() < end and not sim.card["own"][quicktune.NAME]["scriptOn"]:
            time.sleep(2)
            sim.bench.inspect(sim.key)
    started()
    second = {c["param"]: c["to"] for c in sim.card["changes"]}
    check("tune in the air: with the script running, its own settings show and wait for a second press", own()["scriptOn"]
          and second == {"QUIK_ENABLE": "on (1)", "QUIK_AXES": "roll only (1)"}, (own(), second))
    sim.bench.set_up(sim.key, sim.pressed())
    sim.back()
    started()
    now = sim.params()
    check("tune in the air: after the second press it is set up, for roll only", now["QUIK_ENABLE"] == 1 and now["QUIK_AXES"] == 1 and now["RC9_OPTION"] == 300
          and own()["on"] and sim.card["stage"] == "right", sim.card)
    pick(channel=9, axes=2)
    check("tune in the air: the next part is one change", [c["to"] for c in sim.card["changes"]] == ["pitch only (2)"], sim.card["changes"])
    pick(channel=9, axes=1)
    # After a tune the drone has gains of its own. The page must not offer to undo them
    pick(sv.NAME, props="5", cells=4, halved=1)
    sim.bench.set_up(sim.key, sim.pressed())
    sim.back()
    sim.set(ATC_RAT_RLL_P=0.11, ATC_RAT_RLL_I=0.11, ATC_RAT_RLL_D=0.004)
    sim.bench.inspect(sim.key)
    check("tune in the air: gains that changed on the drone are not offered as changes to undo: the card asks which is right",
          not sim.card["changes"] and len(sim.card["own"][sv.NAME]["differs"]) == 3 and not sim.card["own"][sv.NAME]["on"], sim.card["changes"])
    pick(sv.NAME, keep=True)
    now = sim.params()
    check("tune in the air: keeping what the drone has now writes nothing and ends the mismatch", sim.card["stage"] == "right" and not sim.card["changes"]
          and sim.card["own"][sv.NAME]["on"] and ds.same(now["ATC_RAT_RLL_P"], 0.11) and ds.same(now["ATC_RAT_PIT_P"], 0.0675), sim.card["changes"])
    pick(on=False)
    sim.bench.set_up(sim.key, sim.pressed())
    sim.back()
    now = sim.params()
    check("tune in the air: taken off, scripts are off and the switch is free again", now["SCR_ENABLE"] == 0 and now["RC9_OPTION"] == 0
          and sim.card["stage"] == "right" and ds.same(now["ATC_RAT_RLL_P"], 0.11), {p: now.get(p) for p in ("SCR_ENABLE", "RC9_OPTION", "QUIK_ENABLE")})


# A quad in Betaflight's motor order with every motor turning the other way to quad X. Output: [corner, clockwise?]
REVERSED = {1: ["rear right", False], 2: ["front right", True], 3: ["rear left", True], 4: ["front left", False]}
# As the real Drone 1 is: a standard quad X in Betaflight's motor order, which its outputs 36/33/34/35 already allow for
AS_FOUND = {1: ["rear right", True], 2: ["front right", False], 3: ["rear left", False], 4: ["front left", True]}


def motor_check(sim, real, see=None):
    """Does the four steps as the page does. real is how the drone is really built; see(k) can answer differently."""
    outputs = []
    for k in range(4):
        raw = {}
        sim.hands.also = lambda t, x: [raw.__setitem__(o, max(raw.get(o, 0), getattr(x, "servo%d_raw" % o))) for o in (1, 2, 3, 4)] if t == "SERVO_OUTPUT_RAW" else None
        sim.hands.command(ds.M.MAV_CMD_SET_MESSAGE_INTERVAL, ds.M.MAVLINK_MSG_ID_SERVO_OUTPUT_RAW, 50000)
        t = threading.Thread(target=sim.bench.motor_spin, args=(sim.key, sim.pressed()))
        t.start()
        while t.is_alive():
            sim.hands.listen(0.1)
        sim.hands.also = lambda t, x: None
        turned = [o for o in raw if raw[o] > min(raw.values()) + 20]
        outputs.append(turned)
        corner, cw = see(k) if see else real[turned[0]] if len(turned) == 1 else (None, None)
        sim.bench.motor_answer(sim.key, dict(sim.pressed(), corner=corner, cw=cw))
    return outputs


def motors(sim):
    """The motor check, on a drone that has the reversed layout written (own_settings), then on one that still needs it."""
    v = ds.motor_verdict
    quad_x = {"FRAME_CLASS": 1, "FRAME_TYPE": 1, "SERVO1_FUNCTION": 33, "SERVO2_FUNCTION": 34, "SERVO3_FUNCTION": 35, "SERVO4_FUNCTION": 36}
    right = [{"corner": c, "cw": cw} for c, cw in (("front right", False), ("rear right", True), ("rear left", False), ("front left", True))]
    check("verdict: a standard quad X passes", v(quad_x, right)[0])
    one = [dict(a, cw=not a["cw"]) if k == 2 else a for k, a in enumerate(right)]
    check("verdict: one motor the wrong way is named, and no settings are offered", not v(quad_x, one)[0] and "rear left motor turns the wrong way" in v(quad_x, one)[1] and not v(quad_x, one)[2], v(quad_x, one))
    check("verdict: a motor that never turned", "Motor C never turned" in v(quad_x, [right[0], right[1], None, right[3]])[1])
    check("verdict: the same corner twice is not guessed at", "same corner" in v(quad_x, [right[0], right[0], right[2], right[3]])[1])

    sim.bench.inspect(sim.key)
    check("motors: a drone that hasn't been checked is told to", "Motor check" in str(sim.card["step"]) and sim.card["motorCheck"]["letter"] == "A", sim.card)
    t = threading.Thread(target=sim.bench.motor_spin, args=(sim.key, sim.pressed()))
    began = time.time()
    t.start()
    while t.is_alive():
        if sim.card.get("spinning"):
            sim.bench.stop_motor.set()
        time.sleep(0.05)
    check("motors: Stop ends a spin early, and that step is asked for again", not sim.card["motorCheck"]["spun"] and sim.card["motorCheck"]["step"] == 1, sim.card)
    sim.bench.motor.pop(sim.key, None)
    outputs = motor_check(sim, REVERSED)
    check("motors: each press turns one motor only, in the drone's test order", outputs == [[2], [1], [3], [4]], outputs)
    check("motors: a drone built as its settings say passes", sim.card["motors"]["ok"] and sim.card["motors"]["current"] and "Remote check" in sim.card["step"], sim.card)
    check("motors: the drone is left disarmed", not sim.hands.armed)

    sim.bench.choose_set(sim.key, dict(sim.pressed(), extra="motors-reversed-betaflight", on=False))
    sim.bench.set_up(sim.key, sim.pressed())                    # the set comes off: back to quad X in Betaflight's motor order
    sim.back()
    check("motors: after the motor settings change, the check is out of date", not sim.card["motors"]["current"] and "Motor check" in str(sim.card["step"]), sim.card)
    sim.bench.motor_spin(sim.key, sim.pressed())
    sim.bench.motor_answer(sim.key, dict(sim.pressed(), none=True))
    check("motors: after 'nothing turned', the next press is a little stronger", sim.card["motorCheck"]["power"] == 9 and sim.card["motorCheck"]["step"] == 1, sim.card)
    sim.bench.motor.pop(sim.key, None)
    outputs = motor_check(sim, REVERSED)
    offered = {c["param"] for c in sim.card["changes"]}
    check("motors: a reversed drone fails, and the settings that fix it are shown, not written", not sim.card["motors"]["ok"] and sim.card["stage"] == "differs"
          and offered == {"FRAME_TYPE", "SERVO1_FUNCTION", "SERVO2_FUNCTION", "SERVO3_FUNCTION", "SERVO4_FUNCTION"} and sim.params()["FRAME_TYPE"] == 1, (outputs, sim.card))
    sim.bench.set_up(sim.key, sim.pressed())
    sim.back()
    motor_check(sim, REVERSED)
    check("motors: once they are written, the same drone passes", sim.card["motors"]["ok"] and sim.card["motors"]["current"] and sim.card["stage"] == "right", sim.card)

    # What happened on the real Drone 1: the reversed set was written to a drone that was right all along
    outputs = motor_check(sim, AS_FOUND)
    back = {c["param"] for c in sim.card["changes"]}
    check("motors: a set that doesn't suit the drone fails in plain words, and the old values are shown, not written",
          not sim.card["motors"]["ok"] and "nothing is wrong with the motors" in sim.card["motors"]["text"] and "What to do" in sim.card["motors"]["text"]
          and sim.card["stage"] == "differs" and back == offered and sim.card["extras"][0]["goingBack"] and sim.params()["FRAME_TYPE"] == 18, (outputs, sim.card))
    sim.bench.set_up(sim.key, sim.pressed())
    sim.back()
    now = sim.params()
    check("motors: after the press the drone has what it had before the set, read back",
          [now[p] for p in sorted(offered)] == [1, 36, 33, 34, 35] and sim.card["stage"] == "right" and not sim.card["extras"][0]["on"]
          and not sim.card["extras"][0]["goingBack"] and not sim.card["extras"][0]["canPutBack"], (now["FRAME_TYPE"], sim.card))
    check("motors: and the motor check is out of date", not sim.card["motors"]["current"] and "Motor check" in str(sim.card["step"]), sim.card)
    motor_check(sim, AS_FOUND)
    check("motors: with its old settings that drone passes", sim.card["motors"]["ok"] and sim.card["motors"]["current"] and not sim.card["changes"], sim.card)


def remote_person(sim, wrong=False, slip=False):
    """Someone with the remote, doing what the page asks, sticks moving at a hand's pace. With wrong, a remote that doesn't suit
    the drone. With slip, someone who pushes the roll stick the wrong way the first time."""
    ov, did, began = [1500, 1500, 1000, 1500, 1000, 1000, 0, 1000], set(), {}     # mode switch on channel 8, as the profile says
    at, last = list(ov), ""
    t = threading.Thread(target=sim.bench.remote, args=(sim.key, sim.pressed()))
    t.start()
    while t.is_alive():
        say = sim.card.get("message") or ""
        began.setdefault(say, time.time())
        if time.time() - began[say] < 0.8:                      # still reading the new line, hands carrying on with the last one
            say = last
        first, last = say not in did, say
        did.add(say)
        if "throttle stick all the way up" in say:
            ov[2] = 1950
        elif "throttle stick all the way down" in say:
            ov[2] = 1000
        elif "throttle stick to the middle" in say:
            ov[2] = 1500
        elif "roll stick" in say:
            ov[0] = 1100 if slip and "Once more" not in say else 1900
        elif "pitch stick" in say:
            ov[1] = 1900 if wrong else 1100
        elif "yaw stick" in say:
            ov[3] = 1100
        elif "Let go" in say:
            ov[0] = ov[1] = ov[3] = 1500
        elif "flight mode switch" in say:
            mode_began = min(v for k, v in began.items() if "flight mode switch" in k)
            ov[5 if wrong else 7] = (1000, 1500, 1900)[min(2, int(time.time() - mode_began))]
            if time.time() - mode_began > 3.5 and "next" not in did:
                did.add("next")
                sim.bench.signal(sim.pressed(type="calibrateNext"))
        elif "switch the remote off" in say and first:
            ov[:] = [0] * 8                                     # gives the channels back to the simulated receiver...
            if not wrong:
                sim.set(SIM_RC_FAIL=1)                          # ...which then goes silent
        elif "remote on again" in say and first:
            sim.set(SIM_RC_FAIL=0)
        # Sticks take a second or more to get there; switches, and a remote going off, don't
        at = [v if k > 3 or not v or not at[k] else at[k] + max(-40, min(40, v - at[k])) for k, v in enumerate(ov)]
        if any(ov) or first:                                    # once released, silence: any override counts as a remote that is on
            sim.hands.m.mav.rc_channels_override_send(sim.hands.sysid, 1, *at)
        sim.hands.listen(0.1)
    sim.said = sorted(did)
    return sim.card


def remote_right(sim):
    card = remote_person(sim)
    r = card.get("remote") or {}
    check("remote: a remote that suits the drone passes", r.get("ok") and r.get("current") and not r.get("findings"), card)
    check("remote: it notes the switch positions and how soon the drone noticed the remote going off",
          any("Stabilize, Alt Hold, Loiter" in n for n in r.get("notes", [])) and any("noticed after" in n for n in r.get("notes", [])), r)
    check("remote: nothing was changed on the drone, and it is disarmed", not sim.hands.armed)
    card = remote_person(sim, slip=True)
    check("remote: a stick pushed the wrong way once is asked for again, not called reversed", card["remote"]["ok"] and not card["remote"]["findings"]
          and any("Once more" in m for m in sim.said), (card["remote"], sim.said[-12:]))
    done = {x["what"]: x["done"] for x in card["ready"]}
    book = ds.Book(sim.bench.a.data).drones[card["board"]]
    check("ready to fly: the list shows the remote done and the motors open, and the drone's entry says so too",
          done["Remote check"] and not done["Motor check"] and "Motor check" in book["open"] and "Remote check" not in book["open"], (done, book["open"]))
    def why_not():
        """What the adapter on a radio link would say about this drone, as far as the list goes."""
        d = object.__new__(mavlink_adapter.Drone)
        d.data, d.board, d.known, d.name, d.sysid, d.log, d.watch = sim.bench.a.data, card["board"], False, None, 8, lambda *a: None, False
        d.calibrate, d.open = [], []
        d.fresh = lambda: False
        d.ekf, d.armed, d.alt, d.fix, d.sats, d.hdop = None, False, None, 0, 0, 99.0
        d.low_battery, d.ap = False, None
        d.recognise()
        return d.not_ready(None)
    check("ready to fly: HARIS won't take a drone with a check open, and says which", "not ready to fly (motor check)" in why_not(), why_not())
    sim.bench.by_hand(sim.key, sim.pressed(what="motors"))
    check("ready to fly: and takes it once the list is done (the next reason is an ordinary one)", "no recent position" in why_not(), why_not())
    done = {x["what"]: x["done"] for x in sim.card["ready"]}
    check("ready to fly: a check taken on by hand counts, and is shown as such", done.get("Motor check (checked by hand)") is True, sim.card["ready"])
    sim.set(FLTMODE6=3)
    sim.bench.inspect(sim.key)
    check("remote: out of date once a flight mode setting changes", not sim.card["remote"]["current"] and "Remote check" in ds.Book(sim.bench.a.data).drones[card["board"]]["open"], sim.card)


def remote_wrong(sim):
    card = remote_person(sim, wrong=True)
    found = " ".join((card.get("remote") or {}).get("findings", []))
    check("remote: a pitch stick the wrong way round is found after asking twice, and the remote is named first",
          "pitch stick read the wrong way round for the drone, twice" in found and "on the remote first" in found, card)
    check("remote: the throttle and yaw sticks, moved at a hand's pace, are not blamed", "throttle" not in found and "yaw" not in found, found)
    check("remote: a mode switch on another channel is found, and named", "didn't move channel 8" in found and "channel 6 did move" in found, found)
    check("remote: a drone that doesn't notice the remote going off is found", "didn't notice that the remote was switched off" in found, found)
    check("remote: so it fails, and stays open on the list", not card["remote"]["ok"] and not {x["what"]: x["done"] for x in card["ready"]}["Remote check"], card)


def flight_log_fetch(never_armed, motors_tested):
    """The drone's own log, fetched as the page does. These simulators never fly, so no log has a flight in it."""
    sim = never_armed
    sim.bench.read_log(sim.key, sim.pressed())
    check("log: a drone with no log is told so", "no flight log to read" in str(sim.card.get("trouble")) and not sim.card.get("log"), sim.card)
    sim = motors_tested
    sim.bench.read_log(sim.key, sim.pressed())
    kept = {f.stat().st_size: f for f in Path(sim.bench.a.data, "logs").rglob("*.bin")}
    whole = [f for f in sim.dir.rglob("*.BIN") if f.stat().st_size in kept and f.read_bytes() == kept[f.stat().st_size].read_bytes()]
    check("log: fetched from the drone whole, byte for byte", len(whole) >= 1, (kept, list(sim.dir.rglob("*.BIN"))))
    # A read that stops part-way carries on from what arrived
    entry = flight_log.newest(sim.hands)[-1]
    where, said, seen = Path(sim.bench.a.data) / "partial" / "x.bin", [], []
    part = where.with_name("x.%d.part" % entry[1])
    try:
        flight_log.fetch(sim.hands, entry, where, stop=lambda: True)
    except ds.Problem as e:
        said.append(str(e))
    check("log: a read that is stopped keeps what arrived and says so (or was done within the first second)",
          (said and "are kept" in said[0] and part.exists() and not where.exists()) or (not said and where.stat().st_size == entry[1]), (said, entry))
    flight_log.fetch(sim.hands, entry, where)
    whole = where.read_bytes()
    half = len(whole) // 2 // 90 * 90
    part.write_bytes(whole[:half])
    where.unlink()
    flight_log.fetch(sim.hands, entry, where, lambda done, size, rate=None, left=None, resumed=0: seen.append((done, resumed, rate, left)))
    check("log: the next read carries on from there and the file is whole, byte for byte", where.read_bytes() == whole and not part.exists()
          and any(f.read_bytes() == whole for f in sim.dir.rglob("*.BIN")) and seen and seen[0][1] == half and seen[0][0] >= half, (half, seen[:2]))
    check("log: progress comes with a speed and the time left", any(r and l is not None for _, _, r, l in seen), seen[:3])
    check("log: a drone that hasn't flown is told so, and nothing is made up", "has a flight in it" in str(sim.card.get("trouble")) and not sim.card.get("log"), sim.card)


def page_says():
    """What the page is told about ports and about what the helper is doing. No drone needed."""
    fleet.TRAIL.clear()
    fleet.HIDDEN.append("s3cret-key")
    fleet.trail("fence: 30 m round 51.123456, -0.654321 with key s3cret-key")
    fleet.trail("Reading its settings: 400 of 1286")
    fleet.trail("Reading its settings: 400 of 1286")
    said = " | ".join(t[1] for t in fleet.TRAIL)
    check("details: positions and the key are left out of what is shown", "51.12" not in said and "0.65" not in said and "s3cret" not in said and "(position)" in said, said)
    check("details: a line that repeats is shown once, counted", len(fleet.TRAIL) == 2 and fleet.TRAIL[-1][2] == 2, list(fleet.TRAIL))
    told = tmp / "ports.json"
    remote = {"device": "COM12", "hwid": "BTHENUM\\{00001101-0000-1000-8000-00805F9B34FB}_LOCALMFG&0002\\7&2D0F&0&A0B1C2D3E4F5_C00000000", "description": "Standard Serial over Bluetooth link (COM12)"}
    incoming = dict(remote, device="COM13", hwid="BTHENUM\\{00001101-0000-1000-8000-00805F9B34FB}_LOCALMFG&0000\\8&1A2B&0&000000000000_00000004")
    usb = {"device": "COM5", "hwid": "USB VID:PID=0483:5740", "description": "USB Serial Device (COM5)"}

    def ports(listed, radio=None):
        told.write_text(fleet.json.dumps({"ports": listed, "radio": radio}))
        p = fleet.Ports(SimpleNamespace(fake_ports=str(told), data=tmp / "ports-data"))
        p.look()
        return p
    p = ports([remote, incoming, usb], "on")
    check("ports: a Bluetooth port that is there is known as one", p.about("COM12") == {"present": True, "bluetooth": True, "usb": False, "radio": None} and not p.about("COM5")["bluetooth"], p.about("COM12"))
    check("ports: the remote's outgoing port is offered, the incoming one and USB ones are not", [x["port"] for x in p.offers({"COM5"})] == ["COM12"] and not p.offers({"COM12"}), p.offers(set()))
    p = ports([usb], "off")
    check("ports: with the laptop's Bluetooth off the port has gone, and is still known as the Bluetooth one", p.about("COM12") == {"present": False, "bluetooth": True, "usb": False, "radio": "off"}, p.about("COM12"))
    p = ports([remote], "on")
    check("ports: an unplugged USB radio is known as that, and Bluetooth isn't brought into it", p.about("COM5") == {"present": False, "bluetooth": False, "usb": True, "radio": None}, p.about("COM5"))
    check("ports: network addresses are not ports", p.about("udpin:0.0.0.0:14550") is None and p.about("tcp:127.0.0.1:5760") is None)


sims = []
try:
    copied()
    page_says()
    with ThreadPoolExecutor() as pool:
        sims = list(pool.map(Sim, (5, 6, 7, 8)))
    with ThreadPoolExecutor() as pool:
        for j in [pool.submit(compass, sims[0]), pool.submit(motion_sensor, sims[1]), pool.submit(compass_not_saved, sims[2]),
                  pool.submit(failed_then_restarted, sims[3])]:
            j.result()
    with ThreadPoolExecutor() as pool:
        for j in [pool.submit(lambda: (own_settings(sims[2]), motors(sims[2]))), pool.submit(remote_right, sims[3]), pool.submit(remote_wrong, sims[0]),
                  pool.submit(lambda: (starting(sims[1]), battery_and_filter(sims[1]), tune_in_the_air(sims[1])))]:
            j.result()
    flight_log_fetch(sims[1], sims[2])
finally:
    for s in sims:
        s.p.kill()
        s.p.wait()
print("\n%s" % ("%d FAILED" % len(failed) if failed else "All passed"))
sys.exit(bool(failed))

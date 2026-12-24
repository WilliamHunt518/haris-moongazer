#!/usr/bin/env python3
"""Sets up ArduPilot copters as they are plugged in by USB: recognise, check, fix, remember (docs/real-vehicles.md).

Needs pymavlink and pyserial (pip install pymavlink pyserial). Props off and battery unplugged.

  python tools/vehicles/drone_setup.py                                  # wait for drones to be plugged in, one after another
  python tools/vehicles/drone_setup.py --check                          # the same, but never change a drone
  python tools/vehicles/drone_setup.py --undo                           # put back what the last setup of the drone changed
  python tools/vehicles/drone_setup.py --restore FILE                   # put a whole backup back, for example to return a drone
  python tools/vehicles/drone_setup.py --list                           # the drones it knows
  python tools/vehicles/drone_setup.py --connect tcp:127.0.0.1:5760     # one drone at a given address (SITL, or a COM port)

What it does with each drone:
  1. Recognises the board by its permanent ID. A new one is given a name and a number (its MAVLink system ID), so that
     two drones can never share a number.
  2. Saves every setting to a backup file.
  3. Compares the drone with the agreed settings (drone_profile.json) and shows what differs.
  4. After you type "yes", writes those settings only, and reads each one back. If one fails, it puts the others back.
  5. Lists what is left for a person to do, such as calibration.

It has no code to arm, take off or run motors, and it refuses to write while the drone is armed. It never writes calibration:
that belongs to each board, so it only warns when two boards have the same one.

Backups and the list of known drones stay on this computer, in local-data/drones (ignored by git).
"""
import argparse
import json
import math
import os
import re
import sys
import time
from datetime import datetime
from pathlib import Path

import own_sets

try:
    from pymavlink import mavutil
except ImportError:
    sys.exit("This needs pymavlink and pyserial: pip install pymavlink pyserial")

M = mavutil.mavlink
HERE = Path(__file__).resolve().parent
DATA = HERE.parent.parent / "local-data" / "drones"
COPTER_TYPES = (M.MAV_TYPE_QUADROTOR, M.MAV_TYPE_HEXAROTOR, M.MAV_TYPE_OCTOROTOR, M.MAV_TYPE_TRICOPTER, M.MAV_TYPE_COAXIAL)
SYSID = "MAV_SYSID"
RESERVED_NUMBERS = {51}          # mLRS radio modules call themselves system 51
SETTLE = 2                       # seconds to leave a USB port alone after it appears
MAX_NUMBER = 250                 # 255 is the ground station
# USB ids of flight controllers running ArduPilot. Radio modules and other serial devices are left alone.
USB_IDS = {(0x1209, 0x5740), (0x1209, 0x5741)}
USB_VENDORS = {0x2DAE, 0x3162}   # CubePilot, Holybro
# What a drone rewrites by itself when it starts (gyro zero, sensor IDs, magnetic declination, counters), so it says
# nothing about how the drone was set up
ITS_OWN = re.compile(r"INS\d?_(GYR\d?(OFFS|_ID|_CALTEMP)|ACC\d?_(ID|CALTEMP))|COMPASS_(DEC$|DEV_ID|PRIO)|STAT_|BARO\d?_(GND_PRESS|DEVID)|MIS_TOTAL$|FORMAT_VERSION$")
CALIBRATION = {"accelerometer": (re.compile(r"INS_?\d?_?ACC\d?(OFFS|SCAL)_[XYZ]$"), "OFFS"),
               "compass": (re.compile(r"COMPASS_(OFS|DIA|ODI)\d?_[XYZ]$"), "OFS")}
SENSORS = {"accelerometer": "motion sensor", "compass": "compass"}          # what we call them to people


class Problem(Exception):
    """Something to tell the person; this drone's setup stops, the program goes on."""


def same(a, b):
    return math.isclose(a, b, rel_tol=1e-6, abs_tol=1e-6)       # settings travel as 32-bit floats


def number(v):
    return "%.9g" % v


def board_id(version):
    """The board's permanent ID as text, from an AUTOPILOT_VERSION message, or None if it has none."""
    raw = bytes(version.uid2)
    if not any(raw):
        raw = version.uid.to_bytes(8, "little")
    raw = raw.rstrip(b"\0")
    if not raw:
        return None
    raw += b"\0" * (len(raw) % 2)
    return " ".join(raw[i:i + 2].hex().upper() for i in range(0, len(raw), 2))


class Book:
    """The drones this computer knows, by board ID: name, number, calibration, and what the last setup changed."""

    def __init__(self, folder=DATA):
        self.folder, self.file = Path(folder), Path(folder) / "drones.json"
        self.drones = json.loads(self.file.read_text(encoding="utf-8")) if self.file.exists() else {}

    def save(self):
        self.folder.mkdir(parents=True, exist_ok=True)
        tmp = self.file.with_suffix(".tmp")
        tmp.write_text(json.dumps(self.drones, indent=2), encoding="utf-8")
        for attempt in range(10):
            try:
                return os.replace(tmp, self.file)
            except PermissionError:             # Windows: another program is reading it this moment
                if attempt == 9:
                    raise
                time.sleep(0.1)

    def owner(self, sysid, other_than=None):
        return next((d for i, d in self.drones.items() if d["number"] == sysid and i != other_than), None)

    def free_number(self, wanted):
        free = [n for n in range(1, MAX_NUMBER + 1) if n not in RESERVED_NUMBERS and not self.owner(n)]
        return wanted if wanted in free else free[0]


class Profile:
    def __init__(self, path):
        d = json.loads(Path(path).read_text(encoding="utf-8"))
        self.name, self.firmware, self.settings = d["name"], d["firmware"], {s["param"]: s for s in d["settings"]}
        # Sets of settings for one drone only, chosen per drone (the list keeps the choice). Never part of every drone's settings
        self.extras = {x["id"]: dict(x, settings={s["param"]: s for s in x["settings"]}) for x in d.get("extras", [])}
        every = list(self.settings) + [p for x in self.extras.values() for p in x["settings"]]
        bad = [p for p in every if p == SYSID or any(rule.match(p) for rule, _ in CALIBRATION.values())]
        bad += [p for x in self.extras.values() for p in x["settings"] if p in self.settings]
        bad += [p for p in every if p in own_sets.PARAMS]               # those are worked out for each drone (own_sets.py)
        if bad:
            sys.exit("%s must not contain %s: numbers and calibration belong to each drone, and a setting goes in the main "
                     "list or in an extra set, not both" % (path, ", ".join(bad)))
        home, top = (self.settings.get(p, {}).get("value") for p in ("RTL_ALT_M", "FENCE_ALT_MAX"))
        if home is not None and top is not None and home > top - 2:
            sys.exit("%s: the return-home height (%g m) must be at least 2 m below the geofence height (%g m), or going home "
                     "would cross the geofence" % (path, home, top))

    def about(self, param):
        found = next((x[param] for x in [self.settings] + [e["settings"] for e in self.extras.values()] if param in x), None)
        if found is None and param in own_sets.LABELS:
            what, unit = own_sets.LABELS[param]
            return dict({"what": what, "meansFor": own_sets.MEANS.get(param, {})}, **({"unit": unit} if unit else {}))
        return found or {}

    def values(self, drone=None):
        """The settings agreed for this drone: everyone's, plus the extra sets chosen for it. For a drone on the list, its number too."""
        v = {p: s["value"] for p, s in self.settings.items()}
        for name, old in ((drone or {}).get("putBack") or {}).items():
            v.update(old)                   # a set that was taken off this drone: what the drone had before it
        for name in (drone or {}).get("extras") or []:
            v.update({p: s["value"] for p, s in self.extras.get(name, {"settings": {}})["settings"].items()})
        # The sets worked out for this drone alone: starting values for tuning, battery, noise filter
        v.update(own_sets.values(drone))
        if drone and "number" in drone:
            v[SYSID] = drone["number"]
        return v

    def label(self, param):
        return self.about(param).get("what") or ("Its number (system ID)" if param == SYSID else param)

    def show(self, param, value):
        s = self.about(param)
        if "means" in s and same(value, s["value"]):
            return "%s (%s)" % (s["means"], number(value))
        if int(value) in s.get("meansFor", {}) and value == int(value):
            return "%s (%s)" % (s["meansFor"][int(value)], number(value))
        if param.startswith("FLTMODE") and value in mavutil.mode_mapping_acm:
            return "%s (%s)" % (mavutil.mode_mapping_acm[value], number(value))
        if param == "FENCE_TYPE":
            shapes = [w for bit, w in enumerate(("height limit", "circle", "drawn shapes", "minimum height")) if int(value) >> bit & 1]
            return "%s (%s)" % (", ".join(shapes) or "none", number(value))
        if param.endswith("_ENABLE") and value == 0:
            return "off (0)"
        return "%.7g" % value + (" " + s["unit"] if "unit" in s else "")       # for reading: without the noise of a 32-bit float


class NoPort(Problem):
    """The port can't be opened, went away, or nothing answers on it. Common for some seconds after plugging in: the board's
    bootloader has the port first, then ArduPilot starts and the port comes back, sometimes under another name."""


class Board:
    """One drone on one cable."""

    # Told what is being done on the cable, step by step (fleet.py shows it on the Drones page). busy: it is still going on
    note = staticmethod(lambda text, busy=False: None)

    def __init__(self, address, baud=115200):
        self.note("Opening %s at %d baud" % (address, baud), True)
        try:
            self.m = mavutil.mavlink_connection(address, baud=baud, source_system=255, source_component=190)
        except OSError as e:                        # pyserial's own error is an OSError
            self.note("Can't open %s: %s" % (address, e))
            raise NoPort("Can't open %s (%s). Is Mission Planner, QGroundControl or the HARIS adapter using it?" % (address, e))
        self.sysid = self.armed = None
        self.beat = 0.0
        self.params, self.texts = {}, []
        self.also = lambda kind, message: None      # hears every message too (calibrate.py)

    def close(self):
        self.m.close()
        self.note("Closed the port")

    def listen(self, seconds, until=lambda: False):
        """Takes in messages until something is true. Returns whether it became true."""
        end = time.time() + seconds
        while not until():
            left = end - time.time()
            if left <= 0:
                return False
            try:
                x = self.m.recv_match(blocking=True, timeout=min(left, 0.2))
            except OSError:
                raise NoPort("The drone was unplugged, or it restarted.")
            if x is None or x.get_srcComponent() != M.MAV_COMP_ID_AUTOPILOT1:
                continue
            t = x.get_type()
            if t == "HEARTBEAT":
                if x.autopilot != M.MAV_AUTOPILOT_ARDUPILOTMEGA:
                    raise Problem("This isn't an ArduPilot drone, so I've left it alone.")
                if x.type not in COPTER_TYPES:
                    raise Problem("This isn't a copter (or its frame isn't set), so I've left it alone.")
                self.sysid, self.beat = x.get_srcSystem(), time.time()      # follows the drone if its number changes
                self.armed = bool(x.base_mode & M.MAV_MODE_FLAG_SAFETY_ARMED)
            elif t == "PARAM_VALUE":
                self.params[x.param_id] = x.param_value
                self.count = x.param_count
                if x.param_index != 65535:
                    self.got.add(x.param_index)
                self.fresh.add(x.param_id)
            elif t == "AUTOPILOT_VERSION":
                self.version = x
            elif t == "STATUSTEXT":
                self.texts.append(x.text)
            self.also(t, x)
        return True

    def meet(self):
        self.count, self.got, self.fresh, self.version = None, set(), set(), None
        self.note("Waiting for the flight controller to answer", True)
        if not self.listen(12, lambda: self.sysid is not None):
            self.note("No heartbeat from a flight controller in 12 seconds")
            raise NoPort("No answer from the flight controller.")
        for _ in range(5):
            self.command(M.MAV_CMD_REQUEST_MESSAGE, M.MAVLINK_MSG_ID_AUTOPILOT_VERSION)
            if self.listen(1.5, lambda: self.version is not None):
                break
        self.id = board_id(self.version) if self.version else None
        if not self.id:
            raise Problem("The drone didn't give its board ID, so I can't tell which one it is. I've left it alone.")
        v = self.version.flight_sw_version
        self.firmware = "ArduCopter %d.%d.%d" % (v >> 24 & 255, v >> 16 & 255, v >> 8 & 255)
        self.note("It answered: %s, board %s, calls itself number %d, %s" % (self.firmware, self.id, self.sysid, "ARMED" if self.armed else "disarmed"))

    def command(self, cmd, *params):
        self.m.mav.command_long_send(self.sysid, 1, cmd, 0, *(list(params) + [0] * (7 - len(params))))

    def read_all(self):
        """Every setting, or a Problem: an incomplete list must never pass for a backup."""
        self.params, self.count, self.got = {}, None, set()
        self.m.mav.param_request_list_send(self.sysid, 1)
        self.note("Asking the drone for all its settings", True)
        quiet = 0
        while quiet < 8:
            before = len(self.got)
            self.listen(1.5, lambda: self.count and len(self.got) >= self.count)
            if self.count and len(self.got) >= self.count:
                self.note("All %d settings read" % self.count)
                return dict(self.params)
            if len(self.got) > before:
                self.note("Reading its settings: %d of %d" % (len(self.got), self.count), True)
                quiet = 0
                continue
            quiet += 1
            self.note("Some settings didn't arrive; asking again for the %s missing" % (self.count - len(self.got) if self.count else "ones"))
            if self.count is None:
                self.m.mav.param_request_list_send(self.sysid, 1)
            else:
                for i in [i for i in range(self.count) if i not in self.got][:50]:
                    self.m.mav.param_request_read_send(self.sysid, 1, b"", i)
        raise Problem("Only %d of %s settings arrived. Nothing was changed; unplug it and try again." % (len(self.got), self.count or "?"))

    def write(self, param, value, kind=M.MAV_PARAM_TYPE_REAL32):
        """Sets one setting and reads it back from the drone. True if it took."""
        for _ in range(4):
            if not self.listen(3, lambda: time.time() - self.beat < 1.5):
                raise Problem("The drone stopped answering.")
            if self.armed:
                raise Problem("The drone is ARMED. I don't change settings on an armed drone.")
            self.m.mav.param_set_send(self.sysid, 1, param.encode(), value, kind)
            self.listen(0.2)
            self.fresh.discard(param)
            self.m.mav.param_request_read_send(self.sysid, 1, param.encode(), -1)
            if self.listen(1, lambda: param in self.fresh) and same(self.params[param], value):
                self.note("Wrote %s = %g and read it back" % (param, value), True)
                return True
            self.note("%s = %g didn't take; trying again" % (param, value))
            if param == SYSID:
                self.listen(1.5)                    # hear its new number before asking again
        return False

    def restart(self):
        """Asks the flight controller to restart, as unplugging it would. True if it agreed. Never while armed."""
        if self.armed:
            raise Problem("The drone is ARMED. I don't restart an armed drone.")
        answers, before = [], self.also
        self.also = lambda t, x: answers.append(x.result) if t == "COMMAND_ACK" and x.command == M.MAV_CMD_PREFLIGHT_REBOOT_SHUTDOWN else None
        try:
            self.command(M.MAV_CMD_PREFLIGHT_REBOOT_SHUTDOWN, 1)
            self.listen(2, lambda: answers)
        except (Problem, OSError):
            pass                                # its port goes away as it restarts
        finally:
            self.also = before
        self.note("Asked the drone to restart: %s" % ("it agreed" if answers[:1] == [M.MAV_RESULT_ACCEPTED] else "no answer, or it refused"))
        return answers[:1] == [M.MAV_RESULT_ACCEPTED]

    def spin(self, seq, percent, seconds=2.0, stop=lambda: False):
        """ArduPilot's motor test: one motor (seq 1 to 4, in its test order), at this percent, for this long. It then stops by itself.
        Only ever with the props off, and never on an armed drone. A Problem if the drone refuses."""
        self.note("Motor test: motor %d in the test order, at %g%% for %g seconds" % (seq, percent, seconds))
        if self.armed:
            raise Problem("The drone is ARMED. I don't test motors on an armed drone.")
        answers, before, self.texts = [], self.also, []
        self.also = lambda t, x: answers.append(x.result) if t == "COMMAND_ACK" and x.command == M.MAV_CMD_DO_MOTOR_TEST else None
        try:
            self.command(M.MAV_CMD_DO_MOTOR_TEST, seq, M.MOTOR_TEST_THROTTLE_PERCENT, percent, seconds, 1, M.MOTOR_TEST_ORDER_DEFAULT)
            self.listen(2, lambda: answers)
            if answers[:1] != [M.MAV_RESULT_ACCEPTED]:
                why = [t for t in self.texts if "Motor Test" in t]
                raise Problem("The drone refused the motor test%s. Nothing turned." % (" (%s)" % why[-1] if why else ""))
            end, stopped = time.time() + seconds, False
            while time.time() < end and not stopped:
                self.listen(0.1)
                if stop():
                    # Zero power and no time left: the test ends at the drone's next step
                    self.command(M.MAV_CMD_DO_MOTOR_TEST, seq, M.MOTOR_TEST_THROTTLE_PERCENT, 0, 0, 1, M.MOTOR_TEST_ORDER_DEFAULT)
                    stopped = True
            if not self.listen(4, lambda: not self.armed):
                raise Problem("The motor test didn't end when it should have. Unplug the battery.")
            return not stopped
        finally:
            self.also = before

    def own_checks(self):
        """What the drone's own pre-arm checks complain about now. This runs the checks; it doesn't arm."""
        self.texts = []
        self.command(M.MAV_CMD_RUN_PREARM_CHECKS)
        self.listen(3)
        return sorted({t.split(":", 1)[1].strip() for t in self.texts if t.lower().startswith("prearm:")})


# Quad frames with an arm at each corner, by FRAME_TYPE: where motors 1 to 4 sit, and whether each turns clockwise seen from
# above. From ArduPilot's AP_MotorsMatrix.cpp (X, BF_X and BF_X_REV); 12 and 18 number the motors as Betaflight does.
QUADS = {1: [["front right", False], ["rear left", False], ["front left", True], ["rear right", True]],
         12: [["rear right", True], ["front right", False], ["rear left", False], ["front left", True]],
         18: [["rear right", False], ["front right", True], ["rear left", True], ["front left", False]]}


# The corners in ArduPilot's motor test order for these frames, A to D: clockwise from the front right
TEST_ORDER = ["front right", "rear right", "rear left", "front left"]
MOTOR_SETTINGS = ["FRAME_CLASS", "FRAME_TYPE", "SERVO1_FUNCTION", "SERVO2_FUNCTION", "SERVO3_FUNCTION", "SERVO4_FUNCTION"]


def turning(cw):
    return "clockwise" if cw else "anticlockwise"


def motor_layout(params):
    """What the drone's settings say: {corner: (output that drives it, clockwise?)}. None if it isn't a quad that I know."""
    quad = QUADS.get(params.get("FRAME_TYPE")) if params.get("FRAME_CLASS") == 1 else None
    outputs = {int(params.get("SERVO%d_FUNCTION" % o, 0)) - 32: o for o in (1, 2, 3, 4)}         # motor number: output
    if not quad or sorted(outputs) != [1, 2, 3, 4]:
        return None
    return {corner: (outputs[m + 1], cw) for m, (corner, cw) in enumerate(quad)}


def motor_outputs(params):
    """The same, by output: {output: [corner, clockwise?]}. None if it isn't a quad that I know."""
    layout = motor_layout(params)
    return {o: [corner, cw] for corner, (o, cw) in layout.items()} if layout else None


def motor_verdict(params, answers, others=()):
    """After the four test steps. answers[k] is what the person saw when step k ran: {"corner": ..., "cw": ...}, or None for nothing.
    others are settings this page could write instead: (kind, id, name, the drone's settings with them written), where kind is
    "putBack" for a set that was written to this drone and can be taken off, or "extra" for a set that could be chosen.
    Returns (all as the settings expect, what to tell the person, the (kind, id) of the other settings that fit or None)."""
    layout = motor_layout(params)
    still = [LETTERS[k] for k, a in enumerate(answers) if not a]
    if still:
        return False, "Motor%s %s never turned. Is the battery in, and is that motor's plug in? Then do the check again." % (
            "" if len(still) == 1 else "s", " and ".join(still)), None
    if len({a["corner"] for a in answers}) < 4:
        return False, "Two of your answers name the same corner, so I can't tell what is where. Do the check again.", None
    wrong_place = [k for k, a in enumerate(answers) if a["corner"] != TEST_ORDER[k]]
    wrong_way = [a["corner"] for k, a in enumerate(answers) if bool(a["cw"]) != layout[TEST_ORDER[k]][1]]
    if not wrong_place and not wrong_way:
        return True, "All four motors are at the corners the drone expects and turn the way it expects. Nothing to change.", None
    # What is really there: which output drives which corner, and which way that motor turns
    real = {layout[TEST_ORDER[k]][0]: [a["corner"], bool(a["cw"])] for k, a in enumerate(answers)}
    for kind, name, title, with_them in others:
        if motor_outputs(with_them) != real:
            continue
        if kind == "putBack":
            return False, ("Not passed, but nothing is wrong with the motors or the wiring. They match the settings this drone had "
                           "before \"%s\" was written to it, so that set doesn't suit this drone. What to do: I've unticked it, and the "
                           "card now shows the old values going back. Look at them, tick the box and press Write. Then do this check "
                           "again. Don't fly it before that." % title), (kind, name)
        return False, ("Not passed. Nothing needs rewiring, but the drone's settings don't match its motors. What you saw fits the set "
                       "\"%s\". What to do: first be sure of the directions, because reading every motor the wrong way round gives "
                       "this same result. Stick a bit of tape on one motor and turn it again. If it holds, look at the changes that "
                       "the card now shows (I've ticked that set under \"Settings for this drone only\"), tick the box and press "
                       "Write, then do this check again. If it doesn't, untick the set. Don't fly it before the check passes." % title), (kind, name)
    fits = [f for f, quad in QUADS.items() if all(quad[o - 1] == real[o] for o in (1, 2, 3, 4))]
    if fits:
        return False, ("Not passed. Nothing needs rewiring: what you saw is a motor layout the flight controller knows, but not the "
                       "one this drone is set to, so a setting is wrong. This page has no ready-made set for it. What to do: don't "
                       "fly it. Do the check once more, with a bit of tape on a motor to be sure of the directions. If it comes out "
                       "the same, pass this on to whoever looks after the drone's settings: it needs FRAME_TYPE %d, with outputs 1 "
                       "to 4 driving motors 1 to 4." % fits[0]), None
    if not wrong_place:
        return False, ("Not passed. The motors are at the right corners, but the %s motor%s the wrong way. No setting on this page "
                       "fixes that. What to do: reverse %s in the speed controller's settings, or swap two of that motor's three "
                       "wires, then do this check again. Don't fly it before the check passes."
                       % (" and ".join(wrong_way), " turns" if len(wrong_way) == 1 else "s turn", "it" if len(wrong_way) == 1 else "them")), None
    return False, ("Not passed. The motors aren't at the corners the drone expects, and no layout I know fits what you saw. What to "
                   "do: do the check again, taking care over which corner turns. If it comes out the same, the outputs need "
                   "remapping by whoever looks after the drone's settings. Don't fly it."), None


LETTERS = "ABCD"


def frame(params):
    """What the Drones page needs to draw which way is the front and how the props turn."""
    kind, layout = params.get("FRAME_CLASS"), params.get("FRAME_TYPE")
    return {"motors": QUADS.get(layout) if kind == 1 else None, "turned": bool(params.get("AHRS_ORIENTATION"))}


def calibration(params):
    """{"accelerometer": {...}, "compass": {...}}; a sensor whose offsets are all zero is left out: never calibrated."""
    out = {}
    for what, (rule, offsets) in CALIBRATION.items():
        values = {p: v for p, v in params.items() if rule.match(p)}
        if any(v for p, v in values.items() if offsets in p):
            out[what] = values
    return out


def same_calibration(a, b):
    return a.keys() == b.keys() and all(same(a[p], b[p]) for p in a)


def is_calibration(p):
    return p.startswith("AHRS_TRIM") or any(rule.match(p) for rule, _ in CALIBRATION.values())


def ask(question, default=None):
    try:
        answer = input(question + (" [%s] " % default if default is not None else " ")).strip()
    except EOFError:
        return "" if default is None else str(default)
    return answer or ("" if default is None else str(default))


def backup(folder, board, name, params):
    stamp = datetime.now()
    f = Path(folder) / "backups" / ("%s %s.param" % (re.sub(r"[^\w -]", "_", name), stamp.strftime("%Y-%m-%d %H%M%S")))
    f.parent.mkdir(parents=True, exist_ok=True)
    f.write_text("# %s, board %s, %s, %s\n" % (name, board.id, board.firmware, stamp.isoformat(" ", "seconds"))
                 + "".join("%s,%s\n" % (p, number(params[p])) for p in sorted(params)), encoding="utf-8")
    return f


def read_backup(path):
    """(board ID or None, {setting: value}) from a backup: ours, Mission Planner's or QGroundControl's .param/.params files."""
    owner, values = None, {}
    for line in Path(path).read_text(encoding="utf-8-sig", errors="replace").splitlines():
        if line.startswith("#"):
            found = re.search(r"board ((?:[0-9A-F]{4} ?)+)", line)
            owner = found.group(1).strip() if found and not owner else owner
            continue
        w = re.split(r"[,\s]+", line.strip())
        if len(w) == 5 and w[0].isdigit() and w[1].isdigit():       # QGroundControl: system, component, name, value, type
            w = w[2:4]
        try:
            if len(w) >= 2 and re.fullmatch(r"[A-Z][A-Z0-9_]{0,15}", w[0]):
                values[w[0]] = float(w[1])
        except ValueError:
            pass
    if len(values) < 100:
        raise Problem("%s doesn't look like a full backup (%d settings)." % (Path(path).name, len(values)))
    return owner, values


def changes(params, wanted, profile, firmware):
    """The part of wanted that the drone doesn't have yet. A Problem if its firmware lacks one of the settings."""
    missing = [p for p in wanted if p not in params]
    if missing:
        raise Problem("This firmware (%s) has no %s, so the agreed settings (made for %s) don't fit it. Nothing was changed."
                      % (firmware, ", ".join(missing), profile.firmware))
    return {p: v for p, v in wanted.items() if not same(params[p], v)}


def restore_changes(params, saved):
    """What differs from a backup, without calibration (a newer one must not be lost) or what the drone sets by itself."""
    return {p: v for p, v in saved.items() if p in params and not same(params[p], v) and not ITS_OWN.match(p) and not is_calibration(p)}


def hidden(param, params):
    """Whether the drone isn't showing a setting because the switch of its group is off (INS_HNTCH_FREQ while INS_HNTCH_ENABLE
    is 0, say). Such a setting has no effect, and can be neither read nor written until the switch is on."""
    switch = param.rsplit("_", 1)[0] + "_ENABLE"
    return param not in params and param != switch and params.get(switch) == 0


def write_all(board, wanted, before, profile):
    """Writes the settings, the drone's number last because it changes who we are talking to. All of them, or none."""
    done = []
    # A switch that goes off is written after the settings it hides, the drone's number last of all
    order = sorted(wanted, key=lambda p: (p == SYSID, p.endswith("_ENABLE") and wanted[p] == 0))
    for p in order:
        if not board.write(p, wanted[p]):
            stuck = [q for q in reversed(done + [p]) if not board.write(q, before[q])]
            raise Problem("The drone didn't accept \"%s\" (%s). %s" % (profile.label(p), p,
                          "I put the other settings back as they were." if not stuck else
                          "I couldn't put these back: %s. Use the backup before flying." % ", ".join(stuck)))
        done.append(p)
    after = board.read_all()
    wrong = [p for p in wanted if not hidden(p, after) and (p not in after or not same(after[p], wanted[p]))]
    if wrong:
        raise Problem("These did not stay as written: %s. Don't fly it; plug it in again to retry." % ", ".join(wrong))
    return after


def restore_all(board, saved, params):
    """Puts a backup back. Settings that only appear once others are set take another round. Returns (settings now, what stayed different)."""
    for _ in range(3):
        todo = restore_changes(params, saved)
        if not todo:
            break
        for p in sorted(todo, key=lambda p: p == SYSID):
            board.write(p, todo[p])
        params = board.read_all()
    return params, sorted(restore_changes(params, saved))


def remember(book, board, drone, params, **more):
    book.drones[board.id] = dict(drone, firmware=board.firmware, calibration=calibration(params),
                                 seen=datetime.now().isoformat(" ", "seconds"), **more)
    mark_uncalibrated(book)


def mark_uncalibrated(book):
    """Notes on every drone which sensors need calibrating: a new drone or backup can show that another's was copied."""
    everyone = calibrations(book)
    for i, d in book.drones.items():
        d["calibrate"] = sorted(to_calibrate(i, d.get("calibration", {}), everyone))
    book.save()


def needs(drone):
    """What people call the sensors to calibrate before HARIS may fly this drone. All of them if that was never worked out."""
    return [SENSORS[x] for x in drone.get("calibrate", sorted(SENSORS))]


def calibrations(book):
    """[(board ID, name, calibration)] of every drone, now and in backups: one that was recalibrated since still shows who had a copy."""
    out = [(i, d["name"], d.get("calibration", {})) for i, d in book.drones.items()]
    for f in sorted((book.folder / "backups").glob("*.param*")):
        try:
            owner, values = read_backup(f)
        except (Problem, OSError):
            continue
        if owner:
            out.append((owner, book.drones.get(owner, {}).get("name", "another drone"), calibration(values)))
    return out


def to_calibrate(board_id, cal, everyone):
    """{sensor: names of the drones that had the same calibration, or [] if it has none}. Empty if its calibration is its own."""
    out = {}
    for what in CALIBRATION:
        twins = sorted({name for i, name, theirs in everyone if i != board_id and what in cal and same_calibration(cal[what], theirs.get(what, {}))})
        if twins or what not in cal:
            out[what] = twins
    return out


def left_to_do(board, book, params, mode_switch_changed):
    todo = []
    for what, twins in to_calibrate(board.id, calibration(params), calibrations(book)).items():
        where = "outdoors, away from metal" if what == "compass" else "six still positions"
        if not twins:
            todo.append("Calibrate the %s (%s). This drone doesn't have one." % (SENSORS[what], where))
        else:
            todo.append("Calibrate the %s (%s). Its calibration is the same as %s had, so one was copied from the other. "
                        "Don't fly until that's sorted." % (SENSORS[what], where, " and ".join(twins)))
    if "RTL_ALT_M" in params:
        todo.append("Check that %s m clears every tree, roof and cable: it climbs that high to fly itself home." % number(params["RTL_ALT_M"]))
    if params.get("BATT_FS_LOW_ACT") and not params.get("BATT_LOW_VOLT") and not params.get("BATT_LOW_MAH"):
        todo.append("Set the voltage that counts as a low battery (BATT_LOW_VOLT). Without it, the drone never acts on one.")
    if mode_switch_changed:
        todo.append("With the props off, move the mode switch and check each position gives the mode you expect.")
    if params.get("FS_GCS_ENABLE") == 0:
        todo.append("Decide what it does if it loses the laptop. That failsafe is off.")
    elif params.get("FS_GCS_ENABLE") == 7:
        todo.append("If it loses the laptop while HARIS is flying it, it stops and hovers in Brake mode, where the sticks do nothing. "
                    "To take over, move the mode switch to another position and leave it there for about half a second: a quicker flick is "
                    "ignored. If it is already in Loiter, go to the middle, wait half a second, then go back.")
    return todo


def report(board, book, params, mode_switch_changed=False):
    print("\nLeft for you to do:")
    for t in left_to_do(board, book, params, mode_switch_changed):
        print("  -", t)
    complaints = board.own_checks()
    if complaints:
        print("\nThe drone's own checks say (battery, GPS and radio ones are normal on a USB cable indoors):")
        for c in complaints:
            print("  -", c)


def identify(board, book, a):
    """The drone's entry in the book, or a new one that isn't in the book yet."""
    known = book.drones.get(board.id)
    if known:
        print("This is %s (number %d)." % (known["name"], known["number"]))
        return dict(known)
    print("This is a new drone.")
    clash = book.owner(board.sysid)
    if clash:
        print("It calls itself number %d, which is %s's number." % (board.sysid, clash["name"]))
    if a.check or a.undo or a.restore:
        return {"name": "Unknown drone", "number": board.sysid}
    while True:
        typed = ask("What number is on its label?", book.free_number(board.sysid))
        n = int(typed) if typed.isdigit() else 0
        if not 1 <= n <= MAX_NUMBER or n in RESERVED_NUMBERS:
            print("Please type a number from 1 to %d (not %s)." % (MAX_NUMBER, ", ".join(map(str, RESERVED_NUMBERS))))
        elif book.owner(n):
            print("%s already has number %d." % (book.owner(n)["name"], n))
        else:
            break
    return {"name": ask("What should it be called?", "Drone %d" % n), "number": n}


def agreed_for(drone, profile):
    return profile.values(drone)


def put_back(board, book, drone, params, path, profile):
    owner, saved = read_backup(path)
    if owner and owner != board.id:
        raise Problem("That backup is from another drone (board %s). Nothing was changed." % owner)
    if not owner:
        print("This file doesn't say which drone it came from. Make sure it is this one.")
    wanted = restore_changes(params, saved)
    if not wanted:
        print("\nThe drone already matches that backup (calibration aside).")
        return
    print("\n%d to put back:" % len(wanted))
    for p, v in wanted.items():
        print("  %-42s %s -> %s" % (profile.label(p), profile.show(p, params[p]), profile.show(p, v)))
    print("Calibration is left as it is now. The old settings may have fewer safety checks and no geofence.")
    if ask("\nProps off? Type yes to put these back on %s:" % drone["name"]).lower() != "yes":
        print("Nothing was changed.")
        return
    forget(book, board)
    _, stuck = restore_all(board, saved, params)
    print("\nDone." if not stuck else "\nDone, except for: %s" % ", ".join(stuck))
    print("This drone is no longer on the list of set-up drones. Unplug it to restart it.")


def forget(book, board):
    if book.drones.pop(board.id, None):
        book.save()


def set_up(address, a, profile):
    book = Book(a.data)
    board = Board(address, a.baud)
    try:
        print("Connected. Reading the drone...")
        board.meet()
        print("Board %s, %s." % (board.id, board.firmware))
        if board.armed:
            raise Problem("The drone is ARMED. Disarm it, take the props off, and plug it in again.")
        drone = identify(board, book, a)
        params = board.read_all()
        print("Saved all %d settings to %s" % (len(params), backup(a.data, board, drone["name"], params)))

        if a.restore:
            return put_back(board, book, drone, params, a.restore, profile)
        if a.undo:
            wanted = drone.get("undo") or {}
            if not wanted:
                raise Problem("There is nothing to undo on this drone.")
        else:
            wanted = agreed_for(drone, profile)
        wanted = changes(params, wanted, profile, board.firmware)
        if not wanted:
            print("\nAll the agreed settings are already right. Nothing to change." if not a.undo else "\nAlready undone.")
            if not a.check and not a.undo:
                remember(book, board, drone, params)
            return report(board, book, params)

        print("\n%d setting%s to change:" % (len(wanted), "" if len(wanted) == 1 else "s"))
        for p, v in wanted.items():
            print("  %-42s %s -> %s   (%s)" % (profile.label(p), profile.show(p, params[p]), profile.show(p, v), p))
        if a.check:
            print("\nOnly checking, so nothing was changed.")
            return report(board, book, dict(params, **wanted))
        if ask("\nProps off? Type yes to write %s to %s:" % ("this" if len(wanted) == 1 else "these", drone["name"])).lower() != "yes":
            print("Nothing was changed.")
            return
        # Remembered before the first write, so a cable pulled half way can still be undone
        remember(book, board, drone, params, undo={p: params[p] for p in wanted})
        after = write_all(board, wanted, params, profile)
        print("\nDone. All %d were written and read back." % len(wanted))
        remember(book, board, drone, after, undo={} if a.undo else {p: params[p] for p in wanted})
        report(board, book, after, any(p.startswith("FLTMODE") for p in wanted))
        print("\nNow unplug it and plug it in again: some settings only start then, and I'll check that they all stayed.")
    finally:
        board.close()


def flight_controllers():
    """{key: port} of the flight controllers plugged in now, and the other serial ports. A board can offer two ports."""
    from serial.tools import list_ports
    boards, others = {}, set()
    for p in list_ports.comports():
        text = " ".join(filter(None, (p.description, p.manufacturer, p.product))).lower()
        if (p.vid, p.pid) in USB_IDS or p.vid in USB_VENDORS or "ardupilot" in text:
            boards.setdefault(p.serial_number or p.device, []).append(("slcan" in text, p.device))
        else:
            others.add(p.device)
    return {k: min(v)[1] for k, v in boards.items()}, others


def watch(a, profile):
    print("Waiting for a drone. Props off, battery unplugged, then plug its flight controller in by USB. Ctrl+C to stop.")
    done, others = {}, None
    while True:
        now, ports = flight_controllers()
        for p in sorted(ports - (ports if others is None else others)):
            print("%s appeared, but it doesn't look like a flight controller (a radio, perhaps), so I've left it alone." % p)
            print("If it is the drone, run this with --connect %s" % p)
        others = ports
        for k in [k for k in done if k not in now]:
            del done[k]
            print("\nUnplugged. Ready for the next one.")
        for k, port in now.items():
            if done.get(k) != port:                 # new, or back on another port after its bootloader
                done[k] = port
                print("\n--- Flight controller on %s ---" % port)
                time.sleep(SETTLE)
                attempt(port, a, profile)
        time.sleep(1)


def attempt(address, a, profile):
    try:
        set_up(address, a, profile)
        return True
    except (Problem, OSError) as e:
        print("\nSTOPPED:", e)
        return False


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--connect", help="set up one drone at this serial port or pymavlink address, then stop")
    ap.add_argument("--baud", type=int, default=115200)
    ap.add_argument("--profile", default=HERE / "drone_profile.json", help="the agreed settings")
    ap.add_argument("--data", default=DATA, help="where backups and the list of drones are kept")
    what = ap.add_mutually_exclusive_group()
    what.add_argument("--check", action="store_true", help="compare and back up only; never change a drone")
    what.add_argument("--undo", action="store_true", help="put back what the last setup of the drone changed")
    what.add_argument("--restore", metavar="FILE", help="put back every setting (except calibration) from a backup of the drone")
    what.add_argument("--list", action="store_true", help="show the known drones")
    a = ap.parse_args()
    if a.list:
        for i, d in Book(a.data).drones.items():
            print("%3d  %-20s board %s, %s, last seen %s" % (d["number"], d["name"], i, d["firmware"], d["seen"]))
        return
    profile = Profile(a.profile)
    try:
        if a.connect:
            sys.exit(0 if attempt(a.connect, a, profile) else 1)
        watch(a, profile)
    except KeyboardInterrupt:
        print()


if __name__ == "__main__":
    main()

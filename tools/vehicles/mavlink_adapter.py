#!/usr/bin/env python3
"""Connects one ArduPilot or PX4 copter to the HARIS vehicle gateway (docs/real-vehicles.md) over MAVLink.

Needs pymavlink (pip install pymavlink). One adapter per drone.

  python tools/vehicles/mavlink_adapter.py --connect COM5                  # mLRS or another telemetry radio
  python tools/vehicles/mavlink_adapter.py --connect tcp:127.0.0.1:5760    # ArduPilot SITL
  python tools/vehicles/mavlink_adapter.py --connect udpin:0.0.0.0:14540   # PX4 SITL (instance 0; 14541 for instance 1, ...)
  python tools/vehicles/mavlink_adapter.py --connect COM5 --steps          # no HARIS: small moves typed by hand
  python tools/vehicles/mavlink_adapter.py --connect COM5 --watch          # only listen, never control

Who flies:
  * The pilot arms, takes off, lands and disarms. This program has no code for any of those.
  * HARIS has control only while the drone is in GUIDED mode, armed and in the air. Type "go" to hand over from LOITER
    (or give GUIDED a position on the mode switch). Nothing else puts the drone in GUIDED.
  * Any other flight mode means the pilot is flying. Moving the mode switch takes control back at once, the current
    target is forgotten, and HARIS gets control again only by another hand-over.
  * PX4 works the same way with its own modes: hand over from HOLD or POSITION, HARIS flies in OFFBOARD (targets are
    streamed at 5 Hz, as PX4 requires, and paced to the scenario's speed), and any other mode is the pilot's. If this
    program stops, PX4's own offboard-loss failsafe (COM_OBL_RC_ACT) takes over within a second.
  * Every target is checked here as well as in HARIS: geofence and no-fly areas (the whole straight line, not just its end),
    height and speed.
  * HARIS silent for linkLossSeconds: hold, or return home, as the scenario says.
  * The GPS lost or jumping for a second while HARIS flies: it stops the drone, says so, and doesn't carry on by itself.
  * The drone silent: telemetry to HARIS stops, so HARIS shows the link as stale, then lost. What the drone does about a lost
    radio is up to its own failsafe: set FS_GCS_ENABLE on the drone.

Type while it runs:  go | hold | status | quit       and with --steps:  up N | down N | forward N | back N | left N | right N
"""
import argparse
import collections
import json
import math
import queue
import sys
import threading
import time
import urllib.error
import urllib.request

try:
    from pymavlink import mavutil
except ImportError:
    sys.exit("This needs pymavlink: pip install pymavlink")

from drone_setup import DATA, Book, board_id, needs

try:
    from serial import SerialException as PortGone      # a serial port that went away, or a write that timed out
except ImportError:                                     # no pyserial: only network links can be used anyway
    class PortGone(OSError):
        pass

M = mavutil.mavlink
METRES_PER_DEGREE = 111320.0
COPTER_MODES = {v: k for k, v in mavutil.mode_mapping_acm.items()}
COPTER_MODES = mavutil.mode_mapping_acm if 4 in mavutil.mode_mapping_acm else COPTER_MODES   # number -> name
GUIDED, RTL = 4, 6
ARDUPILOT, PX4 = M.MAV_AUTOPILOT_ARDUPILOTMEGA, M.MAV_AUTOPILOT_PX4


def px4_mode(main, sub=0):
    """PX4 packs its main mode and sub mode into bytes 2 and 3 of the heartbeat's custom_mode."""
    return (main << 16) | (sub << 24)


class Autopilot:
    """The parts that differ between autopilots: mode numbers and how often a target must be repeated."""

    def __init__(self, name, names, haris, haris_name, still, still_name, rtl, set_mode, repeat_s, paced):
        self.name, self.names, self.haris, self.haris_name = name, names, haris, haris_name
        self.still, self.still_name, self.rtl, self.set_mode = still, still_name, rtl, set_mode
        self.repeat_s, self.paced = repeat_s, paced


AUTOPILOTS = {
    # ArduPilot: GUIDED takes a target and holds it, so repeating it once a second is only insurance
    ARDUPILOT: Autopilot("ArduPilot", COPTER_MODES, GUIDED, "GUIDED", (5,), "LOITER", RTL, (GUIDED,), 1.0, False),
    # PX4: OFFBOARD drops out (failsafe) unless targets keep coming at more than 2 Hz, and flies to a target as fast as
    # it is allowed to, so targets are a short way ahead of the drone instead (see Drone.send_leg)
    PX4: Autopilot("PX4", {px4_mode(1): "MANUAL", px4_mode(2): "ALTITUDE", px4_mode(3): "POSITION", px4_mode(4, 2): "TAKEOFF",
                           px4_mode(4, 3): "HOLD", px4_mode(4, 4): "MISSION", px4_mode(4, 5): "RTL", px4_mode(4, 6): "LAND",
                           px4_mode(5): "ACRO", px4_mode(6): "OFFBOARD", px4_mode(7): "STABILIZED"},
                   px4_mode(6), "OFFBOARD", (px4_mode(4, 3), px4_mode(3)), "HOLD or POSITION", px4_mode(4, 5), (6, 0), 0.2, True),
}
RADIO_MODULE = M.MAV_COMP_ID_TELEMETRY_RADIO   # how an mLRS transmitter module identifies itself (its system is 51 or more)
RECEIVED_OVER = 5.0              # seconds over which to count the messages that got through
COPTER_TYPES = (M.MAV_TYPE_QUADROTOR, M.MAV_TYPE_HEXAROTOR, M.MAV_TYPE_OCTOROTOR, M.MAV_TYPE_TRICOPTER, M.MAV_TYPE_COAXIAL)
POSITION_ONLY = 0x0DF8           # SET_POSITION_TARGET type mask: use x, y, z; ignore velocity, acceleration, yaw
POSITION_VELOCITY = 0x0DC0       # the same, also using velocity (PX4's paced targets)
VELOCITY_ONLY = 0x05C7           # velocity and yaw rate only: manual control from the drone screen
MAX_CLIMB, MAX_YAW_RATE = 2.0, 45.0   # m/s and degrees a second, as the gateway clamps them
LOOK_AHEAD = 2.0                 # seconds: manual control stops anything that would leave the limits within this
USE_YAW = 0x0400                 # clear this bit to use the yaw field too
HARD_MAX_ALTITUDE, HARD_MAX_SPEED = 120.0, 10.0
AIRBORNE = 1.0                   # metres above take-off; below this HARIS never gets control
STILL_AIRBORNE = 0.5             # once it has control, a dip in the height reading doesn't take it away above this
SWITCH_NEAR = 150                # microseconds: how near its "on" position a remote switch must be to count as on
SWITCH_HELD = 0.35               # seconds a switch must stay off before the drone is given back: a glitch isn't a decision
THROTTLE_MIDDLE = (1400, 1600)   # the stick's dead band in Loiter; outside it the drone climbs or sinks as soon as the pilot has it
TUNE_CHANNEL = 7                 # kept for the in-air tune (quicktune.py), whose script only claims it once it is set up
PASSED_WITHIN = 1.5              # metres: on a flown path, having gone past a point this near it counts as reaching it
TOO_LONG = 15.0                  # seconds over the time a leg should take, before a flown path is given up
FLOWN_FLOOR = 1.0                # the lowest a path that was flown with the remote is repeated at, whatever the mission's own minimum
CHANNEL_SETTINGS = ["FLTMODE_CH", "RCMAP_ROLL", "RCMAP_PITCH", "RCMAP_THROTTLE", "RCMAP_YAW"] + ["RC%d_OPTION" % i for i in range(5, 17)]
RADIO_STALE = 2.5                # seconds without a position: stop reporting to HARIS
# Telling a fresh pack from the one that set off the battery failsafe, once the drone has been off and on
CHARGE_RISE = 0.05                          # the charge must be this much higher than at the failsafe
FULL_CELL, FRESH_CELL, RISE_CELL = 4.25, 4.0, 0.1   # volts a cell: never above, a fresh pack, and more than a tired pack recovers
FRESH_WAIT = 20                             # seconds for the readings to settle after it is switched on
HOLD_AGAIN = 10.0                # seconds a hold is repeated for, every half second: the radio may lose the first ones
GPS_BAD = 1.0                    # seconds of a lost or jumping GPS before HARIS stops the drone
LINK_GONE = 15.0                 # seconds without the drone: when it comes back, the pilot must hand it over again


def radio_dbm(v):
    """mLRS squeezes -120..-50 dBm into 0..254 for RADIO_STATUS (rssi_i8_to_ap in its source); 255 is unknown."""
    return None if v == 255 else round(-120 + v * 70 / 254)


def offset(p, north, east):
    return p[0] + north / METRES_PER_DEGREE, p[1] + east / (METRES_PER_DEGREE * math.cos(math.radians(p[0])))


def dist(a, b):
    return math.hypot((b[0] - a[0]) * METRES_PER_DEGREE,
                      (b[1] - a[1]) * METRES_PER_DEGREE * math.cos(math.radians((a[0] + b[0]) / 2)))


class Limits:
    """The scenario's realVehicles block as the gateway sends it, checked again on this side."""

    def __init__(self, d):
        self.max_alt = min(HARD_MAX_ALTITUDE, float(d.get("maxAltitude", 40)))
        self.min_alt = float(d.get("minAltitude", 10))
        self.max_speed = min(HARD_MAX_SPEED, float(d.get("maxSpeed", 5)))
        self.arrival = min(1.5, float(d.get("arrivalRadius", 4)))   # inside HARIS's own radius, so HARIS sees it arrive too
        self.link_loss_s = float(d.get("linkLossSeconds", 5))
        self.link_loss_action = d.get("linkLossAction", "hold")
        fence = d.get("geofence") or {}
        self.polygon = [(p["lat"], p["lng"]) for p in fence.get("polygon", [])]
        c = fence.get("centre")
        self.centre = (c["lat"], c["lng"]) if c else None
        self.radius = float(fence.get("radius", 0))
        # No-fly areas inside the fence (trees, buildings), at every height: (polygon, centre, radius)
        self.keep_out = [([(p["lat"], p["lng"]) for p in k.get("polygon", [])],
                          (k["centre"]["lat"], k["centre"]["lng"]) if k.get("centre") else None, float(k.get("radius", 0)))
                         for k in d.get("keepOut") or []]

    @staticmethod
    def within(polygon, p):
        hit = False
        for (ay, ax), (by, bx) in zip(polygon, polygon[1:] + polygon[:1]):
            if (ay > p[0]) != (by > p[0]) and p[1] < (bx - ax) * (p[0] - ay) / (by - ay) + ax:
                hit = not hit
        return hit

    def inside(self, p):
        """Inside the fence and in no no-fly area."""
        for polygon, centre, radius in self.keep_out:
            if self.within(polygon, p) if len(polygon) >= 3 else centre is not None and dist(centre, p) <= radius:
                return False
        if len(self.polygon) >= 3:
            return self.within(self.polygon, p)
        return self.centre is not None and dist(self.centre, p) <= self.radius

    def refuse(self, start, end, alt, lowest=None):
        """Why the straight line from start to end at this height is not allowed, or None if it is."""
        if not all(map(math.isfinite, (*end, alt))):
            return "not a number"
        if alt > self.max_alt + 0.01:
            return "above the %g m limit" % self.max_alt
        lowest = self.min_alt if lowest is None else lowest
        if alt < lowest - 0.01:
            return "below the %g m minimum" % lowest
        n = max(1, int(dist(start, end)))     # about every metre
        if not all(self.inside((start[0] + (end[0] - start[0]) * i / n, start[1] + (end[1] - start[1]) * i / n)) for i in range(n + 1)):
            return "outside the geofence, or across a no-fly area"
        return None


class Drone:
    """The MAVLink side. Only this class talks to the drone, and only from the main thread."""

    def __init__(self, a, log):
        self.log = log
        self.watch = a.watch
        # source_system must equal the drone's MAV_GCS_SYSID (255 by default), or it ignores us
        self.m = mavutil.mavlink_connection(a.connect, baud=a.baud, source_system=255, source_component=190, autoreconnect=True)
        # A Bluetooth serial port whose other end has gone takes no more data, and a write to it waits for ever (seen on Windows
        # after the remote was switched off and on). With a limit the write fails instead, and the port is opened afresh.
        if hasattr(getattr(self.m, "port", None), "write_timeout"):
            try:
                self.m.port.write_timeout = 2
            except (OSError, ValueError):
                pass
        self.port_seen = time.time()        # when anything at all last arrived on the port, the radio's own chatter included
        self.sysid = a.sysid
        self.ap = None                      # the Autopilot, once its first heartbeat is heard
        self.handover_at = None             # PX4: when to ask for OFFBOARD, once targets are already streaming
        self.handover_wait = 0.0            # PX4: stream until then while the switch to OFFBOARD is confirmed
        self.ready = False
        self.mode, self.armed, self.flying_mode_by_us = None, False, False
        self.pos = self.alt = self.heading = self.battery = None
        self.fix, self.sats, self.hdop, self.ekf = 0, 0, 99.0, None
        # For the test flight screen: tilt and height over the last few seconds, what the drone's own checks said, and the flight
        self.tilts, self.heights = collections.deque(maxlen=200), collections.deque(maxlen=200)     # (when, roll, pitch), (when, m)
        self.prearm, self.armed_at, self.armed_pos = {}, None, None
        self.seen = {"HEARTBEAT": 0.0, "GLOBAL_POSITION_INT": 0.0}
        self.radio_seen = 0.0
        self.any_seen = 0.0                 # anything at all from the drone
        self.signal, self.signal_seen, self.unlinked = {}, 0.0, None
        self.seq, self.arrivals = None, collections.deque()     # (when, messages missed just before it)
        self.last_beat = self.last_ask = self.last_send = 0.0
        self.legs, self.speed = [], None
        self.as_flown, self.leg_from, self.leg_at = False, None, 0.0    # a flown path: the point before this leg, and when it began
        self.reached = False                # PX4: the last leg has been reached (it is still streamed)
        self.yaw = None                     # PX4: heading to hold, radians from north
        self.vel, self.vel_until = None, 0.0  # manual control: (north, east, up m/s, yaw degrees a second), and until when
        self.rtl_by_haris = False
        # HARIS has control only after this program has seen the pilot (or the Drones page) put the drone into the HARIS
        # mode. A drone found already in that mode, when this program starts or after a long silence, is not HARIS's
        # to fly: the pilot switches out and hands it over again.
        self.taken = False
        # The drone has announced a low or critical battery. That stands, through landings and re-arming, until the
        # drone has been switched off and on (as it is when a pack is changed) and no longer reports the same charge.
        # ArduPilot counts the charge used from zero after every start, so it cannot tell a fresh pack from the old one
        # put back; its own voltage check before arming is what catches that.
        self.low_battery = False
        self.low_charge = None              # the charge it reported then, if it reports one
        self.maybe_fresh = False            # it has been off since: the next charge reading decides
        # A failsafe that trips on voltage can come with the charge still near 100%, and then no charge can be higher.
        # The voltage decides in that case (fresh_by_voltage).
        self.volts = self.most_volts = None # now, and the highest seen, which tells how many cells the pack has
        self.low_volts = None               # the highest at rest since the failsafe, or in the air as it went off
        self.off_at = 0.0                   # when it came back on
        self.fresh_volts = 0                # readings in a row that look like a fresh pack
        self.boot_ms = None                 # the drone's own clock, which starts again when it is switched on
        # The remote's channels, asked for only while HARIS wants them (a guided flight, or finding a switch)
        self.want_channels = False
        self.channels, self.channels_seen = [], 0.0
        self.params = {}                    # settings of the drone that say what its channels do
        self.param_ask = 0.0
        self.unheard = None                 # (command, its numbers, when) until the drone has acknowledged it
        self.holding = None                 # (where, until when) while a hold is being repeated
        self.handovers = 0                  # how often that has happened; HARIS is told, in case one falls between reports
        self.on_mode = lambda old, new: None
        # Without --name, a drone that drone_setup.py has set up is recognised by its board and gets its name from there
        self.name = a.name
        self.name_by = self.name_ask = None
        self.data = a.data
        self.fleet, self.board, self.known = a.fleet, None, False
        self.open = []                      # what is still open on the Drones page's ready-to-fly list
        self.calibrate = []                 # sensors to calibrate before HARIS may fly it, from drone_setup.py's list
        self.last_text = ""

    # --- listening ---
    def fresh(self, what="GLOBAL_POSITION_INT", limit=RADIO_STALE):
        return time.time() - self.seen[what] < limit

    @property
    def airborne(self):
        return self.armed and self.alt is not None and self.alt >= (STILL_AIRBORNE if self.taken else AIRBORNE)

    @property
    def haris_control(self):
        return (not self.watch and self.ap is not None and self.mode == self.ap.haris and self.taken and not self.low_battery and self.airborne
                and self.fresh() and self.fresh("HEARTBEAT", 5))

    def mode_name(self):
        return self.ap.names.get(self.mode, str(self.mode)) if self.ap else str(self.mode)

    def poll(self, until):
        while True:
            x = self.m.recv_match(blocking=True, timeout=max(0.001, until - time.time()))
            if x:
                self.port_seen = time.time()
                self.handle(x)
            if time.time() >= until:
                return

    def been_off(self, now):
        self.maybe_fresh, self.battery, self.volts, self.off_at, self.fresh_volts = True, None, None, now, 0

    def pack_reading(self, x, now):
        self.battery = x.battery_remaining / 100.0 if x.battery_remaining >= 0 else None
        self.volts = x.voltage_battery / 1000.0 if 0 < x.voltage_battery < 65535 else None
        if self.volts and not self.maybe_fresh:
            self.most_volts = max(self.volts, self.most_volts or 0)
            if self.low_battery and not self.armed:
                self.low_volts = max(self.volts, self.low_volts or 0)
        if not self.maybe_fresh:
            return
        if self.low_charge is not None and self.battery is None and now - self.off_at < FRESH_WAIT:
            return                                                  # it has only just started: no charge yet
        if self.low_charge is not None and self.low_charge + CHARGE_RISE >= 1:
            self.fresh_volts = self.fresh_volts + 1 if self.fresh_by_voltage() else 0
            if self.fresh_volts < 2 and now - self.off_at < FRESH_WAIT:
                return
            good = self.fresh_volts >= 2
        else:
            good = self.low_charge is None or self.battery is not None and self.battery > self.low_charge + CHARGE_RISE
        self.maybe_fresh = False
        reads = ", ".join(w for w in ("" if self.battery is None else "%d%%" % round(self.battery * 100), "%.1f V" % self.volts if self.volts else "") if w)
        if good:
            self.low_battery = False
            self.log("switched off and on since the battery failsafe%s: taken as a fresh pack" % (reads and ", now " + reads))
        else:
            self.log("switched off and on, but it doesn't look like a fresh pack (%s): the battery failsafe stands" % (reads or "no reading"))

    def fresh_by_voltage(self):
        """Close to full for its number of cells, and clearly above what the last pack came back to at rest."""
        if self.armed or not (self.volts and self.low_volts and self.most_volts):
            return False
        cells = math.ceil(max(self.most_volts, self.volts) / FULL_CELL)
        return self.volts >= FRESH_CELL * cells and self.volts >= self.low_volts + RISE_CELL * cells

    def handle(self, x):
        t = x.get_type()
        if t != "BAD_DATA" and x.get_srcComponent() == RADIO_MODULE:
            self.radio_seen = time.time()           # the mLRS module on our end is alive, whether or not a drone is on
            if t == "RADIO_STATUS":                 # once a second, only while it is connected to the drone's receiver
                self.signal_seen = self.radio_seen
                # An mLRS module with no receiver on the other end reports both strengths as 254 (seen on a Matek mR900-30)
                self.unlinked = x.rssi == 254 and x.remrssi == 254
                self.signal = {} if self.unlinked else {"down": radio_dbm(x.rssi), "up": radio_dbm(x.remrssi), "snr": 10 - x.noise}
        if t == "BAD_DATA" or x.get_srcComponent() != M.MAV_COMP_ID_AUTOPILOT1:
            return                                  # for example the radio's own heartbeat
        if t == "HEARTBEAT" and self.ap is None and x.autopilot in AUTOPILOTS and self.sysid in (None, x.get_srcSystem()):
            if x.type not in COPTER_TYPES:
                raise SystemExit("This is not a copter (MAV_TYPE %d); this adapter only flies copters" % x.type)
            self.sysid, self.ap = x.get_srcSystem(), AUTOPILOTS[x.autopilot]
            self.log("found %s copter, system" % self.ap.name, self.sysid)
            self.name_by, self.name_ask = time.time() + 8, 0.0
        if x.get_srcSystem() != self.sysid or self.ap is None:
            return
        now = time.time()
        self.count(x.get_seq(), now)
        boot = getattr(x, "time_boot_ms", None)
        if boot is not None:
            if self.low_battery and self.boot_ms is not None and boot + 2000 < self.boot_ms:
                self.been_off(now)                          # its clock started again
            self.boot_ms = boot
        if t == "HEARTBEAT":
            if self.low_battery and not self.armed and now - self.seen.get(t, now) > 8:
                self.been_off(now)
            self.seen[t] = now
            armed = bool(x.base_mode & M.MAV_MODE_FLAG_SAFETY_ARMED)
            if armed != self.armed:
                self.log("armed" if armed else "disarmed")
                self.armed_at, self.armed_pos = (now, self.pos if self.fresh() else None) if armed else (None, None)
                self.prearm = {}
            self.armed = armed
            if x.custom_mode != self.mode:
                old, self.mode = self.mode, x.custom_mode
                self.log("mode:", self.mode_name())
                if self.mode != self.ap.haris:
                    self.holding = self.unheard = None
                    self.legs = []                  # the pilot (or a failsafe) has it: forget the target for good
                    self.handover_at = None
                if self.mode != self.ap.rtl:
                    self.rtl_by_haris = False
                # seen going into the HARIS mode (old is None for the mode it was found in)
                self.taken = self.mode == self.ap.haris and old is not None
                if self.taken:
                    self.handovers += 1
                self.on_mode(old, self.mode)
        elif t == "GLOBAL_POSITION_INT":
            if x.lat or x.lon:
                self.seen[t] = now
                self.pos, self.alt = (x.lat / 1e7, x.lon / 1e7), x.relative_alt / 1000.0
                self.heights.append((now, self.alt))
            if x.hdg != 65535:
                self.heading = x.hdg / 100.0
        elif t == "RC_CHANNELS":
            self.channels, self.channels_seen = [getattr(x, "chan%d_raw" % i) for i in range(1, 1 + min(x.chancount, 16))], now
        elif t == "PARAM_VALUE":
            self.params[x.param_id] = x.param_value
        elif t == "COMMAND_ACK":
            if self.unheard and x.command == self.unheard[0]:
                self.unheard = None
        elif t == "ATTITUDE":
            self.tilts.append((now, math.degrees(x.roll), math.degrees(x.pitch)))
        elif t == "SYS_STATUS":
            self.pack_reading(x, now)
        elif t == "GPS_RAW_INT":
            self.fix, self.sats, self.hdop = x.fix_type, x.satellites_visible, x.eph / 100.0 if x.eph != 65535 else 99.0
        elif t in ("EKF_STATUS_REPORT", "ESTIMATOR_STATUS"):     # ArduPilot, PX4: the same flag bits
            self.ekf = x.flags
        elif t == "AUTOPILOT_VERSION" and self.name is None:
            self.board = board_id(x)
            self.recognise()
            if not self.known:
                self.name = self.ap.name + " drone"
                self.log("this is a drone that drone_setup.py hasn't set up on this computer")
        elif t == "STATUSTEXT":
            self.last_text = x.text
            self.log("drone says:", x.text)
            # ArduPilot: "Battery 1 is low 10.4V used 650 mAh", then it carries out BATT_FS_LOW_ACT. PX4: "Low battery
            # level! ...", "Critical battery level! ...". From then on the drone is looking after itself.
            said = x.text.lower()
            if self.armed and "battery" in said and any(w in said for w in (" is low", " is critical", "low battery", "critical battery", "battery failsafe")):
                if not self.low_battery:
                    self.log("LOW BATTERY: the drone is acting by itself; HARIS lets go of it until a fresh pack is fitted")
                    self.low_charge, self.low_volts = self.battery, self.volts
                self.low_battery, self.maybe_fresh = True, False
                self.legs, self.vel = [], None
            if x.text.lower().startswith("prearm:"):
                self.prearm[x.text.split(":", 1)[1].strip()] = now

    def count(self, seq, now):
        """Messages are numbered 0 to 255, so a jump in the numbers shows how many were lost on the way."""
        missed = 0 if self.seq is None or now - self.any_seen > RECEIVED_OVER else (seq - self.seq - 1) % 256
        self.seq, self.any_seen = seq, now
        self.arrivals.append((now, missed if missed < 128 else 0))      # more: it restarted, or one came out of order

    def received(self, now):
        """The share of the drone's messages that got through lately, in percent. None if there were none."""
        while self.arrivals and now - self.arrivals[0][0] > RECEIVED_OVER:
            self.arrivals.popleft()
        n = len(self.arrivals)
        return round(100 * n / (n + sum(missed for _, missed in self.arrivals))) if n else None

    def steadiness(self, now, over=5.0):
        """How it has been flying over the last few seconds, as far as a slow radio link shows: degrees and metres.
        rate is how many tilt readings arrive a second; below about 2 nothing can be said about rocking."""
        tilts = [(r, p) for t, r, p in self.tilts if now - t <= over]
        heights = [h for t, h in self.heights if now - t <= over]
        swing = lambda values: round(max(values) - min(values), 1) if values else None

        def turns(values, least=2.0):
            """How often it changed direction by more than a little: rocking does, leaning into a move doesn't."""
            n, way, edge = 0, 0, values[0] if values else 0.0
            for v in values:
                if way >= 0 and v < edge - least:
                    n, way, edge = n + (way > 0), -1, v
                elif way <= 0 and v > edge + least:
                    n, way, edge = n + (way < 0), 1, v
                elif (way > 0 and v > edge) or (way < 0 and v < edge):
                    edge = v
            return n
        return {"rate": round(len(tilts) / over, 1), "rollTurns": turns([r for r, _ in tilts]), "pitchTurns": turns([p for _, p in tilts]),
                "climb": round(heights[-1] - heights[0], 1) if heights else None, "tilt": round(math.hypot(*tilts[-1]), 1) if tilts else None,
                "tiltMost": round(max(math.hypot(r, p) for r, p in tilts), 1) if tilts else None,
                "roll": swing([r for r, _ in tilts]), "pitch": swing([p for _, p in tilts]), "height": swing(heights)}

    def drift(self):
        """Metres from where it was armed, or None. A distance, so that where that is doesn't have to be passed on."""
        if not (self.armed_pos and self.pos and self.fresh()):
            return None
        north = (self.pos[0] - self.armed_pos[0]) * 111320.0
        east = (self.pos[1] - self.armed_pos[1]) * 111320.0 * math.cos(math.radians(self.pos[0]))
        return round(math.hypot(north, east), 1)

    def link_report(self, now):
        """How well the radio is doing, for the signal page (range.html)."""
        return dict(self.signal if now - self.signal_seen < 3 else {}, received=self.received(now),
                    silent=round(now - self.any_seen, 1) if self.any_seen else None,
                    radioSilent=round(now - self.radio_seen, 1) if self.radio_seen else None,
                    position=self.pos if self.fresh() and self.fix >= 3 else None)

    def recognise(self):
        """Takes the drone's name from the list of drones that have been set up, if it is there."""
        known = Book(self.data).drones.get(self.board)
        if known:
            self.calibrate = needs(known)
            # The Drones page's ready-to-fly list, as it stood when the drone was last plugged in. Calibration has its own line
            self.open = [w for w in known.get("open", ["it hasn't been through the ready-to-fly list"]) if "calibrated" not in w]
        if known and not (self.known and self.name == known["name"]):
            self.known, self.name = True, known["name"]
            self.log("this is", self.name)
            if known["number"] != self.sysid:
                self.log("WARNING: it should be number %d but calls itself %d. Run drone_setup.py on it." % (known["number"], self.sysid))

    # --- talking ---
    def command(self, cmd, *params):
        p = list(params) + [0] * (7 - len(params))
        self.m.mav.command_long_send(self.sysid, 1, cmd, 0, *p)

    def must_hear(self, cmd, *params):
        """Sent again every second until the drone acknowledges it, HARIS asks for something else, or the pilot takes over."""
        self.unheard = cmd, params, time.time()
        self.command(cmd, *params)

    def tick(self):
        """Keep-alive, telemetry requests, and the current target."""
        now = time.time()
        if self.taken and self.ap is not None and not self.fresh("HEARTBEAT", LINK_GONE):
            self.taken = False
            self.log("nothing heard from the drone for %g s: when it comes back, the pilot hands it over again" % LINK_GONE)
        if now - self.last_beat >= 1:
            self.last_beat = now
            self.m.mav.heartbeat_send(M.MAV_TYPE_GCS, M.MAV_AUTOPILOT_INVALID, 0, 0, 0)
            if getattr(self.m, "portdead", False):  # pymavlink swallows a failed write and only notes it
                raise PortGone("it takes no data")
        if self.ap is None:                 # nothing heard yet (with --sysid, the system is known before its autopilot)
            return
        if self.name is None and now - self.name_ask > 1.5:
            self.name_ask = now
            if now > self.name_by and not self.fleet:
                self.name = self.ap.name + " drone"
            else:
                self.command(M.MAV_CMD_REQUEST_MESSAGE, M.MAVLINK_MSG_ID_AUTOPILOT_VERSION)
        # Modest rates, because the radio link is slow. Asked again when the drone has restarted or a request was lost.
        if now - self.last_ask > (30 if self.fresh() else 3):
            self.last_ask = now
            for msg, hz in ((M.MAVLINK_MSG_ID_GLOBAL_POSITION_INT, 4), (M.MAVLINK_MSG_ID_SYS_STATUS, 0.5),
                            (M.MAVLINK_MSG_ID_GPS_RAW_INT, 1), (M.MAVLINK_MSG_ID_ATTITUDE, 4),
                            (M.MAVLINK_MSG_ID_ESTIMATOR_STATUS if self.ap.name == "PX4" else M.MAVLINK_MSG_ID_EKF_STATUS_REPORT, 1)):
                self.command(M.MAV_CMD_SET_MESSAGE_INTERVAL, msg, 1e6 / hz)
            # Under the Drones page the channels are always heard, slowly: a dial on the remote sets how loud the readouts are
            if self.want_channels or self.fleet:
                self.command(M.MAV_CMD_SET_MESSAGE_INTERVAL, M.MAVLINK_MSG_ID_RC_CHANNELS, 1e6 / (5 if self.want_channels else 2))
        if self.want_channels and now - self.param_ask > 0.3:
            for name in CHANNEL_SETTINGS:           # one at a time, on a slow link
                if name not in self.params:
                    self.param_ask = now
                    self.m.mav.param_request_read_send(self.sysid, 1, name.encode(), -1)
                    break
        # PX4 goes on hearing targets for as long as it is in OFFBOARD and armed, even if a height check or a stale
        # position stops HARIS's commands, because a gap in the stream is itself a failsafe
        streaming = (self.haris_control or self.handover_at or now < self.handover_wait
                     or (self.ap.paced and self.mode == self.ap.haris and self.armed))
        if self.vel:
            if now > self.vel_until or not self.haris_control:
                self.vel = None                     # dead man: nothing new from HARIS for ttl seconds, or not ours
                self.hold()
            elif now - self.last_send >= 0.1:
                self.send_velocity()
        elif self.legs and streaming and now - self.last_send >= self.ap.repeat_s:
            self.send_leg()                         # targets have no acknowledgement, so repeat them
        if self.unheard and not self.haris_control:
            self.unheard = None
        elif self.unheard and now - self.unheard[2] >= 1:
            self.must_hear(self.unheard[0], *self.unheard[1])
        if self.holding and not self.vel and not self.legs and self.haris_control and now < self.holding[1] and now - self.last_send >= 0.5:
            self.send_leg(self.holding[0])          # nor does a hold, and a lost one would leave the drone flying on
        if self.handover_at and now >= self.handover_at:
            # Go on streaming until the heartbeat shows OFFBOARD: PX4 switches before we hear that it has
            self.handover_at, self.handover_wait = None, now + 3.0
            self.command(M.MAV_CMD_DO_SET_MODE, M.MAV_MODE_FLAG_CUSTOM_MODE_ENABLED, *self.ap.set_mode)

    def send_leg(self, leg=None):
        (lat, lng), alt = leg or self.legs[0]
        self.last_send = time.time()
        mask, vn, ve, yaw = POSITION_ONLY, 0.0, 0.0, 0.0
        if self.ap.paced and self.pos and self.alt is not None:
            # A target a little ahead of the drone, moving with it, so it flies at the mission's speed
            north = (lat - self.pos[0]) * METRES_PER_DEGREE
            east = (lng - self.pos[1]) * METRES_PER_DEGREE * math.cos(math.radians(self.pos[0]))
            d, v = math.hypot(north, east), self.speed or 1.0
            if d > max(2.0, v):
                # PX4 adds its own pull towards the target (about 1 m/s per metre) to this velocity, so keep it close
                lead = 0.1 * v
                lat, lng = offset(self.pos, north * lead / d, east * lead / d)
                mask, vn, ve = POSITION_VELOCITY, v * north / d, v * east / d
                self.yaw = math.atan2(east, north)
            if abs(alt - self.alt) > 2:
                alt = self.alt + math.copysign(2, alt - self.alt)
            # Face the way it flies (ArduPilot does this by itself; PX4 keeps whatever yaw it had), and keep that
            # heading while it holds
            if self.yaw is None and self.heading is not None:
                self.yaw = math.radians(self.heading)
            if self.yaw is not None:
                mask, yaw = mask & ~USE_YAW, self.yaw
        self.m.mav.set_position_target_global_int_send(0, self.sysid, 1, M.MAV_FRAME_GLOBAL_RELATIVE_ALT_INT, mask,
                                                       int(lat * 1e7), int(lng * 1e7), alt, vn, ve, 0, 0, 0, 0, yaw, 0)

    def steer(self, vn, ve, vu, yaw_rate, ttl, limits):
        """Manual control: fly at this velocity for ttl seconds, unless told again. Returns a note if it was limited."""
        note = ""
        h = math.hypot(vn, ve)
        if h > limits.max_speed:
            vn, ve = vn * limits.max_speed / h, ve * limits.max_speed / h
        vu, yaw_rate = max(-MAX_CLIMB, min(MAX_CLIMB, vu)), max(-MAX_YAW_RATE, min(MAX_YAW_RATE, yaw_rate))
        if (vn or ve) and not limits.inside(offset(self.pos, vn * LOOK_AHEAD, ve * LOOK_AHEAD)):
            vn = ve = 0.0
            note = "Stopped at the geofence"
        z = self.alt + vu * LOOK_AHEAD
        if (vu > 0 and z > limits.max_alt) or (vu < 0 and z < limits.min_alt):
            vu = 0.0
            note = "Stopped at the height limit"
        self.legs, self.reached, self.holding = [], False, None
        if not (vn or ve or vu or yaw_rate):
            self.vel = None
            self.hold()
            return note
        self.vel, self.vel_until = (vn, ve, vu, yaw_rate), time.time() + min(2.0, max(0.1, ttl))
        self.send_velocity()
        return note

    def send_velocity(self):
        vn, ve, vu, yaw_rate = self.vel
        self.last_send = time.time()
        self.m.mav.set_position_target_global_int_send(0, self.sysid, 1, M.MAV_FRAME_GLOBAL_RELATIVE_ALT_INT, VELOCITY_ONLY,
                                                       0, 0, 0, vn, ve, -vu, 0, 0, 0, 0, math.radians(yaw_rate))

    def fly(self, points, speed, as_flown=False):
        """Height first, then across, so it never cuts diagonally through something it should have climbed over. A path that
        was flown with the remote (as_flown) goes straight from point to point, since that is where the drone has been."""
        self.legs, at, alt, self.reached, self.vel, self.holding = [], self.pos, self.alt, False, None, None
        for p, z in points:
            if abs(z - alt) > 0.7 and not as_flown:
                self.legs.append((at, z))
            self.legs.append((p, z))
            at, alt = p, z
        self.speed, self.as_flown = speed, as_flown
        self.leg_from, self.leg_at = (self.pos, self.alt), time.time()
        self.must_hear(M.MAV_CMD_DO_CHANGE_SPEED, 1, speed, -1)
        self.send_leg()

    def passed(self, p, z):
        """Gone past the point (p, z), close by it, on the way from the one before. In gusts, or when GPS wanders, a drone can
        go by a point without ever being inside a small radius round it, and would otherwise turn back or wait there."""
        (a, az), k = self.leg_from, math.cos(math.radians(p[0]))
        leg = ((p[0] - a[0]) * METRES_PER_DEGREE, (p[1] - a[1]) * METRES_PER_DEGREE * k, z - az)
        beyond = ((self.pos[0] - p[0]) * METRES_PER_DEGREE, (self.pos[1] - p[1]) * METRES_PER_DEGREE * k, self.alt - z)
        return math.hypot(*leg) > 0.5 and sum(x * y for x, y in zip(leg, beyond)) >= 0 and math.hypot(*beyond) <= PASSED_WITHIN

    def stuck(self):
        """On a flown path: how far off the next point is, if getting there has taken far longer than it should. Or None."""
        if not (self.as_flown and self.legs and self.haris_control):
            return None
        (a, az), (p, z) = self.leg_from, self.legs[0]
        due = math.hypot(dist(a, p), z - az) / max(0.1, self.speed or 1.0)
        return math.hypot(dist(self.pos, p), self.alt - z) if time.time() - self.leg_at > due + TOO_LONG else None

    def progress(self, radius):
        """Moves on to the next leg when this one is reached. True once, when the last one is."""
        if not (self.legs and self.haris_control):
            return False
        p, z = self.legs[0]
        if (dist(self.pos, p) > radius or abs(self.alt - z) > 0.7) and not (self.as_flown and self.passed(p, z)):
            return False
        if len(self.legs) == 1:
            if self.ap.paced:
                # PX4 must go on hearing the last target, or OFFBOARD fails safe: keep it, and report arriving once
                if self.reached:
                    return False
                self.reached = True
                return True
            self.legs = []                          # GUIDED keeps holding at the last target
            return True
        self.leg_from, self.leg_at = self.legs.pop(0), time.time()
        self.send_leg()
        return False

    def hold(self):
        self.legs, self.reached, self.vel, self.yaw, self.as_flown = [], False, None, None, False
        if self.haris_control:
            self.legs = [(self.pos, self.alt)]
            self.holding, self.unheard = (self.legs[0], time.time() + HOLD_AGAIN), None
            self.send_leg()

    def return_home(self):
        self.rtl_by_haris = True
        self.legs, self.vel, self.holding = [], None, None
        self.must_hear(M.MAV_CMD_NAV_RETURN_TO_LAUNCH)

    def lost_gps(self):
        """What is wrong with the GPS itself, or None. The drone goes on for about 10 s by its other sensors, further and
        further out, and then believes whatever the GPS says."""
        if self.fix < 3:
            return "the GPS has no fix"
        if self.ekf is not None and self.ekf & (M.ESTIMATOR_GPS_GLITCH if self.ap.name == "PX4" else M.EKF_GPS_GLITCHING):
            return "the GPS position has jumped"
        return None

    def stand_still(self):
        """No speed in any direction, rather than a place to hold: while the GPS is wrong a place is wrong too. For half a second."""
        self.legs, self.holding, self.unheard, self.reached, self.as_flown = [], None, None, False, False
        self.vel, self.vel_until = (0.0, 0.0, 0.0, 0.0), time.time() + 0.5

    def not_ready(self, limits):
        """Why HARIS must not take control now, or None."""
        good_ekf = self.ekf is not None and self.ekf & M.EKF_POS_HORIZ_ABS and not self.ekf & M.EKF_CONST_POS_MODE
        for bad, why in ((self.watch, "this is --watch"), (self.calibrate, "calibrate its %s first" % " and ".join(self.calibrate)),
                         (self.open, "not ready to fly (%s): plug it in and open the Drones page" % "; ".join(self.open).lower()), (not self.fresh(), "no recent position from the drone"),
                         (self.low_battery, "its battery failsafe has gone off: land, fit a fresh pack and switch the drone on again"),
                         (not self.armed, "not armed: the pilot arms and takes off"),
                         (not self.airborne, "not in the air: the pilot takes off first (at least %g m)" % AIRBORNE),
                         (self.fix < 3 or self.sats < 8 or self.hdop > 1.5,
                          "GPS not good enough (%d satellites, HDOP %.1f)" % (self.sats, self.hdop)),
                         (self.ap is not None and self.lost_gps(), self.ap is not None and self.lost_gps()),
                         (not good_ekf, "the drone has no reliable position estimate")):
            if bad:
                return why
        if limits is None:
            return "no limits yet: HARIS has not answered"
        if not limits.inside(self.pos):
            return "outside the geofence, or in a no-fly area"
        if self.alt > limits.max_alt:
            return "above the %g m limit" % limits.max_alt
        return None

    # --- the remote's switches ---
    def listen_to_remote(self, wanted):
        if wanted == self.want_channels or self.ap is None:
            return
        self.want_channels = wanted
        self.command(M.MAV_CMD_SET_MESSAGE_INTERVAL, M.MAVLINK_MSG_ID_RC_CHANNELS, 1e6 / 5 if wanted else 1e6 / 2 if self.fleet else -1)

    def channel(self, number):
        """What the drone hears on one of the remote's channels now, in microseconds, or None."""
        if time.time() - self.channels_seen > 1.5 or not 1 <= number <= len(self.channels):
            return None
        v = self.channels[number - 1]
        return v if 800 <= v <= 2200 else None

    def channels_used(self):
        """{channel: what it already does}, or None until the drone has told."""
        if any(name not in self.params for name in CHANNEL_SETTINGS):
            return None
        used = {TUNE_CHANNEL: "kept for the in-air tune"}
        for i in range(5, 17):
            if self.params["RC%d_OPTION" % i]:
                used[i] = "it already does something on the drone"
        for name, what in (("ROLL", "a stick"), ("PITCH", "a stick"), ("THROTTLE", "a stick"), ("YAW", "a stick")):
            used[int(self.params["RCMAP_" + name])] = what
        used[int(self.params["FLTMODE_CH"])] = "the flight mode switch"
        return used

    def throttle_middle(self):
        v = self.channel(int(self.params.get("RCMAP_THROTTLE", 3)))
        return None if v is None else THROTTLE_MIDDLE[0] <= v <= THROTTLE_MIDDLE[1]

    def give_back(self):
        """Back to the pilot in the mode it was handed over from. The mode switch does the same, and works without this."""
        self.command(M.MAV_CMD_DO_SET_MODE, M.MAV_MODE_FLAG_CUSTOM_MODE_ENABLED, self.ap.still[0])

    def hand_over(self, limits):
        why = self.not_ready(limits) or (None if self.mode in self.ap.still else
                                         "switch to %s first, so it is already holding still" % self.ap.still_name)
        if why:
            self.log("NOT handed over:", why)
            return why
        self.log("handing over: asking for %s. Move the mode switch to take it back." % self.ap.haris_name)
        if self.ap.paced:
            # PX4 accepts OFFBOARD only while targets are already arriving: stream "stay here" for a second first
            self.legs, self.speed, self.reached = [(self.pos, self.alt)], limits.max_speed, False
            self.handover_at = time.time() + 1.0
            self.send_leg()
        else:
            self.command(M.MAV_CMD_DO_SET_MODE, M.MAV_MODE_FLAG_CUSTOM_MODE_ENABLED, *self.ap.set_mode)


class Haris(threading.Thread):
    """The HTTP side, on its own thread so that a slow server never delays the drone."""

    def __init__(self, a, log):
        super().__init__(daemon=True)
        self.a, self.log = a, log
        self.lock = threading.Lock()
        self.state = None                   # what to report, or None while the drone is silent
        self.commands = queue.Queue()
        self.guides = queue.Queue()         # every answer: a guided flight is over when HARIS stops mentioning it
        self.limits = None
        self.last_answer = time.time()
        self.problem = ""                   # why HARIS isn't taking this drone, for the Drones page
        self.id = self.token = None
        self.stop = threading.Event()

    def http(self, method, path, body=None):
        req = urllib.request.Request(self.a.server + path, data=json.dumps(body).encode() if body is not None else None,
                                     method=method, headers={"Content-Type": "application/json"})
        if self.token:
            req.add_header("X-Vehicle-Token", self.token)
        with urllib.request.urlopen(req, timeout=2) as r:
            txt = r.read().decode().strip()
            return json.loads(txt) if txt.startswith("{") else {}

    def run(self):
        waited = False
        while not self.stop.wait(0.25):
            with self.lock:
                s = self.state
            if not s:
                continue
            try:
                if self.id is None:
                    self.token = None
                    r = self.http("POST", "/vehicles", dict(s, protocol=1, platform="mavlink", model=self.a.model,
                                                            **({"key": self.a.key} if self.a.key else {}),
                                                            **({"video": {"kind": "whep", "src": self.a.video}} if self.a.video else {})))
                    self.id, self.token, self.limits = r["id"], r["token"], Limits(r["limits"])
                    self.log("HARIS registered it as", self.id, json.dumps(r["limits"]))
                r = self.http("POST", "/vehicles/%s/telemetry" % self.id, s)
                self.last_answer, waited, self.problem = time.time(), False, ""
                self.guides.put(r)
                if r.get("command"):
                    # paired with the control state HARIS had just been told when it gave this answer
                    self.commands.put((self.id, s["control"], r["command"]))
            except urllib.error.HTTPError as e:
                if e.code == 404:
                    self.id = None                  # a new mission was loaded
                else:
                    text = e.read().decode(errors="replace")[:200]
                    try:
                        self.problem = json.loads(text)["error"]
                    except (ValueError, KeyError, TypeError):
                        self.problem = "HARIS refused (%d)" % e.code
                    self.log("HARIS refused:", e.code, text)
                    self.stop.wait(3)
            except (OSError, ValueError, KeyError) as e:
                self.problem = "No answer from HARIS"
                if not waited:
                    self.log("no answer from HARIS:", e)
                    waited = True
        if self.id:
            try:
                self.http("DELETE", "/vehicles/%s" % self.id)
            except OSError:
                pass


class Adapter:
    def __init__(self, a):
        self.a, self.t0 = a, time.time()
        self.drone = Drone(a, self.log)
        self.drone.on_mode = self.mode_changed
        self.haris = None if a.steps else Haris(a, self.log)
        self.step_limits = None
        self.typed = queue.Queue()
        self.seen_id = None                 # (vehicle id, number) of the newest command looked at
        self.status = None                  # its status, for HARIS
        self.path = None                    # (points, arrival radius) while repeating a path that was flown
        self.message = ""
        self.lost_haris = False
        self.gps_since = None               # when the GPS went wrong while HARIS had the drone
        self.gps_stopped = False
        self.last_report = 0.0
        self.switch = None                  # {channel, on} of the remote switch that has HARIS fly, as HARIS sends it; on is what it reads then
        self.asked = self.refused = None    # the newest hand-over asked for by it: its id, and why it was refused
        self.by_switch = False              # HARIS has the drone because of that switch: switching off gives it back
        self.off_since = self.gave_at = None

    def log(self, *m):
        print("[%6.1f]" % (time.time() - self.t0), *m, flush=True)

    @property
    def limits(self):
        return self.step_limits if self.a.steps else self.haris.limits

    def mode_changed(self, old, new):
        ap = self.drone.ap
        if old == ap.haris and not (new == ap.rtl and self.drone.rtl_by_haris):
            self.log("PILOT HAS CONTROL")
            if self.status and self.status["status"] == "accepted":
                self.status = dict(self.status, status="failed", reason="pilot took over")
            self.path = None
            self.by_switch, self.off_since = False, None
        elif new == ap.haris and not self.drone.taken:
            self.log("found already in %s: not HARIS's to fly until the pilot switches out and hands it over again" % ap.haris_name)
        elif new == ap.haris:
            why = self.drone.not_ready(self.limits)
            if why:
                self.log("in %s but HARIS will not fly it:" % ap.haris_name, why)
            else:
                self.log("HARIS HAS CONTROL")
                self.drone.hold()

    def run_command(self, vehicle, control, c):
        key = (vehicle, c.get("id"))
        d = self.drone
        if key == self.seen_id:
            if c.get("type") == "velocity" and d.vel and control == "haris" and d.haris_control:
                d.vel_until = time.time() + min(2.0, max(0.1, float(c.get("ttl", 1.0))))   # still wanted: keep flying
            return
        if control != "haris" or not d.haris_control:
            # Not ours to fly: skip it. HARIS sends a fresh command when control comes back.
            if control != "haris":
                self.seen_id = key
            return
        self.seen_id, self.path = key, None
        kind, why = c.get("type"), d.not_ready(self.limits)
        points = []
        if why is None and kind == "mission":
            at = d.pos
            for w in c.get("waypoints", []):
                p, z = (float(w["lat"]), float(w["lng"])), float(w.get("alt", d.alt))
                why = self.limits.refuse(at, p, z, min(FLOWN_FLOOR, self.limits.min_alt) if c.get("asFlown") is True else None)
                if why:
                    break
                points.append((p, z))
                at = p
            if not why and not points:
                why = "no waypoints"
        if why and kind == "mission":
            d.hold()
            self.status, self.message = {"id": c["id"], "status": "rejected", "reason": why}, "Refused: " + why
            return self.log("command", c["id"], "REFUSED:", why, "- holding")
        self.message = ""
        self.status = {"id": c["id"], "status": "accepted", "reason": ""}
        self.log("command", c["id"], kind, "%d waypoints" % len(points) if points else "")
        if kind == "mission":
            as_flown = c.get("asFlown") is True
            if as_flown:
                self.path = (len(points), min(self.limits.arrival, max(0.5, float(c.get("arrivalRadius", 1.0)))))
            d.fly(points, min(self.limits.max_speed, float(c.get("speed", self.limits.max_speed))), as_flown)
        elif kind == "hold":
            d.hold()
            self.status["status"] = "done"
        elif kind == "rth":
            d.return_home()
        elif kind == "velocity" and why is None:
            try:
                v = [float(c.get(k, 0)) for k in ("vn", "ve", "vu", "yawRate", "ttl")]
            except (TypeError, ValueError):
                v = None
            if v is None or not all(map(math.isfinite, v)):
                d.hold()
                self.status.update(status="rejected", reason="not a number")
            else:
                self.message = d.steer(*v, self.limits)
        elif kind == "velocity":
            d.hold()
            self.status.update(status="rejected", reason=why)
        else:
            d.hold()
            self.status.update(status="rejected", reason="unknown command")

    def switch_on(self):
        """Whether the guided flight's switch is on, as the drone hears it; None if that isn't known."""
        v = self.drone.channel(self.switch["channel"]) if self.switch else None
        return None if v is None else abs(v - self.switch["on"]) <= SWITCH_NEAR

    def guide(self, r):
        """HARIS's side of a guided flight: which switch counts, and once per flick a hand-over. This side checks the switch itself."""
        g = r.get("guide") or {}
        self.drone.listen_to_remote(bool(g) or self.by_switch)
        if g.get("switch"):
            self.switch = {"channel": int(g["switch"]["channel"]), "on": int(g["switch"]["on"])}
        elif not self.by_switch:
            self.switch = None
        n = g.get("handover")
        if n is None or n == self.asked:
            return
        self.asked, d = n, self.drone
        if d.ap is None or d.ap.paced:
            self.refused = "this is not for %s yet" % (d.ap.name if d.ap else "an unknown drone")
        elif self.switch_on() is not True:
            self.refused = "the switch isn't at fly"
        elif d.throttle_middle() is not True:
            self.refused = "the throttle stick isn't in the middle"
        else:
            self.refused = d.hand_over(self.limits)
            self.by_switch = self.refused is None

    def watch_switch(self):
        """The switch that gave HARIS the drone also takes it back, at once and without asking HARIS."""
        if not self.by_switch or not self.drone.haris_control or self.switch_on() is not False:
            self.off_since = None
            return
        now = time.time()
        if self.off_since is None:
            self.off_since = now
        if now - self.off_since < SWITCH_HELD:
            return
        if self.path:
            self.log("switch no longer on: holding")
            self.drone.hold()
            self.path_stopped("you took it back")
        # With the throttle stick down the drone would drop as soon as the pilot had it, so it holds until the stick is right
        if self.drone.throttle_middle() is True and now - (self.gave_at or 0) > 1:
            self.gave_at = now
            self.log("switch no longer on: giving it back in", self.drone.ap.still_name)
            self.drone.give_back()

    def watch_gps(self):
        """HARIS flies by position alone, so it stops when that can't be trusted, and tells the pilot, who can fly without."""
        why = self.drone.lost_gps() if self.drone.haris_control else None
        now = time.time()
        if not why:
            if self.gps_stopped:
                self.message = "The GPS is back. HARIS had stopped the drone" if self.drone.haris_control else ""
            self.gps_since, self.gps_stopped = None, False
            return
        self.gps_since = self.gps_since or now
        if now - self.gps_since < GPS_BAD:
            return
        self.drone.stand_still()
        if not self.gps_stopped:
            self.gps_stopped = True
            self.message = "Take over, mode switch to the middle: %s, so HARIS has stopped. The middle needs no GPS" % why
            self.log(self.message)
            if self.status and self.status["status"] == "accepted":
                self.status = dict(self.status, status="failed", reason=why)
            self.path = None

    def path_stopped(self, why):
        """A repeat of a flown path that is broken off stays off: HARIS is told, and the person starts it again."""
        if self.path and self.status and self.status["status"] == "accepted":
            self.status = dict(self.status, status="failed", reason=why)
        self.path = None

    def typed_line(self, line):
        d, w = self.drone, line.lower().split()
        if not w:
            return
        if w[0] == "quit":
            raise KeyboardInterrupt
        if w[0] == "status":
            return self.log("mode %s, armed %s, height %s m, battery %s, %d satellites (HDOP %.1f), control: %s%s" % (
                d.mode_name(), d.armed, "?" if d.alt is None else "%.1f" % d.alt, d.battery, d.sats, d.hdop,
                "HARIS" if d.haris_control else "pilot", "" if d.haris_control else "; not ready: %s" % d.not_ready(self.limits)))
        if w[0] == "go":
            d.hand_over(self.limits)
            return
        if w[0] == "hold":
            d.hold()
            self.path_stopped("told to hold still")
            return self.log("holding" if d.haris_control else "the pilot has control; nothing sent")
        turn = {"forward": 0, "right": 90, "back": 180, "left": 270}
        if not self.a.steps or len(w) != 2 or w[0] not in (*turn, "up", "down"):
            return self.log("didn't understand:", line.strip())
        if not d.haris_control:
            return self.log("NOT moving: the pilot has control")
        n = float(w[1])
        if not 0 < n <= 15:
            return self.log("NOT moving: steps are more than 0 and up to 15 m")
        p, z = d.pos, d.alt
        if w[0] in turn:
            if d.heading is None:
                return self.log("NOT moving: heading unknown")
            h = math.radians(d.heading + turn[w[0]])
            p = offset(p, n * math.cos(h), n * math.sin(h))
        else:
            z += n if w[0] == "up" else -n
        why = d.not_ready(self.limits) or self.limits.refuse(d.pos, p, z)
        if why:
            return self.log("NOT moving:", why)
        self.log("moving", w[0], n, "m")
        d.fly([(p, z)], self.limits.max_speed)

    def report(self):
        """--fleet: one line a second for fleet.py, which shows it on the Drones page."""
        d, now = self.drone, time.time()
        if now - self.last_report < 1:
            return
        self.last_report = now
        if d.board and not d.haris_control:
            d.recognise()                           # it may have been set up or calibrated since
        why = d.not_ready(self.limits) if d.ap else "nothing heard"
        if d.ap and not why and d.mode not in d.ap.still and not d.haris_control:
            why = "switch to %s first" % d.ap.still_name
        print("@" + json.dumps({
            "heard": round(now - d.seen["HEARTBEAT"], 1) if d.ap else None, "board": d.board, "known": d.known, "name": d.name, "calibrate": d.calibrate, "open": d.open,
            "radio": now - d.radio_seen < 10, "radioLinked": None if now - d.signal_seen > 5 else not d.unlinked, "number": d.sysid, "mode": d.mode_name() if d.ap else None, "armed": d.armed, "alt": d.alt, "battery": d.battery,
            "satellites": d.sats, "fix": d.fix, "heading": d.heading, "hdop": d.hdop,
            "steady": d.steadiness(now), "drift": d.drift(), "flying": round(now - d.armed_at) if d.armed_at else None,
            "silent": round(now - d.port_seen, 1),
            "channels": d.channels if d.channels and now - d.channels_seen < 3 else None,     # the remote's, as the drone hears them
            "prearm": sorted(text for text, when in d.prearm.items() if now - when < 45), "control": "haris" if d.haris_control else "pilot", "notReady": why, "id": self.haris.id,
            "problem": self.haris.problem, "signal": d.link_report(now)}), flush=True)

    def step(self):
        d, h = self.drone, self.haris
        d.poll(time.time() + 0.05)
        d.tick()
        if self.a.steps and d.armed and d.pos and self.step_limits is None and d.fresh():
            # With no scenario, the fence is a circle round where the drone was armed
            self.step_limits = Limits({"maxAltitude": self.a.max_alt, "minAltitude": 2, "maxSpeed": self.a.max_speed, "arrivalRadius": 1.5,
                                       "geofence": {"centre": {"lat": d.pos[0], "lng": d.pos[1]}, "radius": self.a.radius}})
            self.log("fence: %g m round this spot, up to %g m high" % (self.a.radius, self.a.max_alt))
        if self.a.steps and not d.armed:
            self.step_limits = None
        arrived = d.progress(self.path[1] if self.path else self.limits.arrival if self.limits else 1.5)
        if self.path and self.status:
            self.status["reached"] = self.path[0] - len(d.legs)
        if arrived:
            self.path = None
            self.log("arrived, holding")
            if self.status and self.status["status"] == "accepted":
                self.status = dict(self.status, status="done")
        self.watch_gps()
        self.watch_switch()
        off = d.stuck() if self.path else None
        if off is not None:
            why = "it couldn't get to point %d of %d, still %.1f m away" % (self.path[0] - len(d.legs) + 1, self.path[0], off)
            self.log(why, "- holding")
            d.hold()
            self.path_stopped(why)
        while not self.typed.empty():
            try:
                self.typed_line(self.typed.get())
            except ValueError:
                self.log("that isn't a number")
        if not h:
            return
        if self.a.fleet:
            self.report()
        state = None
        if d.name and (d.known or not self.a.fleet) and d.pos and d.fresh() and d.fresh("HEARTBEAT", 5):
            returning = d.mode == d.ap.rtl and d.rtl_by_haris
            state = {"name": d.name, "position": {"lat": d.pos[0], "lng": d.pos[1], "alt": round(d.alt, 1)},
                     "control": "haris" if d.haris_control or (returning and d.armed) else "pilot",
                     "flightState": "landed" if not d.armed else "returning" if d.mode == d.ap.rtl else "flying" if d.airborne else "on the ground",
                     "handovers": d.handovers, "positionAge": round(time.time() - d.seen["GLOBAL_POSITION_INT"], 2),
                     "message": self.message or (("Low battery: the drone is landing by itself, or land it now. HARIS will not fly it on this pack" if d.airborne else "Low battery: fit a fresh pack before the next flight") if d.low_battery else
                                                 "HARIS is flying" if d.haris_control else
                                                 "Came back in %s: switch out of it, then hand over again" % d.mode_name()
                                                 if d.mode == d.ap.haris and not d.taken and d.airborne else
                                                 "Pilot is flying (%s)" % d.mode_name())}
            if d.board:
                state["board"] = d.board
            if d.low_battery:
                state["lowBattery"] = True
                if d.airborne:
                    state["flightState"] = "landing"
            if d.heading is not None:
                state["heading"] = d.heading
            if d.battery is not None:
                state["battery"] = d.battery
            if self.status:
                state["command"] = self.status
            if d.want_channels:
                now = time.time()
                state["remote"] = {"channels": d.channels, "age": round(now - d.channels_seen, 2) if d.channels_seen else None,
                                   "used": d.channels_used(), "throttleMiddle": d.throttle_middle(), "mode": d.mode_name(),
                                   "ready": d.mode in d.ap.still, "notReady": d.not_ready(self.limits),
                                   "asked": self.asked, "refused": self.refused,
                                   "waitsForThrottle": bool(self.off_since and now - self.off_since > SWITCH_HELD and d.throttle_middle() is not True)}
        with h.lock:
            h.state = state
        while not h.commands.empty():
            self.run_command(*h.commands.get())
        while not h.guides.empty():
            self.guide(h.guides.get())
        # HARIS silent while it is flying the drone
        if h.limits and d.haris_control and time.time() - h.last_answer > h.limits.link_loss_s:
            if not self.lost_haris:
                self.lost_haris = True
                self.message = "Lost HARIS: " + h.limits.link_loss_action
                self.log(self.message)
                d.return_home() if h.limits.link_loss_action == "rth" else d.hold()
                self.path_stopped("lost HARIS for %g s" % h.limits.link_loss_s)
        elif self.lost_haris and time.time() - h.last_answer < 1:
            self.lost_haris, self.message = False, ""
            self.log("HARIS is back")

    def run(self):
        def read():
            for line in sys.stdin:
                self.typed.put(line)
            if self.a.fleet:
                self.typed.put("quit")              # fleet.py has gone: don't linger with its serial port
        threading.Thread(target=read, daemon=True).start()
        self.log("listening on", self.a.connect, "(watch only)" if self.a.watch else "")
        if self.haris:
            self.haris.start()
        try:
            while True:
                self.step()
        except KeyboardInterrupt:
            pass
        except PortGone as e:
            # The port went away or stopped taking data. Whoever runs this (fleet.py) opens it afresh
            raise SystemExit("The port %s stopped working (%s). It has to be opened again." % (self.a.connect, str(e) or type(e).__name__))
        if self.drone.haris_control:
            self.drone.hold()
            self.log("LEAVING WHILE IN %s: the drone holds here. The pilot must take over with the mode switch." % self.drone.ap.haris_name)
        if self.haris:
            self.haris.stop.set()
            self.haris.join(3)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--connect", required=True, help="serial port (COM5, /dev/ttyUSB0) or a pymavlink address (tcp:..., udp:...)")
    ap.add_argument("--baud", type=int, default=115200)
    ap.add_argument("--sysid", type=int, help="the drone's MAV_SYSID, if several can be heard (default: the first one heard)")
    ap.add_argument("--server", default="http://localhost:44101")
    ap.add_argument("--key", help="registration key, if the server sets HARIS_VEHICLE_KEY")
    ap.add_argument("--name", help="its name in HARIS (default: the one given in drone_setup.py)")
    ap.add_argument("--model", default="ArduCopter")
    ap.add_argument("--video", help="camera feed URL to announce, e.g. http://${host}:8889/live1/whep")
    ap.add_argument("--watch", action="store_true", help="report to HARIS but never control the drone")
    ap.add_argument("--steps", action="store_true", help="no HARIS: fly small typed moves, to test the link")
    ap.add_argument("--fleet", action="store_true", help="run by fleet.py: join only as a drone that has been set up, and report to it")
    ap.add_argument("--data", default=DATA, help="where drone_setup.py keeps its list of drones")
    ap.add_argument("--radius", type=float, default=15, help="--steps: fence radius in metres round the arming spot")
    ap.add_argument("--max-alt", type=float, default=8, help="--steps: height limit in metres")
    ap.add_argument("--max-speed", type=float, default=1, help="--steps: speed in m/s")
    a = ap.parse_args()
    a.server = a.server.rstrip("/")
    if a.fleet and a.steps:
        ap.error("--fleet and --steps don't go together")
    Adapter(a).run()


if __name__ == "__main__":
    main()

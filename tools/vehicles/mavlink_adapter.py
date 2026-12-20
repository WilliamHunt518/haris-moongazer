#!/usr/bin/env python3
"""Connects one ArduPilot copter to the HARIS vehicle gateway (docs/real-vehicles.md) over MAVLink.

Needs pymavlink (pip install pymavlink). One adapter per drone.

  python tools/vehicles/mavlink_adapter.py --connect COM5                  # mLRS or another telemetry radio
  python tools/vehicles/mavlink_adapter.py --connect tcp:127.0.0.1:5760    # ArduPilot SITL
  python tools/vehicles/mavlink_adapter.py --connect COM5 --steps          # no HARIS: small moves typed by hand
  python tools/vehicles/mavlink_adapter.py --connect COM5 --watch          # only listen, never control

Who flies:
  * The pilot arms, takes off, lands and disarms. This program has no code for any of those.
  * HARIS has control only while the drone is in GUIDED mode, armed and in the air. Type "go" to hand over from LOITER
    (or give GUIDED a position on the mode switch). Nothing else puts the drone in GUIDED.
  * Any other flight mode means the pilot is flying. Moving the mode switch takes control back at once, the current
    target is forgotten, and HARIS gets control again only by another hand-over.
  * Every target is checked here as well as in HARIS: geofence (the whole straight line, not just its end), height and speed.
  * HARIS silent for linkLossSeconds: hold, or return home, as the scenario says.
  * The drone silent: telemetry to HARIS stops, so HARIS shows the link as stale, then lost. What the drone does about a lost
    radio is up to its own failsafe: set FS_GCS_ENABLE on the drone.

Type while it runs:  go | hold | status | quit       and with --steps:  up N | down N | forward N | back N | left N | right N
"""
import argparse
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

M = mavutil.mavlink
METRES_PER_DEGREE = 111320.0
COPTER_MODES = {v: k for k, v in mavutil.mode_mapping_acm.items()}
COPTER_MODES = mavutil.mode_mapping_acm if 4 in mavutil.mode_mapping_acm else COPTER_MODES   # number -> name
GUIDED, RTL = 4, 6
ARDUPILOT = M.MAV_AUTOPILOT_ARDUPILOTMEGA
COPTER_TYPES = (M.MAV_TYPE_QUADROTOR, M.MAV_TYPE_HEXAROTOR, M.MAV_TYPE_OCTOROTOR, M.MAV_TYPE_TRICOPTER, M.MAV_TYPE_COAXIAL)
POSITION_ONLY = 0x0DF8           # SET_POSITION_TARGET type mask: use x, y, z; ignore velocity, acceleration, yaw
HARD_MAX_ALTITUDE, HARD_MAX_SPEED = 120.0, 10.0
AIRBORNE = 1.5                   # metres above take-off; below this HARIS never gets control
RADIO_STALE = 2.5                # seconds without a position: stop reporting to HARIS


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

    def inside(self, p):
        if len(self.polygon) >= 3:
            hit = False
            for (ay, ax), (by, bx) in zip(self.polygon, self.polygon[1:] + self.polygon[:1]):
                if (ay > p[0]) != (by > p[0]) and p[1] < (bx - ax) * (p[0] - ay) / (by - ay) + ax:
                    hit = not hit
            return hit
        return self.centre is not None and dist(self.centre, p) <= self.radius

    def refuse(self, start, end, alt):
        """Why the straight line from start to end at this height is not allowed, or None if it is."""
        if not all(map(math.isfinite, (*end, alt))):
            return "not a number"
        if alt > self.max_alt + 0.01:
            return "above the %g m limit" % self.max_alt
        if alt < self.min_alt - 0.01:
            return "below the %g m minimum" % self.min_alt
        n = max(1, int(dist(start, end)))     # about every metre
        if not all(self.inside((start[0] + (end[0] - start[0]) * i / n, start[1] + (end[1] - start[1]) * i / n)) for i in range(n + 1)):
            return "outside the geofence"
        return None


class Drone:
    """The MAVLink side. Only this class talks to the drone, and only from the main thread."""

    def __init__(self, a, log):
        self.log = log
        self.watch = a.watch
        # source_system must equal the drone's MAV_GCS_SYSID (255 by default), or it ignores us
        self.m = mavutil.mavlink_connection(a.connect, baud=a.baud, source_system=255, source_component=190, autoreconnect=True)
        self.sysid = a.sysid
        self.ready = False
        self.mode, self.armed, self.flying_mode_by_us = None, False, False
        self.pos = self.alt = self.heading = self.battery = None
        self.fix, self.sats, self.hdop, self.ekf = 0, 0, 99.0, None
        self.seen = {"HEARTBEAT": 0.0, "GLOBAL_POSITION_INT": 0.0}
        self.last_beat = self.last_ask = self.last_send = 0.0
        self.legs, self.speed = [], None
        self.rtl_by_haris = False
        self.on_mode = lambda old, new: None
        self.last_text = ""

    # --- listening ---
    def fresh(self, what="GLOBAL_POSITION_INT", limit=RADIO_STALE):
        return time.time() - self.seen[what] < limit

    @property
    def airborne(self):
        return self.armed and self.alt is not None and self.alt >= AIRBORNE

    @property
    def haris_control(self):
        return not self.watch and self.mode == GUIDED and self.airborne and self.fresh() and self.fresh("HEARTBEAT", 5)

    def mode_name(self):
        return COPTER_MODES.get(self.mode, str(self.mode))

    def poll(self, until):
        while True:
            x = self.m.recv_match(blocking=True, timeout=max(0.001, until - time.time()))
            if x:
                self.handle(x)
            if time.time() >= until:
                return

    def handle(self, x):
        t = x.get_type()
        if t == "BAD_DATA" or x.get_srcComponent() != M.MAV_COMP_ID_AUTOPILOT1:
            return                                  # for example the radio's own heartbeat
        if self.sysid is None and t == "HEARTBEAT" and x.autopilot == ARDUPILOT:
            if x.type not in COPTER_TYPES:
                raise SystemExit("This is not a copter (MAV_TYPE %d); this adapter only flies copters" % x.type)
            self.sysid = x.get_srcSystem()
            self.log("found ArduPilot copter, system", self.sysid)
        if x.get_srcSystem() != self.sysid:
            return
        now = time.time()
        if t == "HEARTBEAT":
            self.seen[t] = now
            armed = bool(x.base_mode & M.MAV_MODE_FLAG_SAFETY_ARMED)
            if armed != self.armed:
                self.log("armed" if armed else "disarmed")
            self.armed = armed
            if x.custom_mode != self.mode:
                old, self.mode = self.mode, x.custom_mode
                self.log("mode:", self.mode_name())
                if self.mode != GUIDED:
                    self.legs = []                  # the pilot (or a failsafe) has it: forget the target for good
                if self.mode != RTL:
                    self.rtl_by_haris = False
                self.on_mode(old, self.mode)
        elif t == "GLOBAL_POSITION_INT":
            if x.lat or x.lon:
                self.seen[t] = now
                self.pos, self.alt = (x.lat / 1e7, x.lon / 1e7), x.relative_alt / 1000.0
            if x.hdg != 65535:
                self.heading = x.hdg / 100.0
        elif t == "SYS_STATUS":
            self.battery = x.battery_remaining / 100.0 if x.battery_remaining >= 0 else None
        elif t == "GPS_RAW_INT":
            self.fix, self.sats, self.hdop = x.fix_type, x.satellites_visible, x.eph / 100.0 if x.eph != 65535 else 99.0
        elif t == "EKF_STATUS_REPORT":
            self.ekf = x.flags
        elif t == "STATUSTEXT":
            self.last_text = x.text
            self.log("drone says:", x.text)

    # --- talking ---
    def command(self, cmd, *params):
        p = list(params) + [0] * (7 - len(params))
        self.m.mav.command_long_send(self.sysid, 1, cmd, 0, *p)

    def tick(self):
        """Keep-alive, telemetry requests, and the current target."""
        now = time.time()
        if now - self.last_beat >= 1:
            self.last_beat = now
            self.m.mav.heartbeat_send(M.MAV_TYPE_GCS, M.MAV_AUTOPILOT_INVALID, 0, 0, 0)
        if self.sysid is None:
            return
        # Modest rates, because the radio link is slow. Asked again when the drone has restarted or a request was lost.
        if now - self.last_ask > (30 if self.fresh() else 3):
            self.last_ask = now
            for msg, hz in ((M.MAVLINK_MSG_ID_GLOBAL_POSITION_INT, 4), (M.MAVLINK_MSG_ID_SYS_STATUS, 0.5),
                            (M.MAVLINK_MSG_ID_GPS_RAW_INT, 1), (M.MAVLINK_MSG_ID_EKF_STATUS_REPORT, 1)):
                self.command(M.MAV_CMD_SET_MESSAGE_INTERVAL, msg, 1e6 / hz)
        if self.legs and self.haris_control and now - self.last_send >= 1:
            self.send_leg()                         # targets have no acknowledgement, so repeat them

    def send_leg(self):
        (lat, lng), alt = self.legs[0]
        self.last_send = time.time()
        self.m.mav.set_position_target_global_int_send(0, self.sysid, 1, M.MAV_FRAME_GLOBAL_RELATIVE_ALT_INT, POSITION_ONLY,
                                                       int(lat * 1e7), int(lng * 1e7), alt, 0, 0, 0, 0, 0, 0, 0, 0)

    def fly(self, points, speed):
        """Height first, then across, so it never cuts diagonally through something it should have climbed over."""
        self.legs, at, alt = [], self.pos, self.alt
        for p, z in points:
            if abs(z - alt) > 0.7:
                self.legs.append((at, z))
            self.legs.append((p, z))
            at, alt = p, z
        self.command(M.MAV_CMD_DO_CHANGE_SPEED, 1, speed, -1)
        self.send_leg()

    def progress(self, radius):
        """Moves on to the next leg when this one is reached. True once, when the last one is."""
        if not (self.legs and self.haris_control):
            return False
        p, z = self.legs[0]
        if dist(self.pos, p) > radius or abs(self.alt - z) > 0.7:
            return False
        if len(self.legs) == 1:
            self.legs = []                          # GUIDED keeps holding at the last target
            return True
        self.legs.pop(0)
        self.send_leg()
        return False

    def hold(self):
        self.legs = []
        if self.haris_control:
            self.legs = [(self.pos, self.alt)]
            self.send_leg()

    def return_home(self):
        self.rtl_by_haris = True
        self.legs = []
        self.command(M.MAV_CMD_NAV_RETURN_TO_LAUNCH)

    def not_ready(self, limits):
        """Why HARIS must not take control now, or None."""
        good_ekf = self.ekf is not None and self.ekf & M.EKF_POS_HORIZ_ABS and not self.ekf & M.EKF_CONST_POS_MODE
        for bad, why in ((self.watch, "this is --watch"), (not self.fresh(), "no recent position from the drone"),
                         (not self.armed, "not armed: the pilot arms and takes off"),
                         (not self.airborne, "not in the air: the pilot takes off first (at least %g m)" % AIRBORNE),
                         (self.fix < 3 or self.sats < 8 or self.hdop > 1.5,
                          "GPS not good enough (%d satellites, HDOP %.1f)" % (self.sats, self.hdop)),
                         (not good_ekf, "the drone has no reliable position estimate")):
            if bad:
                return why
        if limits is None:
            return "no limits yet: HARIS has not answered"
        if not limits.inside(self.pos):
            return "outside the geofence"
        if self.alt > limits.max_alt:
            return "above the %g m limit" % limits.max_alt
        return None

    def hand_over(self, limits):
        why = self.not_ready(limits) or (None if self.mode == 5 else "switch to LOITER first, so it is already holding still")
        if why:
            return self.log("NOT handed over:", why)
        self.log("handing over: asking for GUIDED. Move the mode switch to take it back.")
        self.command(M.MAV_CMD_DO_SET_MODE, M.MAV_MODE_FLAG_CUSTOM_MODE_ENABLED, GUIDED)


class Haris(threading.Thread):
    """The HTTP side, on its own thread so that a slow server never delays the drone."""

    def __init__(self, a, log):
        super().__init__(daemon=True)
        self.a, self.log = a, log
        self.lock = threading.Lock()
        self.state = None                   # what to report, or None while the drone is silent
        self.commands = queue.Queue()
        self.limits = None
        self.last_answer = time.time()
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
                    r = self.http("POST", "/vehicles", dict(s, protocol=1, platform="mavlink", model=self.a.model, name=self.a.name,
                                                            **({"key": self.a.key} if self.a.key else {}),
                                                            **({"video": {"kind": "whep", "src": self.a.video}} if self.a.video else {})))
                    self.id, self.token, self.limits = r["id"], r["token"], Limits(r["limits"])
                    self.log("HARIS registered it as", self.id, json.dumps(r["limits"]))
                r = self.http("POST", "/vehicles/%s/telemetry" % self.id, s)
                self.last_answer, waited = time.time(), False
                if r.get("command"):
                    # paired with the control state HARIS had just been told when it gave this answer
                    self.commands.put((self.id, s["control"], r["command"]))
            except urllib.error.HTTPError as e:
                if e.code == 404:
                    self.id = None                  # a new mission was loaded
                else:
                    self.log("HARIS refused:", e.code, e.read().decode(errors="replace")[:200])
                    self.stop.wait(3)
            except (OSError, ValueError, KeyError) as e:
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
        self.message = ""
        self.lost_haris = False

    def log(self, *m):
        print("[%6.1f]" % (time.time() - self.t0), *m, flush=True)

    @property
    def limits(self):
        return self.step_limits if self.a.steps else self.haris.limits

    def mode_changed(self, old, new):
        if old == GUIDED and not (new == RTL and self.drone.rtl_by_haris):
            self.log("PILOT HAS CONTROL")
            if self.status and self.status["status"] == "accepted":
                self.status = dict(self.status, status="failed", reason="pilot took over")
        elif new == GUIDED:
            why = self.drone.not_ready(self.limits)
            if why:
                self.log("in GUIDED but HARIS will not fly it:", why)
            else:
                self.log("HARIS HAS CONTROL")
                self.drone.hold()

    def run_command(self, vehicle, control, c):
        key = (vehicle, c.get("id"))
        if key == self.seen_id:
            return
        d = self.drone
        if control != "haris" or not d.haris_control:
            # Not ours to fly: skip it. HARIS sends a fresh command when control comes back.
            if control != "haris":
                self.seen_id = key
            return
        self.seen_id = key
        kind, why = c.get("type"), d.not_ready(self.limits)
        points = []
        if why is None and kind == "mission":
            at = d.pos
            for w in c.get("waypoints", []):
                p, z = (float(w["lat"]), float(w["lng"])), float(w.get("alt", d.alt))
                why = self.limits.refuse(at, p, z)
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
            d.fly(points, min(self.limits.max_speed, float(c.get("speed", self.limits.max_speed))))
        elif kind == "hold":
            d.hold()
            self.status["status"] = "done"
        elif kind == "rth":
            d.return_home()
        else:
            d.hold()
            self.status.update(status="rejected", reason="unknown command")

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
            return d.hand_over(self.limits)
        if w[0] == "hold":
            d.hold()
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
        if d.progress(self.limits.arrival if self.limits else 1.5):
            self.log("arrived, holding")
            if self.status and self.status["status"] == "accepted":
                self.status = dict(self.status, status="done")
        while not self.typed.empty():
            try:
                self.typed_line(self.typed.get())
            except ValueError:
                self.log("that isn't a number")
        if not h:
            return
        state = None
        if d.pos and d.fresh() and d.fresh("HEARTBEAT", 5):
            returning = d.mode == RTL and d.rtl_by_haris
            state = {"position": {"lat": d.pos[0], "lng": d.pos[1], "alt": round(d.alt, 1)},
                     "control": "haris" if d.haris_control or (returning and d.armed) else "pilot",
                     "flightState": "landed" if not d.armed else "returning" if d.mode == RTL else "flying" if d.airborne else "on the ground",
                     "message": self.message or ("Pilot is flying (%s)" % d.mode_name() if not d.haris_control else "HARIS is flying")}
            if d.heading is not None:
                state["heading"] = d.heading
            if d.battery is not None:
                state["battery"] = d.battery
            if self.status:
                state["command"] = self.status
        with h.lock:
            h.state = state
        while not h.commands.empty():
            self.run_command(*h.commands.get())
        # HARIS silent while it is flying the drone
        if h.limits and d.haris_control and time.time() - h.last_answer > h.limits.link_loss_s:
            if not self.lost_haris:
                self.lost_haris = True
                self.message = "Lost HARIS: " + h.limits.link_loss_action
                self.log(self.message)
                d.return_home() if h.limits.link_loss_action == "rth" else d.hold()
        elif self.lost_haris and time.time() - h.last_answer < 1:
            self.lost_haris, self.message = False, ""
            self.log("HARIS is back")

    def run(self):
        def read():
            for line in sys.stdin:
                self.typed.put(line)
        threading.Thread(target=read, daemon=True).start()
        self.log("listening on", self.a.connect, "(watch only)" if self.a.watch else "")
        if self.haris:
            self.haris.start()
        try:
            while True:
                self.step()
        except KeyboardInterrupt:
            pass
        if self.drone.haris_control:
            self.drone.hold()
            self.log("LEAVING WHILE IN GUIDED: the drone holds here. The pilot must take over with the mode switch.")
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
    ap.add_argument("--name", default="ArduPilot drone")
    ap.add_argument("--model", default="ArduCopter")
    ap.add_argument("--video", help="camera feed URL to announce, e.g. http://${host}:8889/live1/whep")
    ap.add_argument("--watch", action="store_true", help="report to HARIS but never control the drone")
    ap.add_argument("--steps", action="store_true", help="no HARIS: fly small typed moves, to test the link")
    ap.add_argument("--radius", type=float, default=15, help="--steps: fence radius in metres round the arming spot")
    ap.add_argument("--max-alt", type=float, default=8, help="--steps: height limit in metres")
    ap.add_argument("--max-speed", type=float, default=1, help="--steps: speed in m/s")
    a = ap.parse_args()
    a.server = a.server.rstrip("/")
    Adapter(a).run()


if __name__ == "__main__":
    main()

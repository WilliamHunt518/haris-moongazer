#!/usr/bin/env python3
"""Connects one Crazyflie (Bitcraze) to the HARIS vehicle gateway (docs/real-vehicles.md).

Needs cflib (pip install cflib; for the simulator, cflib from source). One adapter per Crazyflie. The Crazyflie must know
where it is (Lighthouse, Loco, a motion-capture system or the Flow deck), because HARIS sends positions.

  python tools/vehicles/crazyflie_adapter.py --uri radio://0/80/2M/E7E7E7E7E7 --origin 50.9290,-1.4088 --scale 25
  python tools/vehicles/crazyflie_adapter.py --uri udp://127.0.0.1:19850 --origin 50.9290,-1.4088     # CrazySim

Positions: a Crazyflie flies in metres from its own origin, and HARIS in latitude and longitude. --origin is the map point
of the Crazyflie's (0, 0), --x-bearing the compass direction of its +x axis (+y is 90 degrees to the left), and --scale
how many map metres one Crazyflie metre stands for. With --scale 25, a 4 m room plays a 100 m field: every distance,
height and speed HARIS sees is the real one times 25, and every target HARIS sends is divided by 25.

Who flies:
  * The person running this program takes off ("takeoff"), lands ("land") and can take control back at any time ("hold"
    hovers where it is and ignores HARIS). HARIS never takes off or lands it.
  * HARIS has control only after "go", and only while the Crazyflie is in the air.
  * Every target is checked here as well as in HARIS: geofence (the whole straight line) and the --arena box.
  * HARIS silent for linkLossSeconds: hover, or return over the take-off point and land, as the scenario says.
  * The Crazyflie silent: telemetry to HARIS stops, so HARIS shows the link as stale, then lost.

Type while it runs:  takeoff | go | hold | land | status | quit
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
import warnings

try:
    import cflib.crtp
    from cflib.crazyflie import Crazyflie
    from cflib.crazyflie.log import LogConfig
except ImportError:
    sys.exit("This needs cflib: pip install cflib")

METRES_PER_DEGREE = 111320.0
HARD_MAX_SPEED = 15.0
LOG_VARS = ("stateEstimate.x", "stateEstimate.y", "stateEstimate.z", "stateEstimate.yaw", "pm.vbat")


def dist(a, b):
    return math.hypot((b[0] - a[0]) * METRES_PER_DEGREE,
                      (b[1] - a[1]) * METRES_PER_DEGREE * math.cos(math.radians((a[0] + b[0]) / 2)))


class Frame:
    """Crazyflie metres <-> map latitude and longitude."""

    def __init__(self, origin, bearing, scale):
        self.lat0, self.lng0 = origin
        self.th, self.s = math.radians(bearing), scale

    def to_map(self, x, y):
        north = self.s * (x * math.cos(self.th) + y * math.sin(self.th))
        east = self.s * (x * math.sin(self.th) - y * math.cos(self.th))
        return (self.lat0 + north / METRES_PER_DEGREE,
                self.lng0 + east / (METRES_PER_DEGREE * math.cos(math.radians(self.lat0))))

    def to_cf(self, lat, lng):
        north = (lat - self.lat0) * METRES_PER_DEGREE
        east = (lng - self.lng0) * METRES_PER_DEGREE * math.cos(math.radians(self.lat0))
        return ((north * math.cos(self.th) + east * math.sin(self.th)) / self.s,
                (north * math.sin(self.th) - east * math.cos(self.th)) / self.s)

    def heading(self, yaw_deg):
        """Compass heading of a Crazyflie yaw (degrees, anticlockwise from +x)."""
        return (math.degrees(self.th) - yaw_deg) % 360


class Limits:
    """The scenario's realVehicles block as the gateway sends it (in map metres), checked again on this side."""

    def __init__(self, d):
        self.max_speed = min(HARD_MAX_SPEED, float(d.get("maxSpeed", 5)))
        self.cruise = float(d.get("cruiseAltitude", 25))
        self.arrival = float(d.get("arrivalRadius", 4))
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


class Drone:
    """The cflib side. Commands go out from the main thread; the log arrives on cflib's thread."""

    def __init__(self, a, log):
        self.a, self.log = a, log
        self.cf = Crazyflie(rw_cache=a.cache)
        self.lock = threading.Lock()
        self.v, self.t_log = {}, 0.0
        self.connected = self.flying = self.haris = False
        self.legs, self.speed, self.target, self.reached = [], 1.0, None, True
        self.home, self.yaw0 = (0.0, 0.0), 0.0
        self.cf.fully_connected.add_callback(self._connected)
        self.cf.connection_failed.add_callback(lambda uri, msg: self._lost("connection failed: %s" % msg))
        self.cf.connection_lost.add_callback(lambda uri, msg: self._lost("connection lost: %s" % msg))
        self.cf.disconnected.add_callback(lambda uri: self._lost("disconnected"))

    def open(self):
        self.cf.open_link(self.a.uri)

    def close(self):
        self.cf.close_link()

    def _connected(self, uri):
        lg = LogConfig("haris", 100)
        for name in LOG_VARS:
            lg.add_variable(name, "float")
        self.cf.log.add_config(lg)
        lg.data_received_cb.add_callback(self._data)
        lg.start()
        self.connected = True
        self.log("connected to", uri)

    def _lost(self, why):
        if self.connected:
            self.log("CRAZYFLIE", why)
        self.connected = self.haris = False

    def _data(self, t, d, conf):
        with self.lock:
            self.v.update(d)
            self.t_log = time.time()

    def fresh(self):
        return self.connected and time.time() - self.t_log < 1.0

    @property
    def xyz(self):
        with self.lock:
            return tuple(self.v.get("stateEstimate." + k, 0.0) for k in "xyz")

    @property
    def yaw(self):
        with self.lock:
            return self.v.get("stateEstimate.yaw", 0.0)

    @property
    def battery(self):
        with self.lock:
            v = self.v.get("pm.vbat")
        return None if v is None else round(max(0.0, min(1.0, (v - 3.0) / 1.2)), 2)

    def takeoff(self, height):
        x, y, _ = self.xyz
        self.home, self.yaw0 = (x, y), math.radians(self.yaw)
        with warnings.catch_warnings():         # older firmware (the simulator's included) only knows the platform call
            warnings.simplefilter("ignore")
            self.cf.platform.send_arming_request(True)
        time.sleep(1.0)                         # the supervisor ignores a take-off sent before it has armed
        self.cf.high_level_commander.takeoff(height, max(1.0, height / 0.5))
        self.flying, self.legs, self.target, self.reached = True, [], (x, y, height), True

    def land(self):
        self.haris, self.legs = False, []
        self.cf.high_level_commander.land(0.0, max(1.0, self.xyz[2] / 0.4))
        self.flying = False

    def goto(self, x, y, z, speed):
        cx, cy, cz = self.xyz
        d = math.dist((cx, cy, cz), (x, y, z))
        # Keep the take-off heading: Crazyflies normally fly without turning, and swinging the yaw across
        # +-180 degrees on every leg upset the simulated one's estimator.
        self.cf.high_level_commander.go_to(x, y, z, self.yaw0, max(0.3, d / max(0.05, speed)))
        self.target, self.reached = (x, y, z), False

    def fly(self, points, speed):
        self.legs, self.speed = list(points), speed
        self.goto(*self.legs.pop(0), speed)

    def hold(self):
        self.legs = []
        x, y, z = self.xyz
        if self.flying:
            self.cf.high_level_commander.go_to(x, y, max(z, 0.2), self.yaw0, 0.5)
        self.target, self.reached = (x, y, z), True

    def return_home(self, height):
        self.legs = []
        self.goto(self.home[0], self.home[1], height, self.speed)
        self.legs = ["land"]

    def progress(self, radius):
        """True once, when the last leg is reached."""
        if self.reached or not self.target:
            return False
        if math.dist(self.xyz, self.target) > radius:
            return False
        if self.legs:
            nxt = self.legs.pop(0)
            if nxt == "land":
                self.land()
                self.reached = True
                return True
            self.goto(*nxt, self.speed)
            return False
        self.reached = True
        return True


class Haris(threading.Thread):
    """The HTTP side, on its own thread so that a slow server never delays the Crazyflie."""

    def __init__(self, a, log):
        super().__init__(daemon=True)
        self.a, self.log = a, log
        self.lock = threading.Lock()
        self.state = None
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
                    r = self.http("POST", "/vehicles", dict(s, protocol=1, platform="crazyflie", model=self.a.model, name=self.a.name,
                                                            **({"key": self.a.key} if self.a.key else {})))
                    self.id, self.token, self.limits = r["id"], r["token"], Limits(r["limits"])
                    self.log("HARIS registered it as", self.id, json.dumps(r["limits"]))
                r = self.http("POST", "/vehicles/%s/telemetry" % self.id, s)
                self.last_answer, waited = time.time(), False
                if r.get("command"):
                    self.commands.put((self.id, s["control"], r["command"]))
            except urllib.error.HTTPError as e:
                if e.code == 404:
                    self.id = None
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
        self.frame = Frame(a.origin, a.x_bearing, a.scale)
        self.drone = Drone(a, self.log)
        self.haris = Haris(a, self.log)
        self.typed = queue.Queue()
        self.seen_id = None
        self.status = None
        self.message = ""
        self.lost_haris = False
        self.panel_status = {}
        if a.panel:
            from crazyflie_panel import Panel
            Panel(self.drone.cf, a.panel, a.name, lambda: self.panel_status)
            self.log("panel on http://localhost:%d" % a.panel)

    def log(self, *m):
        print("[%6.1f]" % (time.time() - self.t0), *m, flush=True)

    @property
    def height(self):
        """Flying height in Crazyflie metres: --height, or the scenario's cruise altitude scaled down."""
        h = self.a.height or (self.haris.limits.cruise / self.a.scale if self.haris.limits else 1.0)
        return max(0.3, min(self.a.arena[2], h))

    def in_arena(self, x, y):
        return abs(x) <= self.a.arena[0] and abs(y) <= self.a.arena[1]

    def refuse(self, start, end):
        """Why the straight line between two map points is not allowed, or None."""
        lim = self.haris.limits
        n = max(1, int(dist(start, end) / max(0.5, self.a.scale * 0.05)))
        for i in range(n + 1):
            p = (start[0] + (end[0] - start[0]) * i / n, start[1] + (end[1] - start[1]) * i / n)
            if not lim.inside(p):
                return "outside the geofence"
            if not self.in_arena(*self.frame.to_cf(*p)):
                return "outside the Crazyflie's arena"
        return None

    def run_command(self, vehicle, control, c):
        key = (vehicle, c.get("id"))
        if key == self.seen_id:
            return
        d = self.drone
        if control != "haris" or not d.haris:
            if control != "haris":
                self.seen_id = key
            return
        self.seen_id = key
        kind, why, points = c.get("type"), None, []
        if kind == "mission":
            x, y, _ = d.xyz
            at = self.frame.to_map(x, y)
            for w in c.get("waypoints", []):
                p = (float(w["lat"]), float(w["lng"]))
                if not all(map(math.isfinite, p)):
                    why = "not a number"
                why = why or self.refuse(at, p)
                if why:
                    break
                points.append((*self.frame.to_cf(*p), self.height))
                at = p
            if not why and not points:
                why = "no waypoints"
            if why:
                d.hold()
                self.status, self.message = {"id": c["id"], "status": "rejected", "reason": why}, "Refused: " + why
                return self.log("command", c["id"], "REFUSED:", why, "- holding")
        self.message = ""
        self.status = {"id": c["id"], "status": "accepted", "reason": ""}
        self.log("command", c["id"], kind, "%d waypoints" % len(points) if points else "")
        lim = self.haris.limits
        speed = min(self.a.max_speed, min(lim.max_speed, float(c.get("speed", lim.max_speed))) / self.a.scale)
        if kind == "mission":
            d.fly(points, speed)
        elif kind == "hold":
            d.hold()
            self.status["status"] = "done"
        elif kind == "rth":
            d.speed = speed
            d.return_home(self.height)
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
            x, y, z = d.xyz
            return self.log("connected %s, flying %s, x %.2f y %.2f z %.2f m, battery %s, control: %s" % (
                d.connected, d.flying, x, y, z, d.battery, "HARIS" if d.haris else "pilot"))
        if not d.fresh():
            return self.log("NOT done: no position from the Crazyflie")
        if w[0] == "takeoff":
            if d.flying:
                return self.log("already flying")
            h = float(w[1]) if len(w) > 1 else self.height
            if not 0.2 <= h <= self.a.arena[2]:
                return self.log("NOT taking off: height must be 0.2 to %g m" % self.a.arena[2])
            self.log("taking off to %.2f m" % h)
            return d.takeoff(h)
        if w[0] == "go":
            if not d.flying:
                return self.log("NOT handed over: take off first")
            if not self.haris.limits:
                return self.log("NOT handed over: not registered with HARIS yet")
            d.haris = True
            d.hold()
            return self.log("HARIS HAS CONTROL")
        if w[0] == "hold":
            if d.haris and self.status and self.status["status"] == "accepted":
                self.status = dict(self.status, status="failed", reason="pilot took over")
            d.haris = False
            d.hold()
            return self.log("PILOT HAS CONTROL: hovering here")
        if w[0] == "land":
            self.log("landing")
            return d.land()
        self.log("didn't understand:", line.strip())

    def step(self):
        d, h = self.drone, self.haris
        time.sleep(0.05)
        radius = max(0.08, (h.limits.arrival if h.limits else 1.0) / self.a.scale * 0.5)
        if d.progress(radius):
            self.log("arrived" if d.flying else "home, landed")
            if self.status and self.status["status"] == "accepted":
                self.status = dict(self.status, status="done")
        while not self.typed.empty():
            try:
                self.typed_line(self.typed.get())
            except ValueError:
                self.log("that isn't a number")
        state = None
        if d.fresh():
            x, y, z = d.xyz
            lat, lng = self.frame.to_map(x, y)
            state = {"position": {"lat": lat, "lng": lng, "alt": round(z * self.a.scale, 1)},
                     "heading": round(self.frame.heading(d.yaw), 1),
                     "control": "haris" if d.haris else "pilot",
                     "flightState": "flying" if d.flying and z > 0.1 else "landed",
                     "message": self.message or ("HARIS is flying" if d.haris else "Pilot has control")
                     + " (Crazyflie, 1 m = %g m on the map)" % self.a.scale}
            if d.battery is not None:
                state["battery"] = d.battery
            if self.status:
                state["command"] = self.status
            self.panel_status = {"control": state["control"], "flightState": state["flightState"], "lat": lat, "lng": lng, "scale": self.a.scale}
        with h.lock:
            h.state = state
        while not h.commands.empty():
            self.run_command(*h.commands.get())
        if h.limits and d.haris and time.time() - h.last_answer > h.limits.link_loss_s:
            if not self.lost_haris:
                self.lost_haris = True
                self.message = "Lost HARIS: " + h.limits.link_loss_action
                self.log(self.message)
                d.return_home(self.height) if h.limits.link_loss_action == "rth" else d.hold()
        elif self.lost_haris and time.time() - h.last_answer < 1:
            self.lost_haris, self.message = False, ""
            self.log("HARIS is back")

    def run(self):
        def read():
            for line in sys.stdin:
                self.typed.put(line)
        threading.Thread(target=read, daemon=True).start()
        cflib.crtp.init_drivers()
        self.log("connecting to", self.a.uri)
        self.drone.open()
        self.haris.start()
        try:
            while True:
                self.step()
        except KeyboardInterrupt:
            pass
        if self.drone.flying:
            self.drone.haris = False
            self.drone.hold()
            self.log("LEAVING WHILE FLYING: the Crazyflie hovers here. Land it from another client.")
        self.haris.stop.set()
        self.haris.join(3)
        self.drone.close()


def pair(s, n):
    v = tuple(float(x) for x in s.split(","))
    if len(v) != n:
        raise argparse.ArgumentTypeError("needs %d numbers separated by commas" % n)
    return v


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--uri", required=True, help="cflib URI: radio://0/80/2M/E7E7E7E7E7, or udp://127.0.0.1:19850 for CrazySim")
    ap.add_argument("--origin", required=True, type=lambda s: pair(s, 2), help="lat,lng of the Crazyflie's (0, 0)")
    ap.add_argument("--x-bearing", type=float, default=0, help="compass direction of the Crazyflie's +x axis (default 0, north)")
    ap.add_argument("--scale", type=float, default=1, help="map metres per Crazyflie metre (default 1)")
    ap.add_argument("--arena", type=lambda s: pair(s, 3), default=(2.0, 2.0, 1.5),
                    help="half-width x, half-width y and height of the flying box in metres (default 2,2,1.5)")
    ap.add_argument("--height", type=float, help="flying height in metres (default: the scenario's cruise altitude / scale)")
    ap.add_argument("--max-speed", type=float, default=1.0, help="Crazyflie speed cap in m/s (default 1)")
    ap.add_argument("--server", default="http://localhost:44101")
    ap.add_argument("--key", help="registration key, if the server sets HARIS_VEHICLE_KEY")
    ap.add_argument("--name", default="Crazyflie")
    ap.add_argument("--model", default="Crazyflie 2.1")
    ap.add_argument("--panel", type=int, help="serve a live page of everything the Crazyflie reports on this port")
    ap.add_argument("--cache", default=None, help="folder for cflib's parameter cache (faster reconnects)")
    a = ap.parse_args()
    a.server = a.server.rstrip("/")
    if a.scale <= 0:
        ap.error("--scale must be more than 0")
    Adapter(a).run()


if __name__ == "__main__":
    main()

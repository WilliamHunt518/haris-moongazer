"""One simulated flight for check_flights.py: HARIS, a real ArduCopter in its simulator (SITL), the adapter between them, and a pilot.

Everything is what flies for real except the airframe: the server, mavlink_adapter.py, ArduPilot's own flight code and the
settings in drone_profile.json. The pilot is a remote with sticks and switches. Its signal goes straight into the simulated
receiver, not over MAVLink, so that freezing the adapter is a lost laptop link and nothing else.

Positions are metres (north, east, up) from the take-off spot, which is a made-up one.
"""
import json
import math
import os
import select
import signal
import socket
import struct
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request
from pathlib import Path

os.environ.setdefault("MAVLINK20", "1")
from pymavlink import mavutil

M = mavutil.mavlink
HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
from find_java import find_java

SERVER = HERE.parent.parent / "server"
HOME = (51.5, -0.12)
METRES = 111320.0
ACROSS = METRES * math.cos(math.radians(HOME[0]))
FENCE, TOP, CRUISE, SPEED = 25, 20, 5, 2          # the mission's: inside the drone's own 30 m and 25 m

# The remote, as on Will's drones: SF arms, SG chooses the mode, SD is HARIS's. SITL's sticks are the first four channels.
ROLL, PITCH, THROTTLE, YAW, SF, SG, SD = 0, 1, 2, 3, 4, 7, 8
STABILIZE, ALT_HOLD, LOITER = 1000, 1500, 2000    # SG
RECORD, MIDDLE, FLY = 1000, 1500, 2000            # SD
MIDDLE_STICK = 1500
BOOT_SPEED = 5                                    # until it has GPS and has settled, nobody needs to watch in real time
SETTLED = 48                                      # seconds on the drone's own clock


# What the simulator needs besides the profile. RC5_OPTION 153 is arm/disarm on a switch
EXTRA = {"RC5_OPTION": 153, "RC7_OPTION": 0, "SIM_RC_FAIL": 0, "BATT_LOW_VOLT": 10.5, "BATT_LOW_TIMER": 5, "LOG_DISARMED": 0}


class Failed(Exception):
    """Something that has to hold before the flight can go on didn't."""


def place(north, east):
    return {"lat": HOME[0] + north / METRES, "lng": HOME[1] + east / ACROSS}


def off_line(p, line):
    """How far point p is from a line through points."""
    best = math.inf
    for a, b in zip(line, line[1:]):
        d = [y - x for x, y in zip(a, b)]
        along = sum(x * x for x in d) or 1e-9
        f = max(0, min(1, sum((x - y) * z for x, y, z in zip(p, a, d)) / along))
        best = min(best, math.dist(p, [x + f * z for x, z in zip(a, d)]))
    return best


class Radio(threading.Thread):
    """The radio link between the drone and the laptop, which can go silent one way or the other, or hold messages back."""

    def __init__(self, laptop, drone):
        super().__init__(daemon=True)
        self.laptop = ("127.0.0.1", laptop)     # where the adapter listens
        self.near, self.far = (socket.socket(socket.AF_INET, socket.SOCK_DGRAM) for _ in range(2))
        self.far.bind(("127.0.0.1", drone))     # where the drone sends
        self.drone = None
        self.up = self.down = True              # laptop to drone, drone to laptop
        self.late = None                        # a list while messages to the drone are held back
        self.running = True

    def run(self):
        while self.running:
            for s in select.select([self.near, self.far], [], [], 0.5)[0]:
                try:
                    data, sender = s.recvfrom(4096)
                    if s is self.far:
                        self.drone = sender
                        if self.down:
                            self.near.sendto(data, self.laptop)
                    elif self.late is not None:
                        self.late.append(data)
                    elif self.up and self.drone:
                        self.far.sendto(data, self.drone)
                except OSError:
                    pass                        # nobody there just now: a radio doesn't mind

    def release(self):
        late, self.late = self.late, None
        for data in late:
            self.far.sendto(data, self.drone)


class Flight:
    def __init__(self, sitl, defaults, folder, n, leader=None):
        """leader: another flight, whose HARIS and mission this one joins with a drone and a pilot of its own."""
        self.sitl, self.defaults, self.folder, self.n, self.leader = sitl, defaults, Path(folder), n, leader
        self.port = leader.port if leader else 45200 + n
        self.home = place(0, 10 if leader else 0)
        self.failed, self.passed = [], 0
        self.t0 = time.time()
        self.running, self.vehicle = True, None
        self.mode, self.armed, self.at, self.speed, self.heading, self.said = None, False, None, 0.0, 0.0, []
        self.modes, self.track, self.clock = [], [], 0.0
        self.rc = [1500, 1500, 1000, 1500, 1000, 1500, 1000, LOITER, MIDDLE] + [1500] * 7
        self.slowest, self.freeze_ok = 0.0, False
        self.processes = {}

    # --- saying and checking ---
    def log(self, *words):
        print("[%5.1f]%s" % (time.time() - self.t0, " (second)" if self.leader else ""), *words, flush=True)

    def check(self, what, ok, seen=""):
        self.log("  ok  " if ok else " FAIL ", what, "" if ok or seen == "" else "-- saw: %s" % (seen,))
        if ok:
            self.passed += 1
        else:
            self.failed.append(what)
        return ok

    def need(self, what, ok, seen=""):
        if not self.check(what, ok, seen):
            raise Failed(what)

    def until(self, condition, seconds):
        """Waits for it; how long that took, or None."""
        t = time.time()
        while time.time() - t < seconds:
            if condition():
                return time.time() - t
            time.sleep(0.05)
        return None

    # --- starting and stopping ---
    def start(self, name, command, cwd=None, **more):
        self.processes[name] = subprocess.Popen([str(c) for c in command], cwd=cwd or self.folder, stdin=subprocess.PIPE,
                                                stdout=open(self.folder / (name + ".log"), "ab"), stderr=subprocess.STDOUT, start_new_session=True, **more)

    def __enter__(self):
        try:
            self.begin()
        except BaseException:
            self.stop()
            raise
        return self

    def begin(self):
        self.folder.mkdir(parents=True, exist_ok=True)
        settings = {s["param"]: s["value"] for s in json.loads((HERE / "drone_profile.json").read_text())["settings"]}
        settings.update(EXTRA)
        (self.folder / "drone.parm").write_text("".join("%s %s\n" % x for x in settings.items()))
        (SERVER / "log").mkdir(exist_ok=True)
        if not self.leader:
            self.start_server()
        self.radio = Radio(14600 + self.n, 14800 + self.n)
        self.radio.start()
        self.start_drone()
        threading.Thread(target=self.send_remote, daemon=True).start()
        self.need("HARIS answers", self.until(lambda: self.http("GET", "mission", quiet=True) is not None, 60) is not None)
        if not self.leader:
            self.post("mission/start", {})
            self.post("mission/hub", place(0, 0))
            self.limits()
        self.start_adapter()
        threading.Thread(target=self.listen, daemon=True).start()
        self.need("the drone has joined the mission", self.until(lambda: self.view().get("link") == "ok", 90) is not None, self.view())
        self.vehicle = self.view()["id"]
        threading.Thread(target=self.poll, daemon=True).start()

    def start_drone(self):
        """Its battery is connected. The adapter's link is UDP: like a radio, it carries on when either end goes away."""
        self.start("sitl", [self.sitl, "--model", "quad", "-I%d" % self.n, "--speedup", BOOT_SPEED, "--home", "%f,%f,20,0" % tuple(self.home.values()),
                            "--serial0", "udpclient:127.0.0.1:%d" % (14800 + self.n), "--defaults", "%s,%s" % (self.defaults, self.folder / "drone.parm")])
        self.clock, self.at, self.armed, self.mode = 0.0, None, False, None
        self.drone = self.connect()

    def change_pack(self, volts=12.6):
        """The pilot disconnects the battery and connects another: 12.6 V is a full one. The drone starts with the same settings."""
        self.signal("sitl", signal.SIGKILL)
        self.processes["sitl"].wait()
        self.drone.close()
        self.log("(the drone is switched off, and on again with a pack at %g V)" % volts)
        (self.folder / "eeprom.bin").unlink()   # where the simulator kept the last pack's voltage
        with open(self.folder / "drone.parm", "a") as settings:
            settings.write("SIM_BATT_VOLTAGE %g\n" % volts)
        time.sleep(2)
        self.start_drone()
        self.set("SIM_SPEEDUP", BOOT_SPEED)

    def connect(self):
        until = time.time() + 30
        while True:
            try:
                # Not 255: the drone must not take this for the laptop, whose silence is a failsafe
                return mavutil.mavlink_connection("tcp:127.0.0.1:%d" % (5762 + 10 * self.n), source_system=200)
            except OSError:
                if time.time() > until:
                    raise
                time.sleep(0.5)

    def start_adapter(self):
        self.start("adapter", [sys.executable, "-u", HERE / "mavlink_adapter.py", "--connect", "udpin:127.0.0.1:%d" % (14600 + self.n),
                               "--data", self.folder / "data", "--server", "http://localhost:%d" % self.port])

    def start_helper(self):
        """The Drones page's helper, which starts the adapter by itself: what start-drones.bat runs on the laptop."""
        self.link = "udpin:127.0.0.1:%d" % (14600 + self.n)
        self.start("helper", [sys.executable, "-u", HERE / "fleet.py", "--link", self.link, "--data", self.folder / "data",
                              "--server", "http://localhost:%d" % self.port])

    def on_page(self):
        """The drone's radio link, as the Drones page has it."""
        links = ((self.http("GET", "fleet", quiet=True) or {}).get("state") or {}).get("links") or [{}]
        return links[0]

    def helper_adapter(self):
        """The process ids of the adapter that the helper runs: one, or none."""
        out = subprocess.run(["pgrep", "-P", str(self.processes["helper"].pid), "-f", "mavlink_adapter"], capture_output=True, text=True).stdout
        return [int(p) for p in out.split()]

    def __exit__(self, *_):
        self.check("HARIS answered the page within 2 s all through (slowest %.1f s)" % self.slowest, self.slowest < 2)
        self.stop()

    def stop(self):
        self.running = False
        if hasattr(self, "radio"):
            self.radio.running = False
        time.sleep(1.1)                         # the listener stops by itself, before the drone hangs up on it
        for p in self.processes.values():
            for s in (signal.SIGCONT, signal.SIGKILL):
                try:
                    os.killpg(p.pid, s)
                except OSError:
                    pass
        for p in self.processes.values():
            p.wait()

    def signal(self, name, what):
        os.killpg(self.processes[name].pid, what)

    def freeze(self, name):
        self.log("(%s frozen)" % name)
        self.freeze_ok = self.freeze_ok or name == "server"
        self.signal(name, signal.SIGSTOP)

    def thaw(self, name):
        self.log("(%s running again)" % name)
        self.signal(name, signal.SIGCONT)
        if name == "server":
            time.sleep(3)
            self.freeze_ok = False

    # --- HARIS, as the Mission page talks to it ---
    def http(self, method, path, body=None, quiet=False, form=False):
        data = None if body is None else "&".join("%s=%s" % x for x in body.items()).encode() if form else json.dumps(body).encode()
        request = urllib.request.Request("http://localhost:%d/%s" % (self.port, path), method=method, data=data,
                                         headers={"X-HARIS-Mission": "1", "X-HARIS-Fleet": "1", "Content-Type": "application/x-www-form-urlencoded" if form else "application/json"})
        try:
            with urllib.request.urlopen(request, timeout=10) as r:
                text = r.read().decode()
        except urllib.error.HTTPError as e:
            return {"refused": e.code, "why": e.read().decode(errors="replace")[:300]}
        except OSError:
            if quiet:
                return None
            raise
        return json.loads(text) if text.strip().startswith("{") else {"text": text}

    def post(self, path, body, form=False):
        """A request that has to be accepted."""
        r = self.http("POST", path, body, form=form)
        if "refused" in r:
            raise Failed("HARIS refused %s: %s" % (path, r))
        return r

    def start_server(self):
        self.start("server", [find_java(), "-Xmx400m", "-Dharis.weather=http://localhost:9", "-cp", str(SERVER / "build/install/haris-moongazer/lib/*"), "server.Simulator", self.port], cwd=SERVER,
                   env=dict(os.environ, HARIS_LOCAL_DATA=str(self.folder / "local-data"), HARIS_MAPS_KEY=""))

    def limits(self, **changed):
        return self.http("POST", "mission/limits", dict({"geofence": {"centre": place(0, 0), "radius": FENCE}, "maxAltitude": TOP, "cruiseAltitude": CRUISE, "maxSpeed": SPEED}, **changed))

    def view(self):
        """This drone in HARIS."""
        drones = (self.http("GET", "vehicles", quiet=True) or {}).get("vehicles") or []
        if self.leader:
            drones = [d for d in drones if d["id"] != self.leader.vehicle]
        return next((d for d in drones if d["id"] == self.vehicle), drones[0] if drones else {})

    def mission(self):
        return self.http("GET", "mission")

    def control(self):
        return self.view().get("control")

    def poll(self):
        """The page asks all the time. HARIS once hung for good when a question met a report from a drone."""
        while self.running:
            for path in ("mission", "vehicles"):
                t, frozen = time.time(), self.freeze_ok
                self.http("GET", path, quiet=True)
                if self.running and not frozen and not self.freeze_ok:
                    self.slowest = max(self.slowest, time.time() - t)
            time.sleep(0.25)

    def path(self, do, **more):
        return self.http("POST", "mission/path", dict({"do": do, "vehicle": self.vehicle}, **more))

    def command(self, what):
        return self.http("POST", "vehicles/%s/command" % self.vehicle, {"type": what})

    def waypoint(self, north, east):
        """A point to fly to, given to the drone by name. Its id."""
        self.post("tasks", dict(type=0, **place(north, east)), form=True)
        return self.give()

    def patrol(self, *points):
        self.post("tasks/patrol", {"path": ",".join("%.8f,%.8f" % tuple(place(*p).values()) for p in points)}, form=True)
        return self.give()

    def give(self):
        task = self.mission()["tasks"][-1]["id"]
        self.post("mission/give", {"task": task, "vehicle": self.vehicle})
        return task

    def ask_handover(self):
        """The Hand over button."""
        self.processes["adapter"].stdin.write(b"go\n")
        self.processes["adapter"].stdin.flush()

    def hand_over(self):
        self.ask_handover()
        self.need("the hand-over is taken: GUIDED, and HARIS has control", self.until(lambda: self.mode == "GUIDED" and self.control() == "haris", 8) is not None, (self.mode, self.view()))

    # --- the drone, as an onlooker sees it ---
    def listen(self):
        asked = 0
        while self.running:
            try:
                x = self.drone.recv_match(blocking=True, timeout=1)
            except (OSError, TypeError, ValueError):
                time.sleep(0.2)                 # its battery is being changed
                continue
            if time.time() - asked > 5:
                asked = time.time()
                self.drone.mav.command_long_send(1, 1, M.MAV_CMD_SET_MESSAGE_INTERVAL, 0, M.MAVLINK_MSG_ID_GLOBAL_POSITION_INT, 100000, 0, 0, 0, 0, 0)
            if x is None or x.get_srcComponent() != 1:
                continue
            kind = x.get_type()
            self.clock = getattr(x, "time_boot_ms", self.clock * 1000) / 1000
            if kind == "HEARTBEAT":
                mode, armed = mavutil.mode_mapping_acm.get(x.custom_mode, str(x.custom_mode)), bool(x.base_mode & M.MAV_MODE_FLAG_SAFETY_ARMED)
                if mode != self.mode:
                    self.log("    drone:", mode)
                    self.modes.append((time.time(), mode))
                if armed != self.armed:
                    self.log("    drone:", "armed" if armed else "disarmed")
                self.mode, self.armed = mode, armed
            elif kind == "GLOBAL_POSITION_INT":
                self.at = ((x.lat / 1e7 - HOME[0]) * METRES, (x.lon / 1e7 - HOME[1]) * ACROSS, x.relative_alt / 1000)
                self.velocity, self.speed, self.heading = (x.vx / 100, x.vy / 100), math.hypot(x.vx, x.vy) / 100, x.hdg / 100
                if self.armed:                      # before it has GPS it makes up its height
                    self.track.append((time.time(), *self.at))
            elif kind == "STATUSTEXT":
                self.said.append(x.text)
                if not x.text.startswith(("EKF", "RCOut", "Frame", "AHRS", "Ardu", "ChibiOS", "GPS", "Barometer")):
                    self.log("    drone says:", x.text)

    def set(self, name, value):
        self.drone.mav.param_set_send(1, 1, name.encode(), value, M.MAV_PARAM_TYPE_REAL32)

    def real_time(self):
        """From here on in real time, as the adapter and HARIS work in it."""
        self.set("SIM_SPEEDUP", 1)
        time.sleep(0.5)

    def moved(self, since):
        """The farthest it has been from a place since then: {time, position}."""
        return max((math.dist(p[1:], since["at"]) for p in self.track if p[0] >= since["t"]), default=0.0)

    def here(self):
        return {"t": time.time(), "at": self.at}

    def stays(self, what, seconds, within, condition=lambda: True):
        """It stays about where it is for a while, and the condition holds all that time."""
        start, broke = self.here(), None
        while time.time() - start["t"] < seconds:
            if broke is None and not condition():
                broke = "after %.1f s: %s, HARIS says control %s" % (time.time() - start["t"], self.mode, self.control())
            time.sleep(0.1)
        moved = self.moved(start)
        return self.check("%s (moved %.1f m)" % (what, moved), broke is None and moved <= within, broke or "moved %.1f m, more than %g" % (moved, within))

    # --- the pilot ---
    def send_remote(self):
        """The remote's radio signal, 50 times a second. SIM_RC_FAIL 1 has the receiver lose it."""
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        while self.running:
            s.sendto(struct.pack("<16H", *self.rc), ("127.0.0.1", 5501 + 10 * self.n))
            time.sleep(0.02)

    def switch(self, channel, value):
        self.rc[channel] = value

    def centre(self):
        self.rc[ROLL] = self.rc[PITCH] = self.rc[THROTTLE] = self.rc[YAW] = MIDDLE_STICK

    def take_over(self):
        """SG to the middle, held for a beat, and back towards the pilot; sticks in the middle."""
        self.centre()
        self.switch(SG, ALT_HOLD)
        time.sleep(0.5)
        self.switch(SG, LOITER)

    def arm(self):
        self.switch(SG, LOITER)
        self.rc[THROTTLE] = 1000
        self.until(lambda: self.clock > SETTLED, 60)
        self.real_time()
        until = time.time() + 60
        while not self.armed and time.time() < until:
            self.switch(SF, 1000)
            time.sleep(0.5)
            self.switch(SF, 2000)
            self.until(lambda: self.armed, 2.5)
        self.need("armed by the pilot", self.armed, self.said[-4:])

    def take_off(self, height=3):
        self.arm()
        self.rc[THROTTLE] = 1750
        ok = self.until(lambda: self.at[2] > height - 0.35, 25)
        self.centre()
        self.need("in the air, flown by the pilot", ok is not None, self.at)
        time.sleep(2)

    def fly_by_hand(self, *points, speed=1.0, near=0.6):
        """The pilot flies through these places, in Loiter. The sticks are worked out from where it is."""
        extra = [0.0, 0.0]
        for i, (n, e, up) in enumerate(points):
            last, until = i == len(points) - 1, time.time() + 30
            while time.time() < until:
                north, east, climb = n - self.at[0], e - self.at[1], up - self.at[2]
                away = math.hypot(north, east)
                if away < (near if last else 1.5) and abs(climb) < (0.35 if last else 1):
                    break
                want = min(speed, 0.6 * away + 0.35) if last else speed
                push = []
                for k, d in enumerate((north, east)):
                    v = d / max(away, 0.01) * want
                    extra[k] += 0.04 * (v - self.velocity[k])
                    push.append(0.12 * v + 0.25 * (v - self.velocity[k]) + extra[k])
                h = math.radians(self.heading)
                ahead, right = push[0] * math.cos(h) + push[1] * math.sin(h), push[1] * math.cos(h) - push[0] * math.sin(h)
                self.rc[PITCH], self.rc[ROLL] = self.stick(-ahead), self.stick(right)
                self.rc[THROTTLE] = MIDDLE_STICK if abs(climb) < 0.15 else int(MIDDLE_STICK + math.copysign(110, climb) + max(-150, min(150, climb * 150)))
                time.sleep(0.1)
            else:
                self.centre()
                raise Failed("the simulated pilot didn't get to %s, it is at %s in %s" % ((n, e, up), self.at, self.mode))
        self.centre()
        time.sleep(2.5)

    @staticmethod
    def stick(push):
        """Past the stick's dead band, up to a limit."""
        return MIDDLE_STICK if abs(push) < 0.02 else int(MIDDLE_STICK + math.copysign(31, push) + max(-200, min(200, push * 100)))

    def land(self):
        self.rc[THROTTLE] = 1250
        self.until(lambda: self.at[2] < 0.25, 40)
        time.sleep(1)
        self.rc[THROTTLE] = 1000
        time.sleep(1)
        self.switch(SF, 1000)
        self.need("landed and disarmed by the pilot", self.until(lambda: not self.armed, 25) is not None)

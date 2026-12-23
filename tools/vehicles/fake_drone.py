#!/usr/bin/env python3
"""A pretend drone that speaks the HARIS vehicle gateway protocol (docs/real-vehicles.md).

Use it to test a mission with "real" vehicles without hardware, and as the reference adapter: a real adapter
(the DJI app, a MAVLink bridge) does the same things with a real drone. Python 3 standard library only.

  python3 tools/vehicles/fake_drone.py                       # one drone at the mission's centre
  python3 tools/vehicles/fake_drone.py --count 3 --speed 6    # three drones
  python3 tools/vehicles/fake_drone.py --pilot-at 40 --pilot-for 15    # the pilot takes over at 40 s for 15 s
  python3 tools/vehicles/fake_drone.py --drop-link-at 30 --drop-link-for 20   # radio silence, then back
  python3 tools/vehicles/fake_drone.py --video 'http://${host}:8889/live1/whep'  # announce a camera feed

What it does, like a real adapter must:
  * registers (POST /vehicles), then sends telemetry 4 times a second (POST /vehicles/<id>/telemetry);
  * "takes off" by itself after a moment (on a real drone the PILOT takes off; HARIS never sends take-off);
  * runs the latest command whose id is new: mission (fly the waypoints, then hold), hold, rth (fly home, land),
    velocity (teleop: fly at vn/ve/vu m/s and turn at yawRate deg/s, but only for ttl seconds after HARIS last
    repeated it, so a dropped link or a released key stops the drone);
  * reports each command as accepted, then done or rejected;
  * while "control" is "pilot", ignores HARIS completely;
  * if HARIS stops answering for limits.linkLossSeconds, does limits.linkLossAction (hold or rth) on its own;
  * registers again if HARIS forgets it (a new scenario was loaded).
"""
import argparse
import json
import math
import threading
import time
import urllib.error
import urllib.request

R = 6371000.0


def http(method, url, body=None, token=None, timeout=3):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(url, data=data, method=method, headers={"Content-Type": "application/json"})
    if token:
        req.add_header("X-Vehicle-Token", token)
    with urllib.request.urlopen(req, timeout=timeout) as r:
        txt = r.read().decode() or "{}"
        return json.loads(txt) if txt.strip().startswith("{") else {}


def dist(a, b):
    dlat = math.radians(b[0] - a[0])
    dlng = math.radians(b[1] - a[1]) * math.cos(math.radians((a[0] + b[0]) / 2))
    return R * math.hypot(dlat, dlng)


def bearing(a, b):
    dlat = b[0] - a[0]
    dlng = (b[1] - a[1]) * math.cos(math.radians(a[0]))
    return (math.degrees(math.atan2(dlng, dlat)) + 360) % 360


def move(a, b, metres):
    d = dist(a, b)
    if d <= metres or d == 0:
        return b
    k = metres / d
    return (a[0] + (b[0] - a[0]) * k, a[1] + (b[1] - a[1]) * k)


def offset(p, north, east):
    return (p[0] + north / 111320.0, p[1] + east / (111320.0 * math.cos(math.radians(p[0]))))


def inside_shape(f, p, otherwise):
    if f.get("polygon"):
        pts = [(q["lat"], q["lng"]) for q in f["polygon"]]
        inside = False
        j = len(pts) - 1
        for i in range(len(pts)):
            if (pts[i][1] > p[1]) != (pts[j][1] > p[1]) and \
                    p[0] < (pts[j][0] - pts[i][0]) * (p[1] - pts[i][1]) / (pts[j][1] - pts[i][1]) + pts[i][0]:
                inside = not inside
            j = i
        return inside
    if f.get("centre"):
        return dist(p, (f["centre"]["lat"], f["centre"]["lng"])) <= f.get("radius", 300)
    return otherwise


def inside_fence(limits, p):
    """Inside the fence and outside every no-fly area."""
    if any(inside_shape(k, p, False) for k in limits.get("keepOut") or []):
        return False
    return inside_shape(limits.get("geofence") or {}, p, True)


class FakeDrone:
    def __init__(self, args, index, start):
        self.a = args
        self.name = "%s %d" % (args.name, index + 1)
        self.home = start
        self.pos = start
        self.alt = 0.0
        self.heading = 0.0
        self.battery = 1.0
        self.low = False                    # it has started its own low-battery landing
        self.flight = "landed"
        self.control = "haris"
        self.cmd = None            # command being run
        self.cmd_status = None     # (id, status, reason)
        self.last_cmd_id = -1
        self.waypoints = []
        self.cruise = 25.0
        self.speed = args.speed
        self.id = None
        self.token = None
        self.limits = {}
        self.last_answer = time.time()
        self.link_action_taken = False
        self.t0 = time.time()
        self.message = ""
        self.target_alt = None     # altitude it climbs or descends to; None = cruise
        self.vel = None            # teleop: (vn, ve, vu, yawRate)
        self.vel_until = 0.0       # teleop dead-man: stop if HARIS stops repeating the velocity command

    def log(self, *m):
        print("[%5.1f] %s:" % (time.time() - self.t0, self.id or self.name), *m, flush=True)

    # --- protocol ---
    def register(self):
        body = {"protocol": 1, "platform": "fake", "model": "Fake drone", "name": self.name,
                "position": {"lat": self.pos[0], "lng": self.pos[1], "alt": self.alt}}
        if self.a.key:
            body["key"] = self.a.key
        if self.a.video:
            body["video"] = {"kind": "whep" if self.a.video.endswith("/whep") else "file", "src": self.a.video}
        r = http("POST", self.a.server + "/vehicles", body)
        self.id, self.token, self.limits = r["id"], r["token"], r.get("limits", {})
        self.cruise = self.limits.get("cruiseAltitude", self.cruise)
        self.speed = min(self.a.speed, self.limits.get("maxSpeed", self.a.speed))
        self.last_cmd_id = -1
        self.log("registered; limits", json.dumps(self.limits))

    def send_telemetry(self):
        body = {"position": {"lat": self.pos[0], "lng": self.pos[1], "alt": round(self.alt, 1)},
                "heading": round(self.heading, 1), "battery": round(self.battery, 3),
                "control": self.control, "flightState": self.flight}
        if self.low:
            body["lowBattery"] = True
        if self.cmd_status:
            body["command"] = {"id": self.cmd_status[0], "status": self.cmd_status[1], "reason": self.cmd_status[2]}
        if self.message:
            body["message"] = self.message
        return http("POST", "%s/vehicles/%s/telemetry" % (self.a.server, self.id), body, self.token)

    # --- behaviour ---
    def accept(self, cmd):
        self.last_cmd_id = cmd["id"]
        t = cmd.get("type")
        if t == "velocity":
            self.waypoints = []
            self.set_velocity(cmd)
        elif t == "mission":
            self.waypoints = [(w["lat"], w["lng"], w.get("alt", self.cruise)) for w in cmd.get("waypoints", [])]
            self.speed = min(self.a.speed, cmd.get("speed", self.speed))
        elif t == "hold":
            self.waypoints = []
            self.vel = None
        elif t == "rth":
            self.waypoints = [(self.home[0], self.home[1], self.cruise)]
        else:
            self.cmd_status = (cmd["id"], "rejected", "unknown command " + str(t))
            self.log("rejected", t)
            return
        if t != "velocity":
            self.vel = None
        self.cmd = cmd
        self.cmd_status = (cmd["id"], "accepted", "")
        if t == "velocity":
            self.log("teleop", cmd["id"], "vn %.1f ve %.1f vu %.1f yaw %.0f" % self.vel)
        else:
            self.log("command", cmd["id"], t, len(self.waypoints), "waypoints")

    def set_velocity(self, cmd):
        # Clamp again on the drone side, as a real adapter must
        vmax = self.limits.get("maxSpeed", 5)
        vn, ve = float(cmd.get("vn", 0)), float(cmd.get("ve", 0))
        h = math.hypot(vn, ve)
        if h > vmax:
            vn, ve = vn * vmax / h, ve * vmax / h
        vu = max(-2.0, min(2.0, float(cmd.get("vu", 0))))
        self.vel = (vn, ve, vu, float(cmd.get("yawRate", 0)))
        self.vel_until = time.time() + float(cmd.get("ttl", 1.0))

    def physics(self, dt, now):
        el = now - self.t0
        a = self.a
        # the pilot takes off (HARIS never does)
        if self.flight == "landed" and el > 2 and not self.low and not (self.cmd and self.cmd.get("type") == "rth"):
            self.flight = "flying"
            self.log("pilot took off")
        # the pilot takes over for a while
        pilot = a.pilot_at is not None and a.pilot_at <= el < a.pilot_at + a.pilot_for
        new_control = "pilot" if pilot or self.low else "haris"
        if new_control != self.control:
            self.control = new_control
            self.log("control:", new_control)
            if new_control == "pilot":
                self.waypoints = []
                self.vel = None
        if self.flight == "flying":
            if self.vel and (now > self.vel_until or self.control != "haris"):
                self.vel = None
                self.log("teleop stopped (no fresh velocity command)")
            if self.target_alt is None:
                self.target_alt = self.cruise
            lo, hi = self.limits.get("minAltitude", 2), self.limits.get("maxAltitude", 120)
            if self.vel:
                vn, ve, vu, yr = self.vel
                self.target_alt = max(lo, min(hi, self.target_alt + vu * dt))
                self.heading = (self.heading + yr * dt) % 360
                ahead = offset(self.pos, vn * dt, ve * dt)
                if inside_fence(self.limits, offset(self.pos, vn * 2, ve * 2)):
                    self.pos = ahead
            elif self.waypoints:
                self.target_alt = self.waypoints[0][2]
            self.alt += max(-3 * dt, min(3 * dt, self.target_alt - self.alt))
            if self.waypoints and self.control == "haris":
                wp = self.waypoints[0]
                self.heading = bearing(self.pos, wp)
                self.pos = move(self.pos, wp, self.speed * dt)
                if dist(self.pos, wp) < 0.5:
                    self.waypoints.pop(0)
                    if not self.waypoints and self.cmd:
                        if self.cmd.get("type") == "rth":
                            self.flight = "landing"
                        self.cmd_status = (self.cmd["id"], "done", "")
                        self.log("command", self.cmd["id"], "done")
            # --pack-seconds: a full pack lasts that long in the air before the drone lands itself at --lands-at
            self.battery = max(0.0, self.battery - (dt * (1 - a.lands_at) / a.pack_seconds if a.pack_seconds else dt / 1500))
            if a.pack_seconds and self.battery <= a.lands_at and not self.low:
                self.low, self.flight, self.waypoints, self.vel = True, "landing", [], None
                self.message = "Low battery: the drone is landing by itself"
                self.log("low battery: landing by itself")
            if self.flight == "landing":
                self.target_alt = None
        elif self.flight == "landing":
            self.alt = max(0.0, self.alt - 2 * dt)
            if self.alt == 0:
                self.flight = "landed"
                self.log("landed")

    def link_lost(self):
        """No answer from HARIS for linkLossSeconds: the adapter's own fail-safe, as a real adapter must do."""
        action = self.limits.get("linkLossAction", "hold")
        self.message = "Lost HARIS link: " + action
        self.log("lost HARIS link ->", action)
        if action == "rth":
            self.waypoints = [(self.home[0], self.home[1], self.cruise)]
            self.cmd = {"id": -1, "type": "rth"}
        else:
            self.waypoints = []

    def run(self, stop):
        hz = self.a.hz
        last = time.time()
        while not stop.is_set():
            now = time.time()
            self.physics(now - last, now)
            last = now
            el = now - self.t0
            silent = self.a.drop_link_at is not None and self.a.drop_link_at <= el < self.a.drop_link_at + self.a.drop_link_for
            try:
                if silent:
                    raise urllib.error.URLError("simulated radio silence")
                if self.id is None:
                    self.register()
                r = self.send_telemetry()
                self.last_answer = now
                if self.link_action_taken:
                    self.link_action_taken = False
                    self.message = ""
                    self.log("HARIS link back")
                cmd = r.get("command")
                if cmd and cmd.get("id", -1) > self.last_cmd_id and self.control == "haris" and self.flight == "flying":
                    self.accept(cmd)
                elif cmd and cmd.get("type") == "velocity" and self.vel:
                    self.set_velocity(cmd)   # HARIS still wants it: keep flying for another ttl
            except urllib.error.HTTPError as e:
                if e.code == 404:          # HARIS forgot us (new scenario): register again
                    self.id = None
                else:
                    self.log("HTTP", e.code, e.read().decode()[:200])
                    time.sleep(2)
            except (urllib.error.URLError, OSError, TimeoutError):
                pass
            if now - self.last_answer > self.limits.get("linkLossSeconds", 5) and not self.link_action_taken:
                self.link_action_taken = True
                self.link_lost()
            rate = max(hz, 10.0) if self.vel or (self.cmd and self.cmd.get("type") == "velocity") else hz
            time.sleep(max(0.0, 1.0 / rate - (time.time() - now)))
        if self.id:
            try:
                http("DELETE", "%s/vehicles/%s" % (self.a.server, self.id), token=self.token)
                self.log("left")
            except Exception:
                pass


def start_position(server):
    s = http("GET", server + "/state.json", timeout=5)
    c = s.get("gameCentre") or s.get("hubLocation")
    if c and "latitude" in c:
        return (c["latitude"], c["longitude"])
    if c and "lat" in c:
        return (c["lat"], c["lng"])
    raise SystemExit("Load a mission first, or give --lat and --lng")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--server", default="http://localhost:44101")
    ap.add_argument("--key", help="registration key, if the server sets HARIS_VEHICLE_KEY")
    ap.add_argument("--count", type=int, default=1)
    ap.add_argument("--name", default="Fake")
    ap.add_argument("--lat", type=float)
    ap.add_argument("--lng", type=float)
    ap.add_argument("--speed", type=float, default=5.0, help="m/s, capped by the mission's maxSpeed")
    ap.add_argument("--hz", type=float, default=4.0, help="telemetry rate")
    ap.add_argument("--video", help="camera feed URL to announce, e.g. http://${host}:8889/live1/whep")
    ap.add_argument("--pilot-at", type=float, help="seconds after start when the pilot takes over")
    ap.add_argument("--pilot-for", type=float, default=15)
    ap.add_argument("--drop-link-at", type=float, help="seconds after start when the radio goes quiet")
    ap.add_argument("--drop-link-for", type=float, default=20)
    ap.add_argument("--duration", type=float, help="leave after this many seconds")
    ap.add_argument("--pack-seconds", type=float, help="seconds in the air on a full pack before it lands itself")
    ap.add_argument("--lands-at", type=float, default=0.35, help="--pack-seconds: the charge (0 to 1) at which it lands itself")
    a = ap.parse_args()
    a.server = a.server.rstrip("/")
    start = (a.lat, a.lng) if a.lat is not None and a.lng is not None else start_position(a.server)
    stop = threading.Event()
    threads = []
    for i in range(a.count):
        offset = (start[0] + 0.00012 * i, start[1])   # about 13 m apart
        d = FakeDrone(a, i, offset)
        t = threading.Thread(target=d.run, args=(stop,), daemon=True)
        t.start()
        threads.append(t)
    try:
        t_end = time.time() + a.duration if a.duration else None
        while not t_end or time.time() < t_end:
            time.sleep(0.5)
    except KeyboardInterrupt:
        pass
    stop.set()
    for t in threads:
        t.join(timeout=5)


if __name__ == "__main__":
    main()

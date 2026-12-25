#!/usr/bin/env python3
"""Checks the rules in mavlink_adapter.py that decide what a drone is told to do. No drone, no simulator; about a second.

  python tools/vehicles/check_adapter.py

The adapter is fed real MAVLink messages and HARIS's answers by hand, so this can try what the simulated flights
(check_flights.py) can't: a HARIS that sends nonsense, a bad GPS, both autopilots' wording, and a clock that jumps.
"""
import math
import sys
import tempfile
from types import SimpleNamespace
from unittest import mock

import mavlink_adapter as ma
import no_real_drones

no_real_drones.block()

M = ma.M
HOME = (51.5, -0.12)
failed = []


def check(what, ok, seen=""):
    print("  ok  " if ok else " FAIL ", what, flush=True)
    if not ok:
        failed.append(what)
        print("      ", seen)


def spot(north, east=0.0):
    p = ma.offset(HOME, north, east)
    return {"lat": p[0], "lng": p[1]}


class Rig:
    """An adapter with a pretend port. told() is what it has sent the drone since it was last asked."""
    LIMITS = {"maxAltitude": 20, "minAltitude": 2, "maxSpeed": 2, "arrivalRadius": 3, "linkLossSeconds": 5, "linkLossAction": "hold",
              "geofence": {"centre": spot(0), "radius": 25}, "keepOut": [{"centre": spot(10), "radius": 4}]}

    def __init__(self, px4=False, **limits):
        self.now, self.sent, self.boot = 1000.0, [], 60000
        clock = mock.patch.object(ma.time, "time", lambda: self.now)
        clock.start()
        port = SimpleNamespace(mav=self, portdead=False, recv_match=self.nothing)
        with mock.patch.object(ma.mavutil, "mavlink_connection", lambda *a, **k: port):
            a = SimpleNamespace(connect="none", baud=0, sysid=None, name="Drone 1", watch=False, steps=False, fleet=False, server="http://none",
                                key=None, model="x", video=None, data=tempfile.mkdtemp(prefix="check-adapter-"))
            self.adapter = ma.Adapter(a)
        self.adapter.log = lambda *w: None
        self.drone = self.adapter.drone
        self.drone.log = self.adapter.log
        self.haris = self.adapter.haris
        self.haris.limits = ma.Limits(dict(self.LIMITS, **limits))
        self.px4, self.number = px4, 0
        self.modes = ({"pilot": ma.px4_mode(3), "haris": ma.px4_mode(6), "other": ma.px4_mode(2)} if px4 else {"pilot": 5, "haris": 4, "other": 2})

    def nothing(self, blocking=True, timeout=0):
        self.now += max(timeout, 0.001)

    def __getattr__(self, name):                # stands in for the MAVLink sender: every message sent is noted
        if name.endswith("_send"):
            return lambda *a: self.sent.append((name[:-5], a))
        raise AttributeError(name)

    def told(self):
        out, self.sent = [x for x in self.sent if x[0] == "set_position_target_global_int" or (x[0] == "command_long" and x[1][2] in (M.MAV_CMD_DO_SET_MODE, M.MAV_CMD_NAV_RETURN_TO_LAUNCH))], []
        return out

    def hear(self, x):
        self.number = (self.number + 1) % 256
        x._header = M.MAVLink_header(x.id, seq=self.number, srcSystem=1, srcComponent=1)
        self.drone.handle(x)

    def beat(self, mode="pilot", armed=True):
        flags = M.MAV_MODE_FLAG_CUSTOM_MODE_ENABLED | (M.MAV_MODE_FLAG_SAFETY_ARMED if armed else 0)
        self.hear(M.MAVLink_heartbeat_message(M.MAV_TYPE_QUADROTOR, ma.PX4 if self.px4 else ma.ARDUPILOT, flags, self.modes.get(mode, mode), M.MAV_STATE_ACTIVE, 3))

    def fly_at(self, north=0.0, east=0.0, up=5.0):
        self.boot += 250
        p = ma.offset(HOME, north, east)
        self.hear(M.MAVLink_global_position_int_message(self.boot, round(p[0] * 1e7), round(p[1] * 1e7), 0, round(up * 1000), 0, 0, 0, 0))

    def gps(self, fix=3, satellites=14, hdop=0.8):
        self.hear(M.MAVLink_gps_raw_int_message(0, fix, 0, 0, 0, round(hdop * 100), 0, 0, 0, satellites))

    def ekf(self, flags=M.EKF_POS_HORIZ_ABS):
        if self.px4:
            self.hear(M.MAVLink_estimator_status_message(0, flags, 0, 0, 0, 0, 0, 0, 0, 0))
        else:
            self.hear(M.MAVLink_ekf_status_report_message(flags, 0, 0, 0, 0, 0))

    def battery(self, percent):
        self.hear(M.MAVLink_sys_status_message(0, 0, 0, 0, 14000, 0, percent, 0, 0, 0, 0, 0, 0))

    def text(self, words):
        self.hear(M.MAVLink_statustext_message(4, words.encode()))

    def hovering(self, **where):
        """In the air, flown by its pilot, everything in order."""
        self.beat()
        self.gps()
        self.ekf()
        self.battery(80)
        self.fly_at(**where)
        self.told()
        return self

    def handed_over(self):
        self.hovering()
        self.beat("haris")
        self.told()
        return self

    def order(self, number, control="haris", **command):
        self.adapter.run_command("UAV-1", control, dict(command, id=number))
        return self.adapter.status


def targets(told):
    """(north, east, up) of each position it was sent to; velocity orders left out."""
    return [((a[5] / 1e7 - HOME[0]) * ma.METRES_PER_DEGREE, (a[6] / 1e7 - HOME[1]) * ma.METRES_PER_DEGREE * math.cos(math.radians(HOME[0])), a[7])
            for name, a in told if name.startswith("set_position") and a[4] != ma.VELOCITY_ONLY]


def velocities(told):
    return [a[8:11] for name, a in told if name.startswith("set_position") and a[4] == ma.VELOCITY_ONLY]


def limits():
    lim = ma.Limits(Rig.LIMITS)
    at = lambda north, east=0.0: ma.offset(HOME, north, east)
    refuse = lambda a, b, alt=5: lim.refuse(at(*a), at(*b), alt)
    check("inside the fence is allowed", refuse((0, 0), (0, 20)) is None)
    check("outside it isn't", "geofence" in str(refuse((0, 0), (0, 26))))
    check("nor inside a no-fly area", "no-fly" in str(refuse((0, 0), (10, 0))))
    check("nor straight across one", "no-fly" in str(refuse((0, 0), (20, 0))))
    check("past it is", refuse((0, 0), (20, 12)) is None)
    check("above the greatest height isn't", "above" in str(refuse((0, 0), (0, 5), 20.5)))
    check("nor below the least", "below" in str(refuse((0, 0), (0, 5), 1.5)))
    for bad in (math.nan, math.inf):
        check("nor a height or a place of %s" % bad, refuse((0, 0), (0, 5), bad) and lim.refuse(HOME, (bad, HOME[1]), 5))
    lim = ma.Limits(dict(Rig.LIMITS, maxAltitude=500, maxSpeed=60))
    check("a mission can't raise the limits built in here (120 m, 10 m/s)", (lim.max_alt, lim.max_speed) == (120, 10), (lim.max_alt, lim.max_speed))
    check("with no fence nowhere is inside", not ma.Limits({}).inside(HOME))
    corner = ma.Limits({"geofence": {"polygon": [spot(0, 0), spot(20, 0), spot(20, 5), spot(5, 5), spot(5, 20), spot(0, 20)]}})
    check("a straight line may not cut the corner of a fence", corner.refuse(at(18, 3), at(3, 18), 10) is not None and corner.inside(at(18, 3)) and corner.inside(at(3, 18)))


def hand_over():
    def why(change=lambda r: None, **where):
        r = Rig().hovering(**where)
        change(r)
        refused = r.drone.hand_over(r.haris.limits)
        return refused, r.told()
    refused, told = why()
    check("a hover in order can be handed over", refused is None and [a[2] for _, a in told] == [M.MAV_CMD_DO_SET_MODE], (refused, told))
    for what, change, where in (
            ("disarmed", lambda r: r.beat(armed=False), {}), ("on the ground", lambda r: None, {"up": 0.4}),
            ("7 satellites", lambda r: r.gps(satellites=7), {}), ("no 3D fix", lambda r: r.gps(fix=2), {}), ("a poor HDOP", lambda r: r.gps(hdop=1.8), {}),
            ("a GPS position that has jumped", lambda r: r.ekf(ma.M.EKF_POS_HORIZ_ABS | ma.M.EKF_GPS_GLITCHING), {}),
            ("no position estimate", lambda r: r.ekf(0), {}), ("a mode that isn't Loiter", lambda r: r.beat("other"), {}),
            ("an old position", lambda r: setattr(r, "now", r.now + 3), {}), ("outside the fence", lambda r: None, {"north": 0, "east": 26}),
            ("in a no-fly area", lambda r: None, {"north": 10}), ("above the greatest height", lambda r: None, {"up": 21}),
            ("no limits from HARIS yet", lambda r: setattr(r.haris, "limits", None), {}),
            ("a sensor to calibrate", lambda r: setattr(r.drone, "calibrate", ["compass"]), {}),
            ("an open line on the ready-to-fly list", lambda r: setattr(r.drone, "open", ["Motor check"]), {}),
            ("listening only", lambda r: setattr(r.drone, "watch", True), {})):
        refused, told = why(change, **where)
        check("refused: " + what, refused and not told, (refused, told))


def who_flies():
    r = Rig()
    r.beat("haris")
    r.gps(), r.ekf(), r.fly_at()
    check("a drone found in GUIDED isn't HARIS's", not r.drone.haris_control)
    r.order(1, type="mission", waypoints=[dict(spot(0, 10), alt=5)])
    check("and is sent nowhere", not targets(r.told()))
    r.beat("pilot"), r.beat("haris")
    check("after the pilot has switched out and handed over it is", r.drone.haris_control)

    r = Rig().handed_over()
    r.order(1, type="mission", waypoints=[dict(spot(0, 10), alt=5)], speed=1)
    check("an order is carried out", targets(r.told())[-1:] and r.drone.legs)
    r.beat("pilot")
    check("the mode switch: HARIS's order is forgotten at once", not r.drone.haris_control and not r.drone.legs and r.adapter.status["status"] == "failed", r.adapter.status)
    r.told()
    r.order(2, type="mission", waypoints=[dict(spot(0, 12), alt=5)])
    for _ in range(20):
        r.fly_at()
        r.drone.poll(r.now + 0.25)
        r.drone.tick()
    check("and nothing at all is sent while the pilot flies", not r.told())
    r.beat("haris")
    check("handed over again, the old order isn't taken up", not [t for t in targets(r.told()) if t[1] > 1] and not [p for p, _ in r.drone.legs if ma.dist(p, HOME) > 1], r.drone.legs)

    r = Rig().handed_over()
    r.fly_at(up=0.3)
    check("on the ground HARIS has no control, even in GUIDED", not r.drone.haris_control)
    r = Rig().handed_over()
    r.now += 16
    r.drone.tick()
    r.beat("haris"), r.fly_at()
    check("after 15 s of silence it has to be handed over again", not r.drone.haris_control)


def orders():
    r = Rig().handed_over()
    for what, waypoint in (("outside the fence", dict(spot(0, 40), alt=5)), ("across a no-fly area", dict(spot(20), alt=5)), ("too high", dict(spot(0, 5), alt=50)),
                           ("too low", dict(spot(0, 5), alt=0.5)), ("not a number", {"lat": math.nan, "lng": 0, "alt": 5}), ("on the other side of the world", {"lat": -51.5, "lng": 60, "alt": 5})):
        status = r.order(what, type="mission", waypoints=[dict(spot(0, 5), alt=5), waypoint])
        went = [t for t in targets(r.told()) if math.dist(t, (0, 0, 5)) > 0.5]
        check("HARIS sends it %s: all of it is refused, and it holds" % what, status["status"] == "rejected" and not went, (status, went))
    check("no waypoints: refused", r.order(20, type="mission", waypoints=[])["status"] == "rejected")
    check("an unknown order: refused", r.order(21, type="land")["status"] == "rejected")
    r.told()
    r.order(22, type="mission", waypoints=[dict(spot(0, 10), alt=9)], speed=60)
    told = r.sent
    check("the speed is held to the mission's", [a[5] for n, a in told if n == "command_long" and a[2] == M.MAV_CMD_DO_CHANGE_SPEED] == [2], told)
    check("height first, then across", [(round(z), round(ma.dist(p, HOME))) for p, z in r.drone.legs] == [(9, 0), (9, 10)], r.drone.legs)
    r.told()
    r.order(22, type="mission", waypoints=[dict(spot(0, 10), alt=9)])
    check("the same order again isn't started again", not r.told())


def bad_radio():
    """What is sent once can be lost."""
    def a_while(r, seconds, north=0, east=0):
        r.told()
        for _ in range(int(seconds / 0.2)):
            r.now += 0.2
            r.haris.last_answer = r.now
            r.beat("haris"), r.fly_at(north, east)
            r.adapter.step()
        return r.sent
    speeds = lambda sent: [a[5] for n, a in sent if n == "command_long" and a[2] == M.MAV_CMD_DO_CHANGE_SPEED]
    r = Rig().handed_over()
    r.order(1, type="mission", waypoints=[dict(spot(0, 20), alt=5)], speed=1)
    check("the speed is asked for until the drone has acknowledged it", speeds(a_while(r, 3)).count(1) >= 2)
    r.hear(M.MAVLink_command_ack_message(M.MAV_CMD_DO_CHANGE_SPEED, 0))
    check("and no longer", not speeds(a_while(r, 3)))
    r.fly_at(east=5)
    r.order(2, type="hold")
    there = targets(a_while(r, 5, east=7))
    check("a hold is repeated, for the place where it was asked for", len(there) >= 6 and all(math.dist(t, (0, 5, 5)) < 0.1 for t in there), there)
    a_while(r, 6, east=5)
    check("but not for ever", not targets(a_while(r, 3, east=5)))
    r.order(3, type="hold")
    r.beat("pilot")
    r.told()
    for _ in range(10):
        r.now += 0.2
        r.beat("pilot"), r.fly_at(east=5)
        r.adapter.step()
    check("nor once the pilot has it", not r.told())
    r = Rig().handed_over()
    r.order(1, type="hold")
    r.order(2, type="mission", waypoints=[dict(spot(0, 20), alt=5)])
    check("nor once it is sent somewhere", not [t for t in targets(a_while(r, 5)) if t[1] < 19])


def bad_gps():
    def flown(r, seconds, bad):
        r.told()
        for _ in range(int(seconds / 0.2)):
            r.now += 0.2
            r.haris.last_answer = r.now
            r.beat("haris"), r.fly_at(east=5), r.gps(fix=1 if bad == "fix" else 3), r.ekf(M.EKF_POS_HORIZ_ABS | (M.EKF_GPS_GLITCHING if bad == "jump" else 0))
            r.adapter.step()
        return r.sent
    for bad in ("fix", "jump"):
        r = Rig().handed_over()
        r.order(1, type="mission", waypoints=[dict(spot(0, 20), alt=5)])
        flown(r, 0.6, bad)
        check("%s: half a second of it changes nothing" % bad, r.drone.legs and not r.adapter.gps_stopped)
        flown(r, 1, bad)
        sent = flown(r, 3, bad)
        check("%s: after a second it is told to stand still, not to go to a place" % bad, set(velocities(sent)) == {(0, 0, 0)} and not targets(sent), sent[-3:])
        check("  and HARIS is told", r.adapter.status["status"] == "failed" and "GPS" in r.adapter.message, (r.adapter.status, r.adapter.message))
        check("  an order is refused meanwhile", r.order(2, type="mission", waypoints=[dict(spot(0, 20), alt=5)])["status"] == "rejected")
        flown(r, 3, None)
        check("  and when it is right again, the drone holds where it is", all(math.dist(p + (z,), (*ma.offset(HOME, 0, 5), 5)) < 1 for p, z in r.drone.legs) and not velocities(flown(r, 2, None)))


def by_hand():
    r = Rig().handed_over()
    r.order(1, type="velocity", vn=0, ve=9, vu=9, yawRate=0, ttl=1)
    v = velocities(r.told())[-1]
    check("manual control is held to the mission's speed and 2 m/s up", v == (0, 2, -2), v)
    r.now += 0.5
    r.fly_at(), r.beat("haris"), r.drone.tick()
    check("it is repeated while it lasts", velocities(r.told()))
    r.now += 0.7
    r.fly_at(), r.beat("haris"), r.drone.tick()
    told = r.told()
    check("and a second after HARIS last asked for it, it stops", not velocities(told) and targets(told) and r.drone.vel is None, told)
    r.fly_at(east=22)
    r.order(2, type="velocity", vn=0, ve=2, vu=0, ttl=1)
    check("not out through the fence", not velocities(r.told()) and "geofence" in r.adapter.message, r.adapter.message)
    r.fly_at(up=19)
    r.order(3, type="velocity", vn=0, ve=0, vu=2, ttl=1)
    check("nor above the greatest height", not velocities(r.told()) and "height" in r.adapter.message, r.adapter.message)
    check("not a number: refused", r.order(4, type="velocity", vn=math.nan, ve=0, vu=0, ttl=1)["status"] == "rejected" and not velocities(r.told()))


def battery():
    for px4, words in ((False, "Battery 1 is low 14.40V used 1500 mAh"), (False, "Battery 1 is critical 14.00V used 1700 mAh"),
                       (True, "Low battery level! Return advised"), (True, "Critical battery level! Land now")):
        r = Rig(px4).handed_over()
        r.order(1, type="mission", waypoints=[dict(spot(0, 10), alt=5)])
        r.told()
        r.text(words)
        r.drone.tick()
        check("\"%s\": HARIS lets go, though the mode hasn't changed" % words, not r.drone.haris_control and not r.drone.legs, r.drone.legs)
        r.beat("other"), r.beat("pilot")
        check("  and a hand-over is refused", "battery" in str(r.drone.hand_over(r.haris.limits)))
    r = Rig().handed_over()
    r.text("Battery 1 is low 14.40V used 1500 mAh")
    r.battery(25)
    r.beat("pilot", armed=False)
    r.beat("pilot", armed=True)
    check("landing and arming again doesn't clear it", r.drone.low_battery)
    r.beat("pilot", armed=False)
    r.boot = 0
    r.fly_at(up=0)
    r.battery(27)
    check("nor does switching it off and on with the same charge", r.drone.low_battery)
    r.boot = 10000
    r.fly_at(up=0)
    r.boot = 0
    r.fly_at(up=0)
    r.battery(100)
    check("a fresh pack does", not r.drone.low_battery)


def packs():
    """After a battery failsafe: charge at the failsafe, volts then, at rest, and after the change, whether it was seen full first."""
    for what, fresh, charge, sagged, rest, after, full, reads in (
            ("a fresh pack after a failsafe at 97%", True, 97, 14.3, 16.1, 16.8, 16.7, 100), ("the same pack put back", False, 97, 14.3, 16.1, 16.2, 16.7, 100),
            ("a flat pack put back", False, 97, 14.0, 15.0, 15.3, 15.2, 100), ("another tired pack", False, 97, 14.0, 15.0, 15.8, 16.7, 100),
            ("six cells, flat, never seen full", False, 97, 20.0, 20.8, 21.2, None, 100), ("a fresh pack after one at 100%", True, 100, 14.3, 15.2, 16.7, 16.7, 100),
            ("no voltage reported", False, 97, None, None, None, None, 100), ("30% at the failsafe, 100% after", True, 30, 14.3, 15.0, 16.8, None, 100),
            ("30%, and still 30%", False, 30, 14.3, 15.0, 15.1, None, 30)):
        r = Rig()
        def power(percent, volts):
            r.hear(M.MAVLink_sys_status_message(0, 0, 0, 0, 65535 if volts is None else round(volts * 1000), 0, percent, 0, 0, 0, 0, 0, 0))
        def boot(ms):
            r.boot = ms
            r.hear(M.MAVLink_attitude_message(ms, 0, 0, 0, 0, 0, 0))
        r.beat()
        boot(60000)
        if full:
            power(100, full)
        power(charge, sagged)
        r.hear(M.MAVLink_statustext_message(M.MAV_SEVERITY_WARNING, b"Battery 1 is low 14.30V used 100 mAh"))
        r.beat(armed=False)
        power(charge, rest)
        r.now += 5
        boot(500)                                       # switched off and on
        power(-1, None)                                 # nothing measured yet
        for _ in range(12):
            r.now += 2
            power(reads, after)
        check("%s: %s" % (what, "taken" if fresh else "refused"), r.drone.low_battery != fresh)


def silence():
    r = Rig().handed_over()
    r.order(1, type="mission", waypoints=[dict(spot(0, 20), alt=5)])
    r.haris.last_answer = r.now
    r.told()
    for _ in range(int(5.5 / 0.25)):
        r.now += 0.2
        r.beat("haris"), r.fly_at(east=5)
        r.adapter.step()
    told = targets(r.told())
    check("HARIS silent for 5 s: it holds where it is", not r.drone.vel and told and abs(told[-1][1] - 5) < 0.1 and r.adapter.lost_haris, told[-2:])


def px4():
    r = Rig(px4=True).hovering()
    check("PX4: a hand-over sends targets first", r.drone.hand_over(r.haris.limits) is None and [n for n, _ in r.told()] == ["set_position_target_global_int"])
    r.now += 1.1
    r.beat(), r.fly_at(), r.drone.tick()
    check("  and asks for OFFBOARD a second later", "command_long" in [n for n, _ in r.told()])
    r.beat("haris")
    r.told()
    gaps, last = [], r.now
    for _ in range(100):
        r.now += 0.05
        r.fly_at(), r.beat("haris"), r.drone.tick()
        if targets(r.told()):
            gaps.append(r.now - last)
            last = r.now
    check("  then a target at least every 0.5 s, or it would leave OFFBOARD", gaps and max(gaps) < 0.5, gaps)


if __name__ == "__main__":
    for part in (limits, hand_over, who_flies, orders, bad_radio, bad_gps, by_hand, battery, packs, silence, px4):
        part()
    print("FAILED: " + ", ".join(failed) if failed else "All passed")
    sys.exit(bool(failed))

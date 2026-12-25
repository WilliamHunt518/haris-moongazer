#!/usr/bin/env python3
"""Checks drone_setup.py against simulated ArduCopters (SITL). No hardware; takes about a minute.

  python tools/vehicles/check_drone_setup.py ~/ardupilot/build/sitl/bin/arducopter ~/ardupilot/Tools/autotest/default_params/copter.parm

SITL gives each instance its own board ID and the same made-up calibration, which is also what two drones look like when one
was copied from the other.
"""
import json
import re
import subprocess
import sys
import tempfile
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from types import SimpleNamespace
from unittest import mock

from pymavlink import mavutil

import drone_setup as ds
import fleet
import no_real_drones

no_real_drones.block()

HERE = Path(__file__).resolve().parent
SITL, DEFAULTS = (Path(p).expanduser().resolve() for p in sys.argv[1:3])
tmp = Path(tempfile.mkdtemp(prefix="drone-setup-check-"))
failed = []


def check(what, ok, output=""):
    print("  ok  " if ok else " FAIL ", what, flush=True)
    if not ok:
        failed.append(what)
        print(output)


class Sim:
    """Instance n, with a list of known drones that it may share. Its settings survive a stop and start, as on a real board."""

    def __init__(self, n, book):
        self.book, self.n, self.dir, self.address = book, n, tmp / ("sim%d" % n), "tcp:127.0.0.1:%d" % (5760 + 10 * n)
        self.dir.mkdir()
        self.start()

    def start(self):
        self.p = subprocess.Popen([str(SITL), "-I%d" % self.n, "--model", "quad", "--defaults", str(DEFAULTS), "--home", "51.5,-0.12,20,0"],
                                  cwd=self.dir, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        time.sleep(1.5)

    def stop(self):
        self.p.kill()
        self.p.wait()

    def restart(self):
        self.stop()
        self.start()

    def setup(self, *args, answers="", wait=True):
        p = subprocess.Popen([sys.executable, "-u", str(HERE / "drone_setup.py"), "--connect", self.address, "--data", str(self.book), *args],
                             stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        if not wait:
            p.stdin.write(answers)
            p.stdin.flush()
            return p
        return p.communicate(answers, timeout=90)[0]

    def params(self):
        b = ds.Board(self.address)
        try:
            b.meet()
            return b.read_all()
        finally:
            b.close()


def alike(a, b, params=None):
    differ = {p: (a[p], b[p]) for p in params or a if not ds.ITS_OWN.match(p) and not ds.same(a[p], b[p])}
    if differ:
        print("       differ:", differ)
    return not differ


def agreed(params, number):
    return not [p for p, v in want.items() if not ds.same(params[p], v)] and params["MAV_SYSID"] == number


def profile(name, **changes):
    d = json.loads((HERE / "drone_profile.json").read_text())
    d["settings"] = [s for s in d["settings"] if s["param"] not in changes] + [{"param": p, "value": v, "what": p} for p, v in changes.items()]
    f = tmp / (name + ".json")
    f.write_text(json.dumps(d))
    return str(f)


want = {p: s["value"] for p, s in ds.Profile(HERE / "drone_profile.json").settings.items()}
OURS = {*want, "MAV_SYSID"}


def usb_ports():
    """Which serial ports it takes for a flight controller."""
    def port(device, vid, pid, description, serial):
        return SimpleNamespace(device=device, vid=vid, pid=pid, description=description, manufacturer=None, product=None, serial_number=serial)
    found = [port("COM5", 0x0483, 0x5740, "USB Serial Device (COM5)", "radio"), port("COM8", 0x1209, 0x5741, "ArduPilot SLCAN (COM8)", "A1"),
             port("COM9", 0x1209, 0x5741, "ArduPilot MAVLink (COM9)", "A1"), port("COM1", None, None, "Bluetooth", None)]
    with mock.patch("serial.tools.list_ports.comports", return_value=found):
        boards, others = ds.flight_controllers()
    check("USB: one flight controller with two ports gives its MAVLink port; a radio is left alone",
          list(boards.values()) == ["COM9"] and others == {"COM5", "COM1"}, (boards, others))


def replugged():
    """A board's port comes and goes, or changes its name, as its bootloader hands over to ArduPilot."""
    ports, opened = {"COM6"}, []

    def board(port, baud):
        opened.append(port)
        if port not in ports:
            raise ds.NoPort("Can't open " + port)
        raise ds.Problem("reached " + port)         # far enough: this check is about ports
    a = SimpleNamespace(data=tmp / "ports", baud=115200, bench=[])
    bench = fleet.Bench(a, ds.Profile(HERE / "drone_profile.json"))
    now = {"A1": "COM6"}
    with mock.patch.object(ds, "flight_controllers", lambda: (dict(now), set())), mock.patch.object(ds, "Board", board), mock.patch.object(ds, "SETTLE", 0):
        ports.clear()
        bench.look()
        gone = bench.cards["A1"]["message"]
        ports.add("COM6")
        bench.look()
        check("USB: a port that isn't there yet is tried again by itself", "Can't open" in gone and bench.cards["A1"]["message"] == "reached COM6", (gone, bench.cards))
        bench.look()
        check("USB: one that was reached isn't opened again", opened == ["COM6", "COM6"], opened)
        now["A1"] = "COM7"
        ports.add("COM7")
        bench.look()
        check("USB: the drone is followed to another port", bench.cards["A1"]["message"] == "reached COM7", bench.cards)
        ports.clear()
        now["A1"] = "COM8"
        for _ in range(10):
            bench.look()
        check("USB: it stops trying a port that stays shut", opened.count("COM8") == 1 + fleet.RETRIES, opened)
    try:
        ds.Board("/dev/no-such-port")
        check("USB: a missing port is recognised as one", False)
    except ds.NoPort:
        check("USB: a missing port is recognised as one", True)


def two_drones(one, two):
    book = one.book
    factory = one.params()
    out = one.setup("--check")
    check("new drone: --check shows differences and changes nothing",
          "to change" in out and alike(one.params(), factory) and not (book / "drones.json").exists(), out)
    out = one.setup(answers="\n\nno\n")
    check("new drone: anything but yes changes nothing",
          "Nothing was changed" in out and alike(one.params(), factory) and not (book / "drones.json").exists(), out)
    out = one.setup(answers="\n\nyes\n")
    after = one.params()
    check("new drone: yes writes the agreed settings", "read back" in out and agreed(after, 1), out)
    check("new drone: no other setting is written", alike(after, factory, factory.keys() - OURS))
    b = max((book / "backups").iterdir(), key=lambda f: f.stat().st_mtime)
    saved = {p: float(v) for p, v in (l.split(",") for l in b.read_text().splitlines() if not l.startswith("#"))}
    check("new drone: the backup is the drone as it was", saved.keys() == factory.keys() and alike(saved, factory), b)
    one.restart()
    out = one.setup()
    check("after a restart it is recognised, with nothing to change", "This is Drone 1" in out and "Nothing to change" in out, out)
    out = two.setup(answers="1\n2\nDrone 2 - SG\nyes\n")
    check("second drone: the clash is explained, and number 1 refused", "Drone 1's number" in out and "already has number 1" in out, out)
    check("second drone: becomes number 2, although the number changes mid-conversation", agreed(two.params(), 2), out)
    check("second drone: identical calibration is reported, not touched", len(re.findall("the same as Drone 1 had", out)) == 2, out)
    two.restart()
    out = two.setup()
    check("second drone: after a restart it is Drone 2 - SG, with nothing to change",
          "This is Drone 2 - SG (number 2)" in out and "Nothing to change" in out, out)


def going_wrong(sim):
    factory = sim.params()
    out = sim.setup("--profile", profile("missing", NOT_A_SETTING=1), answers="\n\nyes\n")
    check("firmware without one of the settings: nothing written", "has no NOT_A_SETTING" in out and alike(sim.params(), factory), out)
    out = sim.setup("--profile", profile("refused", FLTMODE1=300), answers="\n\nyes\n")
    check("a refused value: the others are put back", "put the other settings back" in out and alike(sim.params(), factory), out)
    out = sim.setup("--profile", profile("high", RTL_ALT_M=24))
    check("a return height too close to the fence is refused", "2 m below the geofence" in out, out)
    p = sim.setup(answers="yes\n", wait=False)
    lines = []
    for line in p.stdout:
        lines.append(line)
        if "to change" in line:
            break
    time.sleep(1.5)
    sim.stop()
    out = "".join(lines) + p.communicate(timeout=60)[0]
    sim.start()
    now = sim.params()
    part = [p for p, v in want.items() if ds.same(now[p], v) and not ds.same(factory[p], v)]
    check("cable pulled half way (%d written): it says so" % len(part), 0 < len(part) and "STOPPED" in out and "read back" not in out, out)
    sim.setup(answers="yes\n")
    check("plugging it in again finishes the job", agreed(sim.params(), 1))


def undo_and_armed(sim):
    factory = sim.params()
    sim.setup(answers="7\nSeven\nyes\n")
    was = sim.params()
    out = sim.setup("--undo", answers="yes\n")
    check("undo puts the old settings and number back", agreed(was, 7) and alike(sim.params(), factory), out)

    sim.setup(answers="yes\n")
    first = min((sim.book / "backups").iterdir(), key=lambda f: f.stat().st_mtime)
    plain = tmp / "someone-elses.param"             # as Mission Planner writes it: no board ID
    plain.write_text("".join(l + "\n" for l in first.read_text().splitlines() if not l.startswith("#")))
    other = tmp / "other-drone.param"
    other.write_text(re.sub("board [0-9A-F]{4}", "board FFFF", first.read_text()))
    out = sim.setup("--restore", str(other), answers="yes\n")
    check("another drone's backup is refused", "from another drone" in out and agreed(sim.params(), 7), out)
    out = sim.setup("--restore", str(plain), answers="yes\n")
    check("a whole backup goes back, and the drone leaves the list",
          "doesn't say which drone" in out and alike(sim.params(), factory) and not ds.Book(sim.book).drones, out)
    m = mavutil.mavlink_connection(sim.address, source_system=255)
    m.wait_heartbeat()
    armed, end = False, time.time() + 60
    while not armed and time.time() < end:
        m.mav.command_long_send(m.target_system, 1, mavutil.mavlink.MAV_CMD_COMPONENT_ARM_DISARM, 0, 1, 21196, 0, 0, 0, 0, 0)
        x = m.recv_match(type="HEARTBEAT", blocking=True, timeout=2)
        armed = bool(x and x.base_mode & mavutil.mavlink.MAV_MODE_FLAG_SAFETY_ARMED)
    m.close()
    out = sim.setup(answers="\n\nyes\n")
    check("an armed drone is refused", armed and "ARMED" in out and "to change" not in out, (armed, out))


sims = []
try:
    usb_ports()
    replugged()
    sims = [Sim(1, tmp / "a"), Sim(2, tmp / "a"), Sim(3, tmp / "b"), Sim(4, tmp / "c")]
    with ThreadPoolExecutor() as pool:
        jobs = [pool.submit(two_drones, *sims[:2]), pool.submit(going_wrong, sims[2]), pool.submit(undo_and_armed, sims[3])]
    for j in jobs:
        j.result()
finally:
    for s in sims:
        s.stop()
print("\n%s" % ("%d FAILED" % len(failed) if failed else "All passed"))
sys.exit(bool(failed))

#!/usr/bin/env python3
"""Checks that no check can reach a real drone. No drone, no simulator; a few seconds.

  python tools/vehicles/check_no_real_drones.py

A pseudo-terminal plays the drone's serial port, and anything written to it is seen here. Windows has none: there a port that
doesn't exist stands in, which must be refused by the block and not by Windows.
"""
import os
import subprocess
import sys
import tempfile
from pathlib import Path
from types import SimpleNamespace
from unittest import mock

from serial.tools import list_ports

import drone_setup as ds
import fleet
import no_real_drones

HERE = Path(__file__).resolve().parent
OPEN = "import sys; from pymavlink import mavutil; mavutil.mavlink_connection(sys.argv[1], baud=115200).write(b'touched')"
failed = []


def check(what, ok, seen=""):
    print("  ok  " if ok else " FAIL ", what, "" if ok else seen, flush=True)
    if not ok:
        failed.append(what)


def run(*command):
    r = subprocess.run([sys.executable, *map(str, command)], capture_output=True, text=True, stdin=subprocess.DEVNULL, timeout=60)
    return r.stdout + r.stderr


def written():
    """What has reached the pretend drone since the last time."""
    out = b""
    while drone is not None:
        try:
            out += os.read(drone, 1000)
        except OSError:                         # nothing more
            break
    return out


if os.name == "nt":
    drone, port = None, "COM250"
else:
    drone, end = os.openpty()
    os.set_blocking(drone, False)
    port = os.ttyname(end)
plugged_in = SimpleNamespace(device=port, vid=0x1209, pid=0x5740, description="ArduPilot", manufacturer="ArduPilot", product="Flight controller",
                             serial_number="1", hwid="USB VID:PID=1209:5740")

with mock.patch.object(list_ports, "comports", lambda: [plugged_in]):
    if drone is not None:
        run("-c", OPEN, port)
        check("without the block, the pretend drone can be written to", written() == b"touched")
    check("without the block, the pretend drone is seen as plugged in", ds.flight_controllers()[0] == {"1": port}, ds.flight_controllers())

    no_real_drones.block()
    check("with the block, no drone is seen as plugged in", not any(ds.flight_controllers()), ds.flight_controllers())
    ports = fleet.Ports(SimpleNamespace(fake_ports=None, data=tempfile.mkdtemp()))
    ports.look()
    check("with the block, the Drones page's helper sees no ports", not ports.now, ports.now)
    try:
        ds.Board(port)
        said = "opened"
    except Exception as e:
        said = str(e)
    check("with the block, the set-up code can't open the port", "never touch a real drone" in said, said)

for what, command in (("a program that opens it itself", ("-c", OPEN, port)),
                      ("the set-up program, told to write", (HERE / "drone_setup.py", "--connect", port, "--data", tempfile.mkdtemp())),
                      ("a program started by another", ("-c", "import subprocess, sys; subprocess.run([sys.executable, '-c', *sys.argv[1:]])", OPEN, port))):
    said = run(*command)
    check("with the block, the port can't be opened by " + what, "never touch a real drone" in said, said[-600:])
check("with the block, nothing has reached the pretend drone", written() == b"")

with tempfile.TemporaryDirectory() as other:
    (Path(other) / "sitecustomize.py").write_text("print('the other one')")
    with mock.patch.dict(os.environ, PYTHONPATH=os.pathsep.join([os.environ["PYTHONPATH"], other])):
        said = run("-c", OPEN, port)
    check("a computer's own sitecustomize.py is still read", "the other one" in said and "never touch a real drone" in said, said[-600:])

for f in sorted(HERE.glob("check_*.py")):
    text = f.read_text(encoding="utf-8")
    if f.name != Path(__file__).name:
        check("%s blocks real drones" % f.name, "\nno_real_drones.block()\n" in text)

print("All passed" if not failed else "%d FAILED" % len(failed))
sys.exit(1 if failed else 0)

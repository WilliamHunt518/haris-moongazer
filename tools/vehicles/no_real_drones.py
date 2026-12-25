"""Keeps the checks away from real drones. Some of them write settings, and the helper reads whatever is plugged in by USB.

Every check calls block() before it does anything else. It blocks serial ports in pyserial itself, in this program and in all
that it starts, so no part of HARIS has to remember that it is being checked. Simulated drones are reached over the network.
"""
import os
import runpy
import subprocess
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
FOLDER = HERE / "no_serial"
TRY = """
try:
    import serial
    from serial.tools import list_ports
except ImportError:
    print("blocked")
else:
    try:
        serial.Serial("a port that isn't there")
    except serial.SerialException as e:
        print("blocked" if "never touch a real drone" in str(e) and not list_ports.comports() else "open")
"""


def block():
    runpy.run_path(str(FOLDER / "sitecustomize.py"))
    os.environ["PYTHONPATH"] = os.pathsep.join([str(FOLDER)] + [p for p in [os.environ.get("PYTHONPATH")] if p])
    # A Python set up to ignore PYTHONPATH would leave the ports open without a word, so one is asked
    said = subprocess.run([sys.executable, "-c", TRY], capture_output=True, text=True, timeout=60)
    if said.stdout.strip() != "blocked":
        sys.exit("Nothing was checked: this computer's serial ports could not be blocked, and a real drone may be on one.\n" + said.stdout + said.stderr)

#!/usr/bin/env python3
"""The helper behind HARIS's Drones page (fleet.html): sets drones up over USB, and lets known ones join by themselves.

Needs pymavlink and pyserial (pip install pymavlink pyserial). Start HARIS, then this, then open the page:

  python tools/vehicles/fleet.py                 # http://localhost:44101/fleet.html

  * USB: a flight controller that is plugged in is recognised, backed up and compared with the agreed settings. Nothing is
    written until you press the button on the page. All of that is drone_setup.py's code, with the same checks.
    calibrate.py takes you through calibrating the compass and the motion sensor.
  * Radio links: one mavlink_adapter.py runs for each link listed on the page, one drone per link. When a drone that has
    been set up is switched on, it joins the HARIS mission under its own name. One that hasn't been set up doesn't join.
  * Joining is not flying: the pilot takes off, and HARIS gets control only when someone presses Hand over (the adapter's
    "go", with all its checks). The drone's mode switch still takes it back.

  * The signal page (range.html) shows how well each radio is doing, on a phone. range_walk.py records range walks for it.

The list of drones, the backups, the range walks and the list of links stay on this computer, in local-data/drones (ignored by git).
"""
import argparse
import collections
import hashlib
import json
import os
import queue
import re
import subprocess
import sys
import threading
import time
import traceback
import urllib.request
from pathlib import Path

import calibrate
import drone_setup as ds
import flight_log
import range_walk
import remote_check
import battery_values
import noise_filter
import own_sets
import quicktune
import starting_values as sv
import test_flight

HERE = Path(__file__).resolve().parent
LINK_ADDRESS = re.compile(r"(COM\d{1,3}|/dev/[\w./-]{1,60}|(tcp|udp|udpin|udpout):[\w.-]{1,60}:\d{1,5})$")


RESTART = 8                     # seconds a flight controller is given to restart before we look for it again
MOTOR_POWER = [6, 9, 12]        # percent of the motor range; the next one only after the person says nothing turned
MOTOR_SECONDS = 2.0
RETRIES = 3             # for a USB port that isn't ready yet

# What the helper has been doing, line by line, for the page's "Details" panel: [when, what, how many times running]
TRAIL = collections.deque(maxlen=300)
HIDDEN = []                                                         # words that must never be shown, such as the server's key
POSITION = re.compile(r"-?\d{1,3}\.\d{4,}\s*[,; ]\s*-?\d{1,3}\.\d{4,}")   # a latitude and longitude: where the drones fly stays private


def trail(text, busy=False):
    text = POSITION.sub("(position)", str(text).strip())
    for word in HIDDEN:
        text = text.replace(word, "(hidden)")
    if TRAIL and TRAIL[-1][1] == text:
        TRAIL[-1][0], TRAIL[-1][2] = time.strftime("%H:%M:%S"), TRAIL[-1][2] + 1
    elif text:
        TRAIL.append([time.strftime("%H:%M:%S"), text, 1])
        print("%s  %s" % (TRAIL[-1][0], text), flush=True)
        keep(text)


KEPT = {"folder": None}


def keep(text):
    """Every details line also goes to a file for the day (helper-log/2026-12-24.log in the data folder), so that what was written
    to a drone, and when, outlasts a restart of this helper. The lines have no positions or keys in them (see trail)."""
    if KEPT["folder"]:
        try:
            Path(KEPT["folder"]).mkdir(parents=True, exist_ok=True)
            with open(Path(KEPT["folder"]) / (time.strftime("%Y-%m-%d") + ".log"), "a", encoding="utf-8") as f:
                f.write("%s  %s\n" % (time.strftime("%H:%M:%S"), text))
        except OSError:
            pass                                    # a full disk mustn't stop the helper


class Ports:
    """What the serial ports of this computer are doing, so that the page can say why a radio isn't there. On Windows a
    Bluetooth serial port disappears when the laptop's Bluetooth is switched off, which looks like nothing at all happening."""

    RADIO = ("Add-Type -AssemblyName System.Runtime.WindowsRuntime;"
             "$m=[System.WindowsRuntimeSystemExtensions].GetMethods()|?{$_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and "
             "$_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1'}|select -First 1;"
             "[Windows.Devices.Radios.Radio,Windows.System.Devices,ContentType=WindowsRuntime]|Out-Null;"
             "$t=$m.MakeGenericMethod([System.Collections.Generic.IReadOnlyList[Windows.Devices.Radios.Radio]]).Invoke($null,"
             "@([Windows.Devices.Radios.Radio]::GetRadiosAsync()));$t.Wait(4000)|Out-Null;"
             "$t.Result|?{$_.Kind -eq 'Bluetooth'}|%{$_.State}")

    def __init__(self, a):
        self.fake, self.file = a.fake_ports, Path(a.data) / "port-kinds.json"
        self.windows = os.name == "nt" or bool(self.fake)
        # What each port was when it was last seen, "bluetooth" or "usb": a port that has gone can't be asked
        self.kinds = json.loads(self.file.read_text(encoding="utf-8")) if self.file.exists() else {}
        old = Path(a.data) / "bluetooth-ports.json"
        if old.exists():
            self.kinds.update({p: "bluetooth" for p in json.loads(old.read_text(encoding="utf-8")) if p not in self.kinds})
        self.now, self.radio, self.looked, self.asked, self.asking = {}, None, 0.0, 0.0, False

    @staticmethod
    def name(address):
        return address.split(",")[0].upper() if address.upper().startswith("COM") else address.split(",")[0]

    def look(self):
        if time.time() - self.looked < 2:
            return
        self.looked = time.time()
        try:
            if self.fake:
                told = json.loads(Path(self.fake).read_text(encoding="utf-8"))
                ports, self.radio = told.get("ports", []), told.get("radio")
            else:
                from serial.tools import list_ports
                ports = [{"device": p.device, "hwid": p.hwid or "", "description": p.description or ""} for p in list_ports.comports()]
        except (OSError, ValueError, ImportError):
            return
        self.now = {self.name(p["device"]): p for p in ports}
        seen = {d: "bluetooth" if "BTHENUM" in p["hwid"].upper() else "usb" for d, p in self.now.items()
                if "BTHENUM" in p["hwid"].upper() or "USB" in p["hwid"].upper()}
        if any(self.kinds.get(d) != kind for d, kind in seen.items()):     # remembered, so that it is still known once it has gone
            self.kinds.update(seen)
            self.file.parent.mkdir(parents=True, exist_ok=True)
            self.file.write_text(json.dumps(self.kinds, indent=1, sort_keys=True), encoding="utf-8")

    def ask_radio(self):
        """Whether the laptop's Bluetooth is switched on, asked of Windows itself, in the background: on, off or None (can't tell)."""
        if self.fake or os.name != "nt" or self.asking or time.time() - self.asked < 6:
            return
        self.asking, self.asked = True, time.time()

        def ask():
            try:
                out = subprocess.run(["powershell", "-NoProfile", "-NonInteractive", "-Command", self.RADIO], capture_output=True,
                                     text=True, timeout=12, creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0)).stdout.split()
                self.radio = "on" if "On" in out else "off" if out and set(out) <= {"Off", "Disabled"} else None
            except (OSError, subprocess.SubprocessError):
                self.radio = None
            finally:
                self.asking = False
        threading.Thread(target=ask, daemon=True).start()

    def about(self, address):
        """For a link on a serial port: is the port there, is it a Bluetooth or a USB one, and is the laptop's Bluetooth on."""
        if re.match(r"(tcp|udp)", address):
            return None
        there, name = self.name(address) in self.now, self.name(address)
        kind = self.kinds.get(name)
        if not there and kind != "usb":
            self.ask_radio()
        return {"present": there, "bluetooth": kind == "bluetooth", "usb": kind == "usb", "radio": None if there or kind == "usb" else self.radio}

    def offers(self, taken):
        """Bluetooth serial ports that could be the remote: the outgoing ones, which carry the other device's address."""
        return [{"port": p["device"], "name": p["description"]} for d, p in sorted(self.now.items())
                if "BTHENUM" in p["hwid"].upper() and "&000000000000_" not in p["hwid"] and d not in taken]


def digest(changes):
    """Names exactly the changes that were shown, so that the button can't approve different ones."""
    return hashlib.sha256(json.dumps(sorted((p, "%.6g" % v) for p, v in changes.items())).encode()).hexdigest()[:16]


def lands_at(drone):
    """The share of its battery at which this drone lands or comes home by itself, from the Battery choice kept for it: 0.25 for
    2000 mAh with 500 left counting as low. None if no pack has been chosen for it."""
    b = drone.get(battery_values.KEY) or {}
    if not b.get("capacity"):
        return None
    return round((b.get("low") or battery_values.default_low(b["capacity"])) / b["capacity"], 3)


STUCK, STUCK_AT_START = 10, 45      # seconds without a report before an adapter counts as stuck; opening a Bluetooth port is slow
SILENT_PORT = 25                    # seconds with nothing at all arriving before a link's port is opened afresh
# A drone in the air can't wait that long. For FLYING_FOR seconds after a link last reported an armed drone the waits are these.
# A working link brings a report and the radio's own chatter every second, so neither is reached while the link is healthy; a
# drone that is merely out of radio range still leaves the radio chattering, and its port is left alone
STUCK_FLYING, SILENT_FLYING, FLYING_FOR = 4, 5, 120


class Link:
    """One radio link and the adapter that runs on it."""

    def __init__(self, address, a):
        self.address, self.a = address, a
        self.p, self.state, self.log, self.next_start, self.quiet = None, {}, [], 0.0, False
        self.told, self.began, self.why = 0.0, 0.0, None     # when the adapter last reported, when it was started, why it was restarted
        self.armed_at = 0.0                                  # when it last reported an armed drone

    def tend(self, keep=False):
        """Starts the adapter, and starts it again if it stopped or if its drone has gone for good (unless keep)."""
        now = time.time()
        if self.p and self.p.poll() is None:
            # It reports once a second. One that has stopped reporting is stuck, most likely in a write to a port whose other end
            # has gone: what it last said is not news, and only a fresh start opens the port again
            flying = now - self.armed_at < FLYING_FOR
            if now - max(self.told, self.began) > ((STUCK_FLYING if flying else STUCK) if self.told > self.began else STUCK_AT_START):
                self.again("it had stopped reporting for %d seconds" % (now - max(self.told, self.began)), kill=True)
            # A port that brings nothing at all, not even the radio's own chatter, may be a connection that has died quietly
            # (a Bluetooth port after the remote was switched off and on). Opening it afresh costs two seconds
            elif (self.state.get("silent") or 0) > (SILENT_FLYING if flying else SILENT_PORT):
                self.again("nothing at all had arrived on the port for %d seconds" % self.state["silent"])
            # It listens to one drone only. If that one was landed and has been silent a while, make room for another
            elif not keep and self.state.get("heard") and self.state["heard"] > 30 and not self.state.get("armed"):
                self.stop()
            return
        self.state = {}
        if now < self.next_start:
            return
        # While a drone is in the air a port that won't open is tried again every second, not every five
        self.next_start, self.began = now + (1 if now - self.armed_at < FLYING_FOR else 5), now
        if not self.quiet:                          # said once, not at every try of a port that isn't there
            trail("[%s] Starting the adapter that listens on this link; it is tried again every 5 seconds until it answers" % self.address)
        self.quiet = True
        self.p = subprocess.Popen([sys.executable, "-u", str(HERE / "mavlink_adapter.py"), "--fleet", "--connect", self.address,
                                   "--server", self.a.server, "--data", str(self.a.data), *(["--key", self.a.key] if self.a.key else [])],
                                  stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                  text=True, encoding="utf-8", errors="replace", env=dict(os.environ, PYTHONIOENCODING="utf-8"))
        threading.Thread(target=self.read, args=(self.p,), daemon=True).start()

    def read(self, p):
        for line in p.stdout:
            line = line.rstrip()
            if line.startswith("@{"):
                if p is self.p:
                    self.state, self.told = json.loads(line[1:]), time.time()
                    if self.state.get("armed"):
                        self.armed_at = self.told
                    if self.state.get("radio") or self.state.get("heard") is not None:
                        self.quiet = self.why = False       # it works again: the next trouble is worth saying
            elif line:
                self.log = (self.log + [line])[-30:]
                # Of a Python error the last line says what went wrong; of an answer from HARIS, the first. The adapter's own
                # clock is left out, so that the same thing said again is counted, not listed again
                if not re.match(r"\s|Traceback|\^|[{}\"]", line):
                    trail("[%s] %s" % (self.address, re.sub(r"^\[ *[\d.]+\] ", "", line).rstrip(" {")))

    def type(self, line):
        if self.p and self.p.poll() is None:
            self.p.stdin.write(line + "\n")
            self.p.stdin.flush()

    def again(self, why, kill=False):
        """Stops an adapter that can't be hearing anything, so that the next round starts one on a freshly opened port."""
        if not self.why:                            # said once, not every half minute while the remote is simply off
            trail("[%s] Opening this link again: %s" % (self.address, why))
        self.why = why
        if kill and self.p:
            self.p.kill()                           # it is stuck, so it won't leave when asked
        self.stop()
        self.next_start = 0.0

    def stop(self):
        p, self.p, self.state = self.p, None, {}
        if p and p.poll() is None:
            try:
                p.stdin.close()                 # the adapter leaves tidily when nobody is listening to it
                p.wait(6)
            except (OSError, subprocess.TimeoutExpired):
                p.kill()

    def view(self, ports=None):
        state, late = dict(self.state), time.time() - self.told
        if state and late > 3:
            # Never show an old report as now: the times in it have grown since, and the radio isn't known to be on
            state["heard"] = None if state.get("heard") is None else round(state["heard"] + late, 1)
            state.update(radio=False, radioLinked=None, stale=round(late))
        return dict(state, address=self.address, running=bool(self.p and self.p.poll() is None), log=self.log[-6:],
                    port=ports.about(self.address) if ports else None)


class Session:
    """Everything each drone reported while this helper ran, one line a second, written as it happens so that nothing is lost
    if the computer sleeps or the helper is closed. local-data/drones/sessions/<when it started>/<drone>.csv"""

    COLUMNS = ("time", "lat", "lng", "height_m", "mode", "armed", "control", "battery", "satellites", "drone_to_remote_dbm", "remote_to_drone_dbm",
               "received_percent")

    def __init__(self, folder):
        self.folder, self.files = folder / time.strftime("%Y-%m-%d %H%M%S"), {}

    def sample(self, links):
        for link in links:
            v = link.view()
            if not v.get("board") or v.get("heard") is None or v["heard"] > 3:
                continue
            name = re.sub(r"[^\w -]", "_", v.get("name") or "Drone")
            if name not in self.files:
                self.folder.mkdir(parents=True, exist_ok=True)
                self.files[name] = open(self.folder / (name + ".csv"), "a", encoding="utf-8", newline="", buffering=1)
                self.files[name].write(",".join(self.COLUMNS) + "\n")
            s = v.get("signal") or {}
            lat, lng = s.get("position") or ("", "")
            row = (time.strftime("%Y-%m-%d %H:%M:%S"), lat, lng, v.get("alt"), v.get("mode"), v.get("armed"), v.get("control"), v.get("battery"),
                   v.get("satellites"), s.get("down"), s.get("up"), s.get("received"))
            self.files[name].write(",".join("" if x is None else str(x) for x in row) + "\n")


class Bench:
    """Flight controllers on USB. Everything here runs on the main thread, one drone at a time."""

    def __init__(self, a, profile):
        self.a, self.profile, self.cards = a, profile, {}
        self.tries = {}                                             # how often each one's port was tried again by itself
        self.restarting = {}                                        # key: (when we restarted it, what to say once it is back)
        self.calibrating, self.signals = None, queue.Queue()        # what the page presses during a calibration
        self.stop_log = threading.Event()                           # the page's Stop while a flight log is being read
        self.motor, self.stop_motor = {}, threading.Event()         # key: a motor check under way; set to end a spin early
        self.doing = None                                           # the card whose drone is being talked to now
        ds.Board.note = staticmethod(self.note)

    def note(self, text, busy=False):
        """From the cable (drone_setup.Board): goes on the list of what was done, and on the card while it is still going on."""
        trail(text)
        card = self.cards.get(self.doing)
        if busy and card and card.get("stage") == "busy" and not card.get("spinning"):
            self.cards[self.doing] = dict(card, message=text + "...")

    def look(self):
        boards, _ = ds.flight_controllers()
        boards.update({b: b for b in self.a.bench})
        for key in [k for k in self.cards if k not in boards]:
            del self.cards[key]
        for key, port in boards.items():
            card = self.cards.get(key)
            since, done = self.restarting.get(key, (0, None))
            back = since and (not card or card["port"] != port or time.time() - since > RESTART)
            if time.time() - since > 10 * RESTART:
                self.restarting.pop(key, None)                      # it never came back while we looked
            if not back and card and card["port"] == port and not (card.get("noPort") and self.tries.get(key, 0) < RETRIES):
                continue
            # New, back after we restarted it, back on another port after its bootloader, or its port wasn't there a moment ago
            self.tries[key] = self.tries.get(key, 0) + 1 if card and card["port"] == port and not back else 0
            self.cards[key] = dict({"key": key, "port": port}, **({"done": (done or "") + " HARIS restarted the drone, so there's no need to unplug it."} if back else {}))
            if back:
                del self.restarting[key]
            if port not in self.a.bench:
                time.sleep(ds.SETTLE)
            self.inspect(key)

    def card(self, key, **more):
        if key in self.cards:
            # Replaced, not changed, because the other thread may be sending it
            self.cards[key] = dict({k: v for k, v in self.cards[key].items() if k in ("key", "port", "done")}, **more)

    def on_board(self, key, work, busy):
        """Opens the drone, reads it, and runs work(board, book, params). Problems end up on the card."""
        port = self.cards[key]["port"]
        self.card(key, stage="busy", message=busy)
        self.doing = key
        trail(busy.rstrip("."))
        board = None
        try:
            board = ds.Board(port, self.a.baud)
            board.meet()
            if board.armed:
                raise ds.Problem("The drone is ARMED. Disarm it, take the props off, and plug it in again.")
            work(board, ds.Book(self.a.data), board.read_all())
        except (ds.Problem, OSError, ValueError) as e:
            trail("Stopped: %s" % e)
            self.card(key, stage="problem", message=str(e), noPort=isinstance(e, ds.NoPort))
        finally:
            self.doing = None
            if board:
                board.close()

    def show(self, key, board, book, params, done=None, saved=None, trouble=None, replug=False):
        """Puts the state of the drone on its card."""
        known = book.drones.get(board.id)
        # A set that HARIS wrote and that was then unticked is still on the drone: the old values have to go back first
        for i, e in self.profile.extras.items():
            if (known and i not in (known.get("extras") or []) and i not in (known.get("putBack") or {}) and self.before_set(known, i)
                    and all(params.get(p) == s["value"] for p, s in e["settings"].items())):
                known["putBack"] = dict(known.get("putBack") or {}, **{i: self.before_set(known, i)})
                book.save()
        # A set that was taken off this drone is done with once the drone has its old values again
        # (a setting the drone hides again because its switch went back off counts as back, and can't be asked for)
        for old in ((known or {}).get("putBack") or {}).values():
            for p in [p for p in old if ds.hidden(p, params)]:
                del old[p]
        back = [i for i, old in ((known or {}).get("putBack") or {}).items() if all(p in params and ds.same(params[p], v) for p, v in old.items())]
        for i in back:
            known["putBack"].pop(i)
            (known.get("setUndo") or {}).pop(i, None)
        if back:
            book.save()
        if known and self.own_seen(known, params) | own_sets.settle(known, params):
            book.save()
        wanted = ds.changes(params, self.profile.values(known), self.profile, board.firmware)
        clash = book.owner(board.sysid, other_than=board.id)
        self.cards[key]["done"] = done or self.cards[key].get("done")
        if replug and board.restart():
            # No unplugging needed. look() reads it again once it is back
            self.restarting[key] = (time.time(), self.cards[key]["done"])
            return self.card(key, stage="busy", name=known["name"] if known else None, number=known["number"] if known else None,
                             message="Restarting the drone, so that the changes take effect...")
        due = [ds.SENSORS[x] for x in ds.to_calibrate(board.id, ds.calibration(params), ds.calibrations(book))]
        # The one thing the person does next. Everything else on the card is HARIS's doing, or for later
        if not known:
            step = "Check the number and name below, tick the box and press Set up this drone."
        elif wanted and any(p in old for old in (known.get("putBack") or {}).values() for p in wanted):
            step = ("This drone still has the settings of \"%s\", which was taken off it. Look at the old values below, tick the box "
                    "and press Write to put them back." % self.set_name(next(iter(known["putBack"]))))
        elif wanted:
            step = "Look at the %s below, tick the box and press Write." % ("setting" if len(wanted) == 1 else "%d settings" % len(wanted))
        elif replug:
            step = "Unplug the drone and plug it in again."
        elif due:
            step = "Calibrate the %s: open Calibrate below.%s" % (due[0], " Then the %s." % due[1] if len(due) > 1 else "")
        elif not self.motors_ok(known, params):
            step = "Check the motors, with the props off: open Motor check below."
        elif not self.remote_ok(known, params):
            step = "Check the remote against this drone: open Remote check below."
        else:
            step = None
        if known:
            # Kept with the drone, for the adapter: HARIS doesn't take a drone whose list has something open
            still = [r["what"] for r in self.ready(known, params, wanted, due) if not r["done"]]
            if known.get("open") != still:
                known["open"] = still
                book.save()
        self.card(key, stage="new" if not known else "differs" if wanted else "right", board=board.id, firmware=board.firmware,
                  name=known["name"] if known else None, number=known["number"] if known else book.free_number(board.sysid),
                  clash="It calls itself number %d, which is %s's number." % (board.sysid, clash["name"]) if clash and not known else None,
                  changes=self.rows(wanted, params), approve=digest(wanted),
                  calibrate=due, step=step, frame=ds.frame(params), guide=known.get("guide") if known else None,
                  motors=dict(known.get("motors") or {}, current=self.motors_ok(known, params)) if known else None,
                  remote=dict(known.get("remote") or {}, current=self.remote_ok(known, params)) if known else None,
                  ready=self.ready(known, params, wanted, due) if known else None,
                  log=flight_log.now_differs(known["log"], params) if known and known.get("log") else None,
                  motorCheck=self.motor_state(key, params) if known else None,
                  extras=[{"id": i, "name": e["name"], "why": e.get("why"), "on": i in (known.get("extras") or []),
                           "goingBack": i in (known.get("putBack") or {}),
                           "canPutBack": i in (known.get("extras") or []) and bool(self.before_set(known, i))}
                          for i, e in self.profile.extras.items()] if known else [],
                  own=self.own_state(known, params) if known else None,
                  todo=ds.left_to_do(board, book, dict(params, **wanted), False), complaints=board.own_checks(),
                  backups=self.backups(board.id), saved=saved, trouble=trouble)

    def before_set(self, drone, name):
        """What this drone had before one of its own sets was written to it, as far as HARIS knows: {setting: value}."""
        if (drone.get("setUndo") or {}).get(name):
            return drone["setUndo"][name]
        if name in own_sets.BY_NAME:
            return {}
        # A drone set up before that record was kept: what its last setup changed, if that was this set
        mine = self.profile.extras[name]["settings"]
        old = {p: v for p, v in (drone.get("undo") or {}).items() if p in mine}
        return old if any(v != mine[p]["value"] for p, v in old.items()) else {}

    def set_name(self, name):
        return own_sets.BY_NAME[name].TITLE if name in own_sets.BY_NAME else self.profile.extras[name]["name"]

    def own_state(self, known, params):
        """The sets worked out for this drone alone, as the card shows them: {name: what was chosen, whether the drone has it,
        and whether it can be taken off}."""
        out = {}
        for m in own_sets.ALL:
            t = known.get(m.KEY) or {}
            on = own_sets.on(t, params)
            # Settled once, and the drone has something else now: not HARIS's to put right. The card asks which is right
            differs = [{"what": self.profile.about(p)["what"], "kept": self.profile.show(p, v), "now": self.profile.show(p, params[p])}
                       for p, v in (t.get("values") or {}).items() if p in params and not ds.same(params[p], v)] if t and not t.get("pending") else []
            out[m.NAME] = {"chosen": {k: v for k, v in t.items() if k not in own_sets.META} if t else None,
                           "pending": bool(t.get("pending")), "differs": differs,
                           "says": m.says(t) if t else None, "on": on, "when": t.get("when"), "from": t.get("beforeFrom"),
                           "more": len(t.get("all") or {}) - len(t.get("values") or {}) if t else 0,
                           "count": len(t.get("values") or {}),
                           "toWrite": sum(1 for p, v in (t.get("values") or {}).items() if p in params and not ds.same(params[p], v)),
                           "goingBack": m.NAME in (known.get("putBack") or {}),
                           "canPutBack": bool(t) and bool(self.before_set(known, m.NAME))}
        out[sv.NAME]["sizes"] = [{"id": i, "name": z["name"]} for i, z in sv.SIZES.items()]
        noise = (known.get("log") or {}).get("noise")
        ok, why = noise_filter.usable(noise)
        out[noise_filter.NAME].update(measured=noise if ok else None, why=why,
                                      would=noise_filter.says(noise_filter.choice({}, known)) if ok else None,
                                      at=round(noise_filter.choice({}, known)["throttle"] * 100) if ok else None)
        open_, lines = quicktune.unlocked(known)
        out[quicktune.NAME].update(unlocked=open_, lines=[{"what": w, "done": d} for w, d in lines], scriptOn="QUIK_ENABLE" in params,
                                   scripts=params.get("SCR_ENABLE") == 1, script=known.get("quikScript"),
                                   axes=[{"id": i, "name": n} for i, n in quicktune.AXES.items()], channels=list(quicktune.CHANNELS),
                                   free=[n for n in quicktune.CHANNELS if params.get("RC%d_OPTION" % n) == 0],
                                   plans=[{"seconds": n, "says": quicktune.plan_words(n)} for n in (60, 70, 90, 120, 180, 300)])
        return out

    def tune_script(self, key, x):
        """Fetches ArduPilot's tuning script for this drone's firmware and puts it on the drone's memory card, then restarts the
        drone so that it loads. The script does nothing until its own switch setting is written, which is a separate press."""
        def work(board, book, params):
            known = book.drones.get(board.id)
            if not known or board.id != x.get("board"):
                raise ds.Problem("This isn't the drone you were looking at, or it hasn't been set up yet. Check it again.")
            if not quicktune.unlocked(known)[0]:
                raise ds.Problem(quicktune.ASK)
            try:
                path = quicktune.fetch(Path(self.a.data) / "scripts", board.firmware)
                trail("Tuning script for %s: %s, fingerprint %s" % (board.firmware, path.name, quicktune.fingerprint(path)))
                self.card(key, stage="busy", name=known["name"], number=known["number"], message="Copying the tuning script to the drone's memory card and reading it back...")
                where = quicktune.put(board, path)
            except (ValueError, OSError) as e:
                raise ds.Problem("The tuning script isn't on the drone: %s" % e)
            trail("The script is on the drone at %s and reads back the same" % where)
            known["quikScript"] = {"file": path.name, "fingerprint": quicktune.fingerprint(path), "where": where, "when": time.strftime("%Y-%m-%d %H:%M")}
            book.save()
            self.show(key, board, book, params, replug=params.get("SCR_ENABLE") == 1,
                      done="The tuning script is on the drone's memory card (%s). It does nothing until its settings below are written." % where)
        self.cards[key].pop("done", None)
        self.on_board(key, work, "Fetching ArduPilot's tuning script for this firmware...")

    @staticmethod
    def own_seen(known, params):
        """Some settings only show once another is switched on (the noise filter's, for one). Each look at the drone moves the
        ones it shows now into what is agreed for it. Returns whether the record changed."""
        changed = False
        for m in own_sets.ALL:
            t = known.get(m.KEY) or {}
            seen = {p: v for p, v in (t.get("all") or {}).items() if p in params}
            if t.get("all") and seen != t.get("values"):
                t["values"], changed = seen, True
        return changed

    def before_from_backups(self, board_id, values, params):
        """For a drone that already has every one of these values, written by another tool: what it had before, from the newest
        of its own backups that differs. Returns ({setting: value}, the backup's name) or ({}, None)."""
        if not all(ds.same(params[p], v) for p, v in values.items()):
            return {}, None
        for b in self.backups(board_id)[::-1][:80]:
            try:
                owner, saved = ds.read_backup(Path(self.a.data) / "backups" / b["file"])
            except (ds.Problem, OSError):
                continue
            old = {p: saved[p] for p in values if p in saved and not ds.same(saved[p], params[p])}
            if owner == board_id and old:
                return old, b["file"]
        return {}, None

    def choose_own(self, key, x):
        """Keeps one of this drone's own sets (starting values, battery, noise filter), or takes it off. It writes nothing: the
        card then shows what would change and waits for the usual press."""
        m = own_sets.BY_NAME.get(x.get("set"))

        def work(board, book, params):
            known = book.drones.get(board.id)
            if not known or board.id != x.get("board") or not m:
                raise ds.Problem("This isn't the drone you were looking at, or it hasn't been set up yet. Check it again.")
            undo, back = dict(known.get("setUndo") or {}), dict(known.get("putBack") or {})
            if x.get("on") is False:
                if known.get(m.KEY) and self.before_set(known, m.NAME):
                    back[m.NAME] = self.before_set(known, m.NAME)
                known.pop(m.KEY, None)
                known["putBack"] = back
                book.save()
                trail("%s taken off %s's record. Nothing was written" % (m.TITLE, known["name"]))
                return self.show(key, board, book, params)
            if x.get("keep") is True and known.get(m.KEY):
                # The drone was changed on purpose somewhere else (an in-air tune, say): what it has now becomes what is agreed
                t = known[m.KEY]
                read = m.read(params) if hasattr(m, "read") else None
                if read and all(p in params and ds.same(params[p], v) for p, v in m.values(read, params).items()):
                    # The drone's values make sense as a choice of their own (another pack, say): the record says that one
                    for k in [k for k in t if k not in own_sets.META]:
                        t.pop(k)
                    t.update(read, all=m.values(read, params))
                else:
                    t["all"] = dict(t.get("all") or t["values"], **{p: params[p] for p in t["values"] if p in params})
                t["values"] = {p: v for p, v in t["all"].items() if p in params}
                t["kept"], t["pending"] = time.strftime("%Y-%m-%d %H:%M"), False
                book.save()
                trail("%s: what %s has now is kept as agreed. Nothing was written" % (m.TITLE, known["name"]))
                return self.show(key, board, book, params)
            # "My choice is right": the choice already kept, asked for again after the drone was found to differ
            c = m.choice(dict({k: v for k, v in (known.get(m.KEY) or {}).items() if k not in own_sets.META}, **x) if x.get("again") else x, known)
            if not c:
                raise ds.Problem(m.ASK)
            if getattr(m, "refuse", None) and m.refuse(c, params):
                raise ds.Problem(m.refuse(c, params))
            everything = m.values(c, params)
            values = {p: v for p, v in everything.items() if p in params}
            source = (known.get(m.KEY) or {}).get("beforeFrom") if m.NAME in undo else None
            if m.NAME not in undo:
                # Values that are already on the drone were written before this record: its backups know what was there
                old, source = self.before_from_backups(board.id, values, params)
                if old:
                    undo[m.NAME] = old
            back.pop(m.NAME, None)
            # Asked for by a press: from now until the drone has it, the card lists it among the changes to write
            known[m.KEY] = dict(c, values=values, all=everything, when=time.strftime("%Y-%m-%d %H:%M"), beforeFrom=source,
                                pending=not all(p in params and ds.same(params[p], v) for p, v in everything.items()))
            known.update(setUndo=undo, putBack=back)
            book.save()
            trail("%s chosen for %s: %s. Nothing was written" % (m.TITLE, known["name"], m.says(c)))
            self.show(key, board, book, params)
        self.on_board(key, work, "Reading all of the drone's settings to compare them with these. This takes about 10 seconds. Nothing is being written.")

    def choose_set(self, key, x):
        """Ticks or unticks a set of settings for this drone only. It only notes the choice: the card then shows what would change,
        and nothing is written without the usual press. Unticking a set that was written asks for the old values back."""
        book, name = ds.Book(self.a.data), str(x.get("extra") or "")
        drone = book.drones.get(x.get("board"))
        if key in self.cards and drone and name in self.profile.extras:
            self.set_choice(drone, name, bool(x.get("on")))
            book.save()
            self.inspect(key)

    def set_choice(self, drone, name, on):
        chosen, back = set(drone.get("extras") or []), dict(drone.get("putBack") or {})
        if on:
            back.pop(name, None)
        elif name in chosen and self.before_set(drone, name):
            back[name] = self.before_set(drone, name)
        drone.update(extras=sorted(chosen | {name} if on else chosen - {name}), putBack=back)

    def read_log(self, key, x, meanwhile=lambda: None):
        """After a flight: fetches the drone's newest log, measures it, and puts it beside the flight before. Changes nothing on the drone."""
        def work(board, book, params):
            known = book.drones.get(board.id)
            if not known or board.id != x.get("board"):
                raise ds.Problem("This isn't the drone you were looking at, or it hasn't been set up yet. Check it again.")
            folder = Path(self.a.data) / "logs" / re.sub(r"[^\w-]", "_", board.id)
            logs = flight_log.newest(board, meanwhile)
            if not logs:
                return self.show(key, board, book, params, trouble="The drone has no flight log to read. Is there a memory card in the flight controller?")
            def progress(done, of, rate=None, left=None, resumed=0):
                meanwhile()
                self.card(key, stage="busy", name=known["name"], number=known["number"],
                          message="Reading flight log %d from the drone. Leave it plugged in. It changes nothing on the drone." % reading[0],
                          transfer={"log": reading[0], "done": done, "of": of, "rate": round(rate) if rate else None,
                                    "left": round(left) if left is not None else None, "resumed": resumed, "tries": reading[1]})
            reading = [None, 1]
            self.stop_log.clear()
            # The newest log with a flight in it. Plugging the drone in can start a new, empty log, so look a few back
            for number, size, written in logs[::-1][:4]:
                name = "%s log %05d" % (time.strftime("%Y-%m-%d", time.gmtime(written)) if written else "undated", number)
                if not ((folder / (name + ".bin")).exists() and (folder / (name + ".bin")).stat().st_size == size):
                    reading[:] = [number, 1]
                    while True:
                        try:
                            flight_log.fetch(board, (number, size, written), folder / (name + ".bin"), progress, self.stop_log.is_set)
                            break
                        except ds.Problem as e:
                            # A drone that went quiet is asked again, from where it stopped. Three goes, then it is the person's turn
                            if self.stop_log.is_set() or board.armed or reading[1] >= 3:
                                raise
                            reading[1] += 1
                            trail("%s Trying again by itself (go %d of 3)" % (e, reading[1]))
                else:
                    trail("Log %d is already on this computer" % number)
                self.card(key, stage="busy", name=known["name"], number=known["number"], message="Measuring the flight in log %d..." % number)
                found = dict(flight_log.review(folder, name), when=time.strftime("%Y-%m-%d %H:%M"), number=number, file=name + ".bin")
                trail("Log %d measured: %s" % (number, found["next"] if found["rows"] else "no flight in it"))
                if found["rows"]:
                    break
            else:
                return self.show(key, board, book, params, trouble="None of the drone's last %d logs has a flight in it." % min(4, len(logs)))
            aimed, heard = known.get(noise_filter.KEY) or {}, found.get("noise") or {}
            if heard.get("left") is not None and aimed.get("level") and aimed.get("freq") == heard.get("notch"):
                found["remarks"] = found["remarks"] + ["The noise filter took the motor noise at %d Hz from %.1f down to %.1f."
                                                       % (aimed["freq"], aimed["level"], heard["left"])]
            known["log"] = found
            # What unlocks the tune in the air: a good hover, and a steady Loiter hold flown with the noise filter on
            passed = dict(known.get("passed") or {})
            if found.get("hovers"):
                passed["hover"] = name
            if found.get("holds") and found.get("filtered"):
                passed["hold"] = name
            known["passed"] = passed
            book.save()
            self.show(key, board, book, params, done="The flight log (number %d) is read and measured: see \"After a flight\" below." % number)
        self.cards[key].pop("done", None)
        self.on_board(key, work, "Asking the drone which flight logs it has...")

    def rows(self, wanted, params):
        return [{"param": p, "what": self.profile.label(p), "from": self.profile.show(p, params[p]), "to": self.profile.show(p, v)}
                for p, v in wanted.items()]

    def inspect(self, key):
        def work(board, book, params):
            known = book.drones.get(board.id)
            f = ds.backup(self.a.data, board, known["name"] if known else "New drone", params)
            trail("Saved a backup of all %d settings: %s" % (len(params), f.name))
            if known:
                ds.remember(book, board, {k: v for k, v in known.items() if k != "calibration"}, params)
            elif book.drones:
                ds.mark_uncalibrated(book)
            self.show(key, board, book, params, saved=f.name)
        self.on_board(key, work, "Reading the drone and saving a backup...")

    def set_up(self, key, x):
        def work(board, book, params):
            known = book.drones.get(board.id)
            if known:
                drone = known
            else:
                n, name = int(x.get("number", 0)), str(x.get("name", "")).strip()[:40]
                if not 1 <= n <= ds.MAX_NUMBER or n in ds.RESERVED_NUMBERS:
                    raise ds.Problem("Choose a number from 1 to %d (not 51)." % ds.MAX_NUMBER)
                if book.owner(n):
                    raise ds.Problem("%s already has number %d." % (book.owner(n)["name"], n))
                drone = {"name": name or "Drone %d" % n, "number": n}
            shown = self.profile.values(known)
            if board.id != x.get("board") or digest(ds.changes(params, shown, self.profile, board.firmware)) != x.get("approve"):
                raise ds.Problem("The drone isn't as it was when you looked. Nothing was changed. Check it again.")
            wanted = ds.changes(params, ds.agreed_for(drone, self.profile), self.profile, board.firmware)
            # What each of its own sets is about to change, kept so that the set can be taken off again
            was = dict(drone.get("setUndo") or {})
            sets = {i: self.profile.extras.get(i, {"settings": {}})["settings"] for i in drone.get("extras") or []}
            sets.update({m.NAME: (drone.get(m.KEY) or {}).get("values") or {} for m in own_sets.ALL})
            for i, mine in sets.items():
                # The first value seen for each setting is the one to go back to
                old = dict({p: params[p] for p in mine if p in wanted}, **was.get(i, {}))
                if old:
                    was[i] = old
            drone = dict(drone, setUndo=was)
            ds.remember(book, board, drone, params, undo={p: params[p] for p in wanted})
            if wanted:
                trail("Write pressed on the card of %s: %d settings. %s" % (drone["name"], len(wanted),
                      "; ".join("%s %s -> %s" % (p, ds.number(params[p]), ds.number(v)) for p, v in sorted(wanted.items()))))
            after = ds.write_all(board, wanted, params, self.profile) if wanted else params
            ds.remember(book, board, drone, after, undo={p: params[p] for p in wanted})
            self.show(key, board, book, after, replug=bool(wanted), done="%d settings were written and read back."
                      % len(wanted) if wanted else "It is on the list. No settings needed changing.")
        self.on_board(key, work, "Writing the settings and reading them back. Don't unplug it...")

    def calibrate(self, key, x, meanwhile=lambda: None):
        what = x.get("what")

        def work(board, book, params):
            known = book.drones.get(board.id)
            if what not in ds.SENSORS or not known or board.id != x.get("board"):
                raise ds.Problem("This isn't the drone you were looking at, or it hasn't been set up yet. Check it again.")

            def show(**more):
                self.card(key, stage="calibrate", what=what, name=known["name"], number=known["number"], board=board.id,
                          firmware=board.firmware, **more)
            self.calibrating = key
            try:
                after, remarks = calibrate.calibrate(board, what, show, self.signals, meanwhile)
            except ds.Problem as e:
                # Back to the usual card, to try again from, if the drone is still there
                try:
                    return self.show(key, board, book, board.read_all(), trouble=str(e))
                except (ds.Problem, OSError):
                    raise e
            finally:
                self.calibrating = None
            ds.remember(book, board, known, after)
            self.show(key, board, book, after, replug=True,
                      done=" ".join(["The %s is calibrated and saved on the drone." % ds.SENSORS[what], *remarks]))
        self.cards[key].pop("done", None)
        self.on_board(key, work, "Reading the drone...")

    @staticmethod
    def motors_ok(known, params):
        """Passed, and for the motor settings the drone has now."""
        m = known.get("motors") or {}
        return bool(m.get("ok")) and m.get("settings") == [params.get(p) for p in ds.MOTOR_SETTINGS]

    @staticmethod
    def remote_ok(known, params):
        r = known.get("remote") or {}
        return bool(r.get("ok")) and r.get("settings") == [params.get(p) for p in remote_check.SETTINGS]

    def ready(self, known, params, wanted, due):
        """The ready-to-fly list for a drone on the list: what must be done before HARIS may fly it."""
        by_hand = lambda what: " (checked by hand)" if (known.get(what) or {}).get("byHand") else ""
        return [{"what": "Settings match the agreed set", "done": not wanted},
                {"what": "Motor check" + by_hand("motors"), "done": self.motors_ok(known, params)},
                {"what": "Remote check" + by_hand("remote"), "done": self.remote_ok(known, params)},
                {"what": "Compass and motion sensor calibrated on this drone", "done": not due}]

    def remote(self, key, x, meanwhile=lambda: None):
        """The person moves sticks and switches; we only listen. Nothing is written to the drone."""
        def work(board, book, params):
            known = book.drones.get(board.id)
            if not known or board.id != x.get("board"):
                raise ds.Problem("This isn't the drone you were looking at, or it hasn't been set up yet. Check it again.")

            def show(**more):
                self.card(key, stage="calibrate", what="remote", name=known["name"], number=known["number"], board=board.id,
                          firmware=board.firmware, **more)
            self.calibrating = key
            try:
                findings, notes = remote_check.check(board, params, show, self.signals, meanwhile)
            except ds.Problem as e:
                try:
                    return self.show(key, board, book, params, trouble=str(e))
                except (ds.Problem, OSError):
                    raise e
            finally:
                self.calibrating = None
            known["remote"] = {"ok": not findings, "text": "The remote and the drone agree." if not findings else "", "findings": findings, "notes": notes, "when": time.strftime("%Y-%m-%d %H:%M"),
                               "settings": [params.get(p) for p in remote_check.SETTINGS]}
            book.save()
            self.show(key, board, book, params, done="The remote and the drone agree." if not findings else None,
                      trouble="The remote check found %d thing%s to put right. Open Remote check below." % (len(findings), "" if len(findings) == 1 else "s")
                      if findings else None)
        self.cards[key].pop("done", None)
        self.on_board(key, work, "Reading the drone...")

    def by_hand(self, key, x):
        """The person takes a check on themselves. Kept with the drone, and shown as such."""
        what = x.get("what")

        def work(board, book, params):
            known = book.drones.get(board.id)
            if not known or board.id != x.get("board") or what not in ("motors", "remote"):
                raise ds.Problem("This isn't the drone you were looking at. Check it again.")
            names = ds.MOTOR_SETTINGS if what == "motors" else remote_check.SETTINGS
            known[what] = {"ok": True, "byHand": True, "text": "Checked by hand, not by this page.", "when": time.strftime("%Y-%m-%d %H:%M"),
                           "settings": [params.get(p) for p in names]}
            book.save()
            self.show(key, board, book, params)
        self.on_board(key, work, "Reading the drone...")

    def motor_state(self, key, params):
        """Where the motor check has got to, for the page. None if this drone's layout isn't one the check knows."""
        layout, st = ds.motor_layout(params), self.motor.get(key) or {"answers": [], "spun": False, "power": MOTOR_POWER[0]}
        if not layout:
            return None
        k = len(st["answers"])
        return {"letter": ds.LETTERS[k], "step": k + 1, "spun": st["spun"], "power": st["power"], "corners": ds.TEST_ORDER}

    def motor_spin(self, key, x):
        """One press, one motor, a couple of seconds. The person has just confirmed that the props are off."""
        def work(board, book, params):
            known = book.drones.get(board.id)
            if not known or board.id != x.get("board") or not ds.motor_layout(params):
                raise ds.Problem("This isn't the drone you were looking at, or its motor layout isn't one I can check. Check it again.")
            st = self.motor.setdefault(key, {"answers": [], "spun": False, "power": MOTOR_POWER[0]})
            st["settings"] = {p: params.get(p) for p in ds.MOTOR_SETTINGS}
            k = len(st["answers"])
            self.stop_motor.clear()
            self.card(key, stage="busy", spinning=True, name=known["name"], number=known["number"],
                      message="Motor %s is turning gently for %g seconds. It stops by itself." % (ds.LETTERS[k], MOTOR_SECONDS))
            try:
                st["spun"] = board.spin(k + 1, st["power"], MOTOR_SECONDS, self.stop_motor.is_set)
            except ds.Problem as e:
                return self.show(key, board, book, params, trouble=str(e))
            self.show(key, board, book, params)
        self.cards[key].pop("done", None)
        self.on_board(key, work, "Reading the drone...")

    def motor_answer(self, key, x):
        """What the person saw. Nothing is sent to the drone here."""
        st = self.motor.get(key)
        if not st or not st["spun"]:
            return
        if x.get("none"):
            stronger = [p for p in MOTOR_POWER if p > st["power"]]
            if stronger:                                    # some speed controllers need a little more before a motor starts
                st.update(power=stronger[0], spun=False)
                self.cards[key] = dict(self.cards[key], motorCheck=dict(self.cards[key]["motorCheck"], spun=False, power=stronger[0], more=True))
                return
            st["answers"].append(None)
        elif x.get("corner") in ds.TEST_ORDER and isinstance(x.get("cw"), bool):
            st["answers"].append({"corner": x["corner"], "cw": x["cw"]})
        else:
            return
        st.update(spun=False, power=MOTOR_POWER[0])
        if len(st["answers"]) < 4:
            k = len(st["answers"])
            self.cards[key] = dict(self.cards[key], motorCheck=dict(self.cards[key]["motorCheck"], letter=ds.LETTERS[k], step=k + 1,
                                                                    spun=False, power=MOTOR_POWER[0], more=False))
            return
        del self.motor[key]
        book = ds.Book(self.a.data)
        drone = book.drones.get(x.get("board"))
        mine = (drone or {}).get("extras") or []
        others = [("putBack", i, self.profile.extras[i]["name"], dict(st["settings"], **self.before_set(drone, i)))
                  for i in mine if i in self.profile.extras and self.before_set(drone, i)]
        others += [("extra", i, e["name"], dict(st["settings"], **{p: s["value"] for p, s in e["settings"].items()}))
                   for i, e in self.profile.extras.items() if i not in mine]
        ok, text, other = ds.motor_verdict(st["settings"], st["answers"], others)
        if drone:
            drone["motors"] = {"ok": ok, "text": text, "when": time.strftime("%Y-%m-%d %H:%M"), "answers": st["answers"],
                               "settings": [st["settings"][p] for p in ds.MOTOR_SETTINGS]}
            if other:
                self.set_choice(drone, other[1], other[0] == "extra")
            book.save()
        self.inspect(key)

    def signal(self, x):
        if self.calibrating and x.get("key") == self.calibrating:
            self.signals.put(x)

    def backups(self, board_id):
        """Backups of this board, newest last, and ones that don't say which board they are from."""
        out = []
        for f in sorted((Path(self.a.data) / "backups").glob("*.param*"), key=lambda f: f.stat().st_mtime):
            with open(f, encoding="utf-8-sig", errors="replace") as h:
                owner = re.search(r"board ((?:[0-9A-F]{4} ?)+)", h.readline())
            if not owner or owner.group(1).strip() == board_id:
                out.append({"file": f.name, "unsure": not owner})
        return out

    def restore(self, key, x, go):
        def work(board, book, params):
            name = x.get("file")
            if name not in [b["file"] for b in self.backups(board.id)]:
                raise ds.Problem("There is no such backup for this drone.")
            owner, saved = ds.read_backup(Path(self.a.data) / "backups" / name)
            wanted = ds.restore_changes(params, saved)
            if not go or board.id != x.get("board") or digest(wanted) != x.get("approve"):
                self.show(key, board, book, params)
                tuning = [p for p in wanted if p in own_sets.PARAMS]
                self.cards[key] = dict(self.cards[key], stage="restore", file=name, unsure=not owner, changes=self.rows(wanted, params),
                                       approve=digest(wanted), tuning=len(tuning), tuningOf=own_sets.title(tuning))
                return
            ds.forget(book, board)
            after, stuck = ds.restore_all(board, saved, params)
            board.listen(1.5)
            self.show(key, board, book, after, done="The backup is back on the drone" + (", except for: %s" % ", ".join(stuck) if stuck else "")
                      + ". It is no longer on the list of drones. Unplug it to restart it.")
        self.on_board(key, work, "Putting the backup back. Don't unplug it..." if go else "Comparing the drone with the backup...")


class Fleet:
    def __init__(self, a):
        self.a, self.stop, self.addresses = a, threading.Event(), []
        self.bench = Bench(a, ds.Profile(a.profile))
        self.file = Path(a.data) / "links.json"
        saved = json.loads(self.file.read_text(encoding="utf-8")) if self.file.exists() else []
        self.links = [Link(x, a) for x in dict.fromkeys([*saved, *a.link])]
        self.jobs, self.note = queue.Queue(), ""
        self.ports = Ports(a)
        HIDDEN.extend([a.key] if a.key else [])
        self.range = range_walk.Recorder(Path(a.data) / "range-walks")
        self.session = Session(Path(a.data) / "sessions")
        self.flights = test_flight.Flights(Path(a.data) / "flights")

    def save_links(self):
        self.file.parent.mkdir(parents=True, exist_ok=True)
        self.file.write_text(json.dumps([x.address for x in self.links], indent=2), encoding="utf-8")

    def view(self):
        book = ds.Book(self.a.data)
        links = [x.view(self.ports) for x in self.links]
        by_board = {x["board"]: x for x in links if x.get("board") and x.get("heard") is not None and x["heard"] < 10}
        return {"bench": list(self.bench.cards.values()), "links": links, "profile": self.bench.profile.name, "note": self.note,
                "trail": ["%s  %s%s" % (t, text, "  (%d times)" % n if n > 1 else "") for t, text, n in list(TRAIL)[-120:]],
                "windows": self.ports.windows,
                "bluetoothPorts": self.ports.offers({Ports.name(x.address) for x in self.links}),
                "addresses": self.addresses, "range": self.range.view(self.links),
                "drones": [{"board": i, "name": d["name"], "number": d["number"], "firmware": d.get("firmware"), "seen": d.get("seen"),
                            "undoable": bool(d.get("undo")), "calibrate": ds.needs(d), "camera": d.get("camera"), "landsAt": lands_at(d),
                            "open": d.get("open", ["It hasn't been through the ready-to-fly list"]), "link": by_board.get(i),
                            "testFlight": self.flights.view(by_board.get(i), dict(d, board=i, calibrate=ds.needs(d),
                                                                                   open=d.get("open", ["It hasn't been through the ready-to-fly list"])))}
                           for i, d in sorted(book.drones.items(), key=lambda x: x[1]["number"])]}

    def talk(self):
        """The HARIS side, on its own thread so that the page keeps up while a drone is being read."""
        told, looked = False, 0.0
        while not self.stop.wait(0.5):
            try:
                if time.time() - looked > 10:       # it changes when the laptop joins another network
                    self.addresses, looked = range_walk.own_addresses(), time.time()
                req = urllib.request.Request(self.a.server + "/fleet/helper", json.dumps(self.view()).encode(), method="POST",
                                             headers={"Content-Type": "application/json", "X-HARIS-Fleet": "1"})
                with urllib.request.urlopen(req, timeout=3) as r:
                    for x in json.loads(r.read())["actions"]:
                        self.act(x)
                if told is not True:
                    print("Connected to HARIS. Open %s/fleet.html" % self.a.server, flush=True)
                told = True
            except (OSError, ValueError, KeyError) as e:
                if told is not None:
                    print("No answer from HARIS at %s (%s). Is it running? I'll keep trying." % (self.a.server, e), flush=True)
                told = None

    def act(self, x):
        """Quick things at once; anything that touches a USB drone or a port waits its turn on the main thread."""
        if x.get("type") in ("handover", "hold"):
            for link in self.links:
                if link.address == x.get("address") and link.state.get("board") == x.get("board"):
                    link.type("go" if x["type"] == "handover" else "hold")
        elif x.get("type") in ("calibrateNext", "calibrateStop"):
            self.bench.signal(x)
        elif x.get("type") == "motorStop":
            self.bench.stop_motor.set()
        elif x.get("type") == "logStop":
            self.bench.stop_log.set()
        elif x.get("type") == "camera":
            # Where this drone's camera can be watched, if it has one: kept with the drone, played by the browser only
            book, src = ds.Book(self.a.data), str(x.get("src") or "").strip()
            if x.get("board") in book.drones and (not src or re.fullmatch(r"https?://[^\s<>\"']{1,300}", src)):
                book.drones[x["board"]]["camera"] = src or None
                book.save()
            else:
                self.note = "A camera address starts with http:// or https://"
        elif x.get("type") == "flightGoal":
            self.flights.goal(str(x.get("board")), x.get("goal"))
        elif x.get("type") == "bluetoothSettings":
            trail("Opening Windows' Bluetooth settings")
            if os.name == "nt":
                os.startfile("ms-settings:bluetooth")
            else:
                self.note = "Bluetooth settings can only be opened from here on Windows."
        elif x.get("type") == "retryLink":
            for link in [y for y in self.links if y.address == x.get("address")]:
                if link.state.get("armed"):
                    self.note = "%s is armed, so its link is left alone." % (link.state.get("name") or "The drone")
                else:
                    trail("[%s] Trying this link again" % link.address)
                    link.stop()
                    link.next_start = 0.0
        elif str(x.get("type")) in range_walk.ACTIONS:
            self.range.act(x, self.links)
        else:
            self.jobs.put(x)

    def job(self, x):
        kind, key = x.get("type"), x.get("key")
        self.note = ""
        if kind in ("check", "setup", "compare", "restore", "calibrate", "motorSpin", "remoteCheck", "readLog", "own", "tuneScript"):
            if key not in self.bench.cards:
                self.note = "That drone has been unplugged."
            elif kind == "check":
                self.bench.cards[key].pop("done", None)
                self.bench.inspect(key)
            elif kind == "compare":
                self.bench.restore(key, x, False)
            elif kind == "readLog":
                self.bench.read_log(key, x, self.tend)
            elif kind == "own":
                self.bench.choose_own(key, x)
            elif kind == "tuneScript":
                self.bench.tune_script(key, x)
            elif x.get("propsOff") is not True:
                self.note = "Confirm that the props are off first."
            elif kind == "setup":
                self.bench.set_up(key, x)
            elif kind == "calibrate":
                self.bench.calibrate(key, x, self.tend)
            elif kind == "motorSpin":
                self.bench.motor_spin(key, x)
            elif kind == "remoteCheck":
                self.bench.remote(key, x, self.tend)
            else:
                self.bench.restore(key, x, True)
        elif kind == "motorAnswer" and key in self.bench.cards:
            self.bench.motor_answer(key, x)
        elif kind == "byHand" and key in self.bench.cards:
            self.bench.by_hand(key, x)
        elif kind == "motorReset" and key in self.bench.cards:
            self.bench.motor.pop(key, None)
            self.bench.inspect(key)
        elif kind == "extra":
            self.bench.choose_set(key, x)
        elif kind == "guide":
            book, name = ds.Book(self.a.data), str(x.get("guide") or "")
            if x.get("board") in book.drones and re.fullmatch(r"[\w-]{0,40}", name):
                book.drones[x["board"]]["guide"] = name or None
                book.save()
                if key in self.bench.cards:
                    self.bench.cards[key] = dict(self.bench.cards[key], guide=name or None)
        elif kind == "addLink":
            address = str(x.get("address", "")).strip()
            address = address.upper() if address.lower().startswith("com") else address
            if not LINK_ADDRESS.match(address):
                self.note = "\"%s\" isn't a port or address I can use. Examples: COM5, udpin:0.0.0.0:14550" % address[:60]
            elif address in [c["port"] for c in self.bench.cards.values()]:
                self.note = "%s is the USB cable of a drone being set up, not a radio." % address
            elif address not in [y.address for y in self.links]:
                self.links = self.links + [Link(address, self.a)]
                self.save_links()
        elif kind == "removeLink":
            for link in [y for y in self.links if y.address == x.get("address")]:
                if link.state.get("armed"):
                    self.note = "%s is armed. Land and disarm it first." % (link.state.get("name") or "The drone")
                else:
                    self.links = [y for y in self.links if y is not link]
                    self.save_links()
                    link.stop()

    def tend(self):
        self.ports.look()
        for link in self.links:
            link.tend(keep=self.range.recording(link.address))      # losing the drone is what a range walk is for

    def record(self):
        while not self.stop.wait(1):
            try:
                self.range.sample(self.links)
                self.session.sample(self.links)
                self.flights.sample([x.view() for x in self.links])
            except OSError as e:
                print("Can't write the range walk down: %s" % e, flush=True)

    def run(self):
        threading.Thread(target=self.talk, daemon=True).start()
        threading.Thread(target=self.record, daemon=True).start()
        try:
            while True:
                self.tend()
                try:
                    self.bench.look()
                    self.job(self.jobs.get(timeout=1))
                except queue.Empty:
                    pass
                except Exception:               # drones may be flying over the links: never let the USB side stop those
                    traceback.print_exc()
                    self.note = "Something went wrong in the helper; its window has the details."
                    time.sleep(1)
        except KeyboardInterrupt:
            print("Stopping. A drone that HARIS was flying holds its position until the pilot takes it back.")
        finally:
            self.stop.set()
            for link in self.links:
                link.stop()


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--server", default="http://localhost:44101")
    ap.add_argument("--key", help="registration key, if the server sets HARIS_VEHICLE_KEY")
    ap.add_argument("--link", action="append", default=[], help="a radio link to listen on, as well as those added on the page")
    ap.add_argument("--bench", action="append", default=[], help="treat this address as a drone plugged in by USB (for SITL, or a board that isn't recognised)")
    ap.add_argument("--baud", type=int, default=115200)
    ap.add_argument("--profile", default=HERE / "drone_profile.json", help="the agreed settings")
    ap.add_argument("--data", default=ds.DATA, help="where backups and the lists of drones and links are kept")
    ap.add_argument("--fake-ports", help=argparse.SUPPRESS)     # for the checks: a JSON file standing in for this computer's serial ports
    a = ap.parse_args()
    a.server = a.server.rstrip("/")
    KEPT["folder"] = Path(a.data) / "helper-log"
    trail("The helper has started. Its details lines are kept in %s" % KEPT["folder"])
    Fleet(a).run()


if __name__ == "__main__":
    main()

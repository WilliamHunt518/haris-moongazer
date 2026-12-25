"""Records range walks for fleet.py: how strong the radio is at each distance, and where the drone was lost.

One sample a second goes to local-data/drones/range-walks/<when> <drone>.csv on this computer, so a walk is complete even if
the phone showing it (range.html) loses touch with this computer on the way.
"""
import csv
import math
import re
import socket
import threading
import time

ACTIONS = ("walkStart", "walkStop", "walkMark", "phone")
SILENT = 3.0                # seconds without a message before something counts as out of contact
WEAK_DBM = -93              # 12 dB, the margin mLRS suggests, above the -105 dBm its least sensitive long-range mode needs
WEAK_RECEIVED = 80          # percent
PHONE_FRESH = 5.0           # seconds
LONGEST = 2 * 3600          # seconds; a walk that someone forgot to stop
COLUMNS = ("time", "seconds", "contact", "distance_m", "drone_to_remote_dbm", "remote_to_drone_dbm", "snr_db", "received_percent",
           "drone_lat", "drone_lng", "phone_lat", "phone_lng", "mark")


def metres(a, b):
    north = (b[0] - a[0]) * 111320.0
    return math.hypot(north, (b[1] - a[1]) * 111320.0 * math.cos(math.radians((a[0] + b[0]) / 2)))


def own_addresses():
    """This computer's addresses on its networks, the one that reaches the internet first."""
    found = []
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect(("192.0.2.1", 9))         # sends nothing; it only picks the network
            found.append(s.getsockname()[0])
    except OSError:
        pass
    try:
        found += sorted(x[4][0] for x in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET))
    except OSError:
        pass
    return [x for x in dict.fromkeys(found) if not x.startswith(("127.", "169.254."))]


def contact(running, s):
    """Which part of the chain laptop - remote - drone is working, from the signal part of an adapter's report."""
    if not running or not s:
        return "off"                            # the port can't be opened, or the adapter is just starting
    if s["silent"] is not None and s["silent"] < SILENT:
        levels = [s[k] for k in ("down", "up") if s.get(k) is not None]
        weak = (levels and min(levels) < WEAK_DBM) or (s["received"] is not None and s["received"] < WEAK_RECEIVED)
        return "weak" if weak else "good"
    if s["radioSilent"] is not None and s["radioSilent"] < SILENT:
        return "waiting" if s["silent"] is None else "lost"     # the remote's module is talking to us, the drone isn't
    if s["silent"] is None and s["radioSilent"] is None:
        return "nothing"                        # nothing heard since we started listening
    # If the module never said that it is there (Tx Mav Component is off), we can't tell which of the two went quiet
    return "silent" if s["radioSilent"] is None else "noRadio"


IN_CONTACT, OUT_OF_CONTACT = ("good", "weak"), ("lost", "silent")


class Walk:
    def __init__(self, folder, address, name, moving):
        self.id, self.t0 = int(time.time() * 1000), time.time()
        self.address, self.name, self.moving = address, name, moving
        self.start = self.last = self.furthest = None       # where it began; the last distance in contact
        self.samples, self.losses, self.marks = [], [], []
        self.active, self.lost = True, False
        folder.mkdir(parents=True, exist_ok=True)
        self.path = folder / ("%s %s.csv" % (time.strftime("%Y-%m-%d %H%M%S"), re.sub(r"[^\w -]", "", name).strip() or "drone"))
        self.file = open(self.path, "w", newline="", encoding="utf-8")
        self.csv = csv.writer(self.file)
        self.csv.writerow(COLUMNS)

    def distance(self, drone, phone):
        if self.moving == "remote":
            # The drone stays put, so where it was last heard is where it is, even when it is out of contact
            self.start = drone or self.start
            return metres(self.start, phone) if self.start and phone else None
        self.start = self.start or drone
        return metres(self.start, drone) if drone else None

    def add(self, state, s, phone):
        t = round(time.time() - self.t0, 1)
        drone = s.get("position") if state in IN_CONTACT else None
        d = self.distance(drone, phone)
        d = None if d is None else round(d, 1)
        if state in IN_CONTACT:
            if self.lost:
                self.lost = False
                self.losses[-1].update(until=t, back=d)
            if d is not None:
                # A heartbeat can get through before a position does: then where it came back is known a moment later
                if self.losses and self.losses[-1]["until"] is not None and self.losses[-1]["back"] is None:
                    self.losses[-1]["back"] = d
                self.last, self.furthest = d, max(d, self.furthest or 0)
        elif state in OUT_OF_CONTACT and not self.lost and self.samples:
            self.lost = True
            self.losses.append({"at": self.last, "since": max(0, round(t - s["silent"], 1)), "until": None, "back": None})
        heard = s if state in IN_CONTACT else {}
        self.samples.append([t, state, d, heard.get("down"), heard.get("up"), heard.get("received")])
        self.write(t, state, d, heard, drone, phone)
        if t > LONGEST:
            self.stop()

    def write(self, t, state="", d=None, s={}, drone=None, phone=None, mark=""):
        self.csv.writerow([time.strftime("%Y-%m-%d %H:%M:%S"), t, state, d, s.get("down"), s.get("up"), s.get("snr"), s.get("received"),
                           *(drone or (None, None)), *(phone or (None, None)), mark])
        self.file.flush()

    def mark(self):
        t = round(time.time() - self.t0, 1)
        d = self.samples[-1][2] if self.samples else None
        self.marks.append({"t": t, "distance": d})
        self.write(t, d=d, mark="Mark %d" % len(self.marks))

    def stop(self):
        if self.active:
            self.active = False
            self.file.close()

    def view(self):
        return {"id": self.id, "address": self.address, "name": self.name, "moving": self.moving, "active": self.active, "samples": self.samples[:],
                "losses": [dict(x) for x in self.losses], "marks": self.marks[:], "furthest": self.furthest, "file": self.path.name,
                "placed": self.start is not None}


class Recorder:
    """The walk under way or the last one. The page's requests, the sampling and the reports come from different threads."""

    def __init__(self, folder):
        self.folder, self.lock = folder, threading.Lock()
        self.walk, self.phone, self.phone_at, self.note = None, None, 0.0, ""

    def recording(self, address):
        w = self.walk
        return bool(w and w.active and w.address == address)

    @staticmethod
    def state(link):
        v = link.view()
        s = v.get("signal") or {}
        return v, s, contact(v["running"], s)

    def where_phone(self):
        return self.phone if time.time() - self.phone_at < PHONE_FRESH else None

    def act(self, x, links):
        with self.lock:
            kind, w = x["type"], self.walk
            if kind == "phone":
                try:
                    lat, lng = float(x["lat"]), float(x["lng"])
                except (KeyError, TypeError, ValueError):
                    return
                if abs(lat) <= 90 and abs(lng) <= 180:
                    self.phone, self.phone_at = (lat, lng), time.time()
            elif kind == "walkStart" and not (w and w.active):
                self.note = ""
                for link in links:
                    if link.address == x.get("address"):
                        v, s, state = self.state(link)
                        if state not in IN_CONTACT:
                            self.note = "Not started: the drone has to be in contact first."
                            return
                        try:
                            self.walk = Walk(self.folder, link.address, v.get("name") or "Drone", "remote" if x.get("moving") == "remote" else "drone")
                        except OSError as e:
                            self.note = "Not started: can't write to %s (%s)" % (self.folder, e.strerror)
            elif w and w.active and x.get("walk") == w.id:
                if kind == "walkStop":
                    w.stop()
                elif kind == "walkMark":
                    w.mark()

    def sample(self, links):
        with self.lock:
            w = self.walk
            if not (w and w.active):
                return
            link = next((x for x in links if x.address == w.address), None)
            if link is None:
                return w.stop()                 # the radio was removed on the Drones page
            _, s, state = self.state(link)
            w.add(state, s, self.where_phone())

    def view(self, links):
        with self.lock:
            out = []
            for link in links:
                v, s, state = self.state(link)
                out.append({"address": v["address"], "name": v.get("name"), "contact": state, "armed": v.get("armed"), "battery": v.get("battery"),
                            "satellites": v.get("satellites"), "placed": s.get("position") is not None,
                            **{k: s.get(k) for k in ("down", "up", "snr", "received", "silent")}})
            return {"links": out, "walk": self.walk.view() if self.walk else None, "note": self.note, "phone": self.where_phone() is not None,
                    "weakDbm": WEAK_DBM}

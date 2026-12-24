"""The tune in the air for one drone: ArduPilot's QuikTune, flown by the pilot in Loiter.

QuikTune is a script that runs on the flight controller. With the drone hovering in Loiter and a switch on the remote put to
its middle, it raises one gain at a time until the drone just starts to shake, backs off, and goes on to the next; switch high
saves, switch low puts everything back. HARIS takes no part in the flight. What this module does is the setting up on the
ground: fetch the script that belongs to the drone's firmware, put it on the drone's memory card, and work out the handful of
settings, which the page then shows and writes on the usual press.

The script is ArduPilot's and under the GPLv3. It is fetched from ArduPilot's own repository when asked for and kept outside
this repository (local-data); no part of it is copied here. Its manual:
https://github.com/ArduPilot/ardupilot/blob/master/libraries/AP_Scripting/applets/VTOL-quicktune.md
"""
import hashlib
import re
import tempfile
import urllib.request
from pathlib import Path

NAME, TITLE, KEY = "tune-in-the-air", "Tune in the air", "quik"
ASK = ("The tune in the air stays locked until a flight log shows a good hover and, with the noise filter on, a steady Loiter hold. "
       "Then choose the switch channel and what to tune.")
SCRIPT = "VTOL-quicktune.lua"
SOURCE = "https://raw.githubusercontent.com/ArduPilot/ardupilot/Copter-%s/libraries/AP_Scripting/applets/" + SCRIPT
SWITCH = 300                # RCn_OPTION "Scripting1", which the script listens to
AXES = {1: "roll only", 2: "pitch only", 4: "yaw only", 3: "roll and pitch", 7: "roll, pitch and yaw"}
CHANNELS = range(5, 17)

LABELS = dict({
    "SCR_ENABLE": ("Scripts on the flight controller", None),
    "QUIK_ENABLE": ("The tune in the air", None),
    "QUIK_AXES": ("What it tunes", None),
    "QUIK_OPTIONS": ("Kind of switch it expects", None),
    "QUIK_AUTO_SAVE": ("Saves by itself after", "s"),
}, **{"RC%d_OPTION" % n: ("What switch channel %d does" % n, None) for n in CHANNELS})
PARAMS = tuple(LABELS)
MEANS = dict({"SCR_ENABLE": {1: "on"}, "QUIK_ENABLE": {1: "on"}, "QUIK_AXES": AXES,
              "QUIK_OPTIONS": {0: "three positions", 1: "two positions"}}, **{"RC%d_OPTION" % n: {SWITCH: "starts and saves the tune"} for n in CHANNELS})

# Seconds one part took in the simulator with the script's usual pace (a gain doubles every 10 s), from two tunes: one starting
# at ArduCopter's usual gains (roll and pitch about 5 s each, yaw 51 s) and one starting at a quarter of them (roll 93 s, pitch
# 41 s). A real drone can differ either way. Used only to say what fits on one battery.
QUICKEST = {1: 40, 2: 40, 4: 50}
SLOWEST = {1: 95, 2: 95, 4: 55}
BEFORE_AND_AFTER = 20       # seconds to take off, settle in Loiter, and land with something in hand
AGAIN = 15                  # seconds a later flight spends finding again the gain that the flight before had finished
LEAST = 30                  # with less room than this in Loiter, a flight gets nothing finished


def batteries(seconds, takes):
    """How many batteries one part needs if it takes this long and a battery gives this many seconds in the air. A part that
    doesn't finish is carried on in the next flight, which first finds the finished gain again."""
    room = seconds - BEFORE_AND_AFTER
    return 1 if takes <= room else 1 + -(-(takes - room) // (room - AGAIN))


def plan(seconds):
    """How the tune fits on a battery that gives this many seconds in the air: (what to choose for each flight in turn, fewest
    batteries, most batteries), or None if not even a part of a part fits."""
    if seconds - BEFORE_AND_AFTER < LEAST:
        return None
    if seconds - BEFORE_AND_AFTER >= sum(SLOWEST.values()):
        return [7], 1, 1
    return [1, 2, 4], sum(batteries(seconds, QUICKEST[a]) for a in (1, 2, 4)), sum(batteries(seconds, SLOWEST[a]) for a in (1, 2, 4))


def plan_words(seconds):
    fit = plan(seconds)
    if not fit:
        return ("With about %d seconds in the air there is too little time in Loiter for the tune to get anything finished: it needs at "
                "least %d seconds besides take-off and landing. What fits instead: a bigger battery for the tuning flights, or going on "
                "by hand, which means changing the gains under \"Starting values for tuning\" and reading the log after each flight."
                % (seconds, LEAST))
    parts, fewest, most = fit
    if parts == [7]:
        return "With about %d seconds in the air, the whole tune should fit on one battery: choose roll, pitch and yaw." % seconds
    return ("With about %d seconds in the air, it won't fit on one battery. Do one part a flight: roll, then pitch, then yaw. Expect %s "
            "batteries in all, because one part can outlast a battery. When the battery says land, put the switch high first: that "
            "saves what is finished, and the next flight with the same part carries on from there. Move on to the next part only when "
            "the remote or the log shows the part done."
            % (seconds, "about %d" % fewest if fewest == most else "between %d and %d" % (fewest, most)))


def unlocked(known):
    """(whether the tune may be set up, [(what, done)]): a good hover, and a steady Loiter hold flown with the noise filter on."""
    passed = (known or {}).get("passed") or {}
    lines = [("A flight log shows a good hover: level for 20 seconds, no heavy shaking, no errors", bool(passed.get("hover"))),
             ("A flight log shows a steady Loiter hold of 20 seconds, flown with the noise filter on", bool(passed.get("hold")))]
    return all(done for _, done in lines), lines


def choice(x, known=None):
    try:
        channel, axes, positions = int(x.get("channel")), int(x.get("axes")), int(x.get("positions") or 3)
    except (TypeError, ValueError):
        return None
    if not unlocked(known)[0] or channel not in CHANNELS or axes not in AXES or positions not in (2, 3):
        return None
    return {"channel": channel, "axes": axes, "positions": positions}


def refuse(c, params):
    """Why this choice can't be used on this drone, or None."""
    now = params.get("RC%d_OPTION" % c["channel"])
    if params.get("FLTMODE_CH") == c["channel"]:
        return "Channel %d is this drone's flight mode switch. Choose a switch that does nothing else." % c["channel"]
    if now not in (0, SWITCH):
        return "Channel %d already does something on this drone (option %d). Choose a switch that does nothing else." % (c["channel"], now)
    return None


def values(c, params):
    two = c["positions"] == 2
    return {"SCR_ENABLE": 1.0, "RC%d_OPTION" % c["channel"]: float(SWITCH), "QUIK_ENABLE": 1.0, "QUIK_AXES": float(c["axes"]),
            "QUIK_OPTIONS": 1.0 if two else 0.0, "QUIK_AUTO_SAVE": 10.0 if two else 0.0}


def says(c):
    return "%s, on the %d-position switch of channel %d" % (AXES[c["axes"]].capitalize(), c["positions"], c["channel"])


def version(firmware):
    """"4.7.2" from "ArduCopter 4.7.2", or None."""
    found = re.search(r"(\d+\.\d+\.\d+)", firmware or "")
    return found.group(1) if found else None


def fetch(folder, firmware):
    """Downloads the script that belongs to this firmware into folder (kept, so that it is fetched once). Returns its path."""
    v = version(firmware)
    if not v:
        raise ValueError("I can't tell the firmware version from \"%s\", so I don't know which script fits." % firmware)
    path = Path(folder) / ("Copter-%s %s" % (v, SCRIPT))
    if not path.exists():
        with urllib.request.urlopen(SOURCE % v, timeout=20) as r:
            text = r.read()
        if len(text) < 5000 or b"QUIK_" not in text:
            raise ValueError("What came back from ArduPilot's repository isn't the tuning script.")
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(text)
    return path


def fingerprint(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()[:12]


def put(board, path):
    """Copies the script onto the drone's memory card (MAVLink file transfer) and reads it back to make sure. Returns where it is.
    A ValueError says why it couldn't."""
    try:
        from pymavlink import mavftp
    except ImportError:
        raise ValueError("This computer's pymavlink is too old to copy files to a drone. Update it: pip install --upgrade pymavlink")
    ftp = mavftp.MAVFTP(board.m, board.sysid, 1)
    ok = lambda r: r.error_code == 0
    # A real flight controller keeps scripts in /APM/scripts on its card; the simulator in ./scripts
    there = ok(ftp.cmd_list(["/APM"]))
    folder = "/APM/scripts" if there else "scripts"
    ftp.cmd_mkdir([folder])                 # fails harmlessly if it is there already
    ftp.process_ftp_reply("CreateDirectory", timeout=5)
    remote = folder + "/" + SCRIPT
    ftp.cmd_put([str(path), remote])
    if not ok(ftp.process_ftp_reply("CreateFile", timeout=60)):
        raise ValueError("The drone didn't take the file. Is there a memory card in the flight controller?")
    with tempfile.TemporaryDirectory() as tmp:
        back = Path(tmp) / "back.lua"
        ftp.cmd_get([remote, str(back)])
        ftp.process_ftp_reply("OpenFileRO", timeout=60)
        if not back.exists() or back.read_bytes() != Path(path).read_bytes():
            raise ValueError("The file on the drone doesn't read back the same as the one sent. Nothing was switched on; try again.")
    return remote

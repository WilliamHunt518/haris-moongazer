"""After a flight: fetches the drone's own log over USB and says in plain words how the flight went (the Drones page, fleet.py).

The radio link shows a flight a few times a second. The drone's own log has it hundreds of times a second, which is the only
place fast shaking, vibration and the drone's own errors can be seen. This reads the newest log, measures the part where the
drone was in the air, compares it with the flight before, and names one next step.

  python tools/vehicles/flight_log.py some-log.bin        # what the page would say about a log file you already have

Reading a log changes nothing on the drone. The drone only gives logs out while it is disarmed.

The limits below are first guesses for a small quad, apart from vibration, which follows ArduPilot's own guidance
(https://ardupilot.org/copter/docs/common-measuring-vibration.html: under 30 m/s/s is fine, over 60 is a problem).
"""
import json
import math
import statistics
import sys
import time
from pathlib import Path

import drone_setup as ds
import starting_values

M = ds.M
CHUNK = 90                              # bytes in one LOG_DATA message
AIRBORNE = 0.12                         # throttle output above which the drone is taken to be flying
SHAKE = (15.0, 40.0)                    # degrees a second of rate error (RMS): up to the first is low, over the second is high
VIBRATION = (30.0, 60.0)
SAME_HOP = 2.0                          # seconds on low throttle that still count as the same hop
LONG_ENOUGH = 30                        # seconds of steady flight that the noise filter step needs
ERRORS = {2: "lost the remote", 3: "a compass problem", 5: "a remote (throttle) failsafe", 6: "a battery failsafe", 8: "lost the laptop link (ground station failsafe)",
          9: "a geofence breach", 10: "couldn't change flight mode", 11: "a GPS problem", 12: "a crash was detected", 15: "a parachute problem",
          16: "the position estimate went bad (EKF check)", 17: "the position estimate failsafe", 18: "a barometer problem",
          19: "the processor was overloaded", 21: "a terrain failsafe", 24: "a vibration failsafe (thrust loss or bad vibration)",
          25: "an internal error", 29: "thrust loss was detected", 30: "a sensor failsafe"}


def level(value, limits):
    return None if value is None else "low" if value <= limits[0] else "moderate" if value <= limits[1] else "high"


def rms(values):
    return math.sqrt(sum(v * v for v in values) / len(values)) if values else None


def analyse(path):
    """Measures one log file. Returns a dict of plain numbers; "airSeconds" is 0 if the drone never left the ground."""
    m = ds.mavutil.mavlink_connection(str(path))
    air, t0, rates, att, thr, vibe, clips, errors, modes, volts, texts = [], None, [], [], [], [], 0, [], [], [], []
    armed, flying, mode, tuning = False, False, None, {}
    while True:
        x = m.recv_match(type=["ARM", "CTUN", "RATE", "ATT", "VIBE", "ERR", "MODE", "BAT", "MSG", "PARM"])
        if x is None:
            break
        t, s = x.get_type(), getattr(x, "TimeUS", 0) / 1e6
        if t == "ARM":
            armed = bool(x.ArmState)
        elif t == "CTUN":
            now = armed and x.ThO > AIRBORNE
            if now and not flying:
                t0 = s
                if mode:
                    modes.append(mode)          # the mode it took off in, as well as any it changed to in the air
            if flying and not now and t0 is not None:
                air.append((t0, s))
            flying = now
            if flying:
                thr.append(x.ThO)
        elif t == "RATE":
            if flying:
                rates.append((s, x.RDes - x.R, x.PDes - x.P, x.YDes - x.Y))
        elif t == "ATT" and flying:
            att.append((s, x.DesRoll - x.Roll, x.DesPitch - x.Pitch, x.Roll, x.Pitch))
        elif t == "VIBE" and getattr(x, "IMU", 0) == 0:
            clips = max(clips, x.Clip)
            if flying:
                vibe.append(max(x.VibeX, x.VibeY, x.VibeZ))
        elif t == "ERR" and x.ECode:
            errors.append(ERRORS.get(x.Subsys, "error %d/%d" % (x.Subsys, x.ECode)))
        elif t == "MODE":
            mode = ds.mavutil.mode_mapping_acm.get(x.Mode, "mode %d" % x.Mode).replace("_", " ").title()
            if flying:
                modes.append(mode)
        elif t == "PARM":
            if x.Name in starting_values.PARAMS:
                tuning[x.Name] = x.Value        # the tuning settings the drone flew with
        elif t == "BAT" and getattr(x, "Inst", 0) == 0 and flying:
            volts.append(x.Volt)
        elif t == "MSG":
            texts.append(x.Message)
    if flying and t0 is not None:
        air.append((t0, s))
    seconds = sum(b - a for a, b in air)
    # A throttle dip of a moment in the middle of a hop is not a landing
    hops = sum(1 for i, (a, b) in enumerate(air) if i == 0 or a - air[i - 1][1] > SAME_HOP)
    # The longest stretch where it stayed within five degrees of level: what "a steady hover" means here
    steady, began, last = 0.0, None, None
    for s, _, _, roll, pitch in att:
        calm = abs(roll) < 5 and abs(pitch) < 5
        if calm and began is not None and s - last < 1:
            steady = max(steady, s - began)
        elif calm:
            began = s
        else:
            began = None
        last = s
    per_second = len(rates) / seconds if seconds else 0
    out = {"airSeconds": round(seconds), "steadySeconds": round(steady), "flights": hops,
           "shakeRoll": rms([r for _, r, _, _ in rates]), "shakePitch": rms([p for _, _, p, _ in rates]), "shakeYaw": rms([y for _, _, _, y in rates]),
           "leanError": rms([math.hypot(r, p) for _, r, p, _, _ in att]),
           "hoverThrottle": statistics.median(thr) if thr else None, "vibration": statistics.mean(vibe) if vibe else None, "clipping": clips,
           "lowestVolts": min(volts) if volts else None, "errors": sorted(set(errors)), "modes": list(dict.fromkeys(modes)),
           "ratePerSecond": round(per_second), "firmware": next((t for t in texts if t.startswith("ArduCopter")), None)}
    return dict({k: round(v, 2) if isinstance(v, float) else v for k, v in out.items()}, tuning=tuning)


def words(a, before=None):
    """What to tell the person: rows of (what, this flight, the flight before), remarks, and the one next step."""
    if not a["airSeconds"]:
        return [], ["This log has no flight in it: the drone was never armed with the throttle up."], "Fly, then read the log again."
    show = {"airSeconds": ("In the air", lambda v: "%d s" % v), "steadySeconds": ("Longest level stretch", lambda v: "%d s" % v),
            "shakeRoll": ("Shaking, side to side", lambda v: "%s (%.0f)" % (level(v, SHAKE), v)),
            "shakePitch": ("Shaking, forwards and back", lambda v: "%s (%.0f)" % (level(v, SHAKE), v)),
            "hoverThrottle": ("Throttle while flying", lambda v: "%d%%" % round(v * 100)),
            "vibration": ("Vibration", lambda v: "%s (%.0f)" % (level(v, VIBRATION), v)),
            "lowestVolts": ("Lowest battery voltage", lambda v: "%.1f V" % v),
            "modes": ("Flight modes", lambda v: ", ".join(v) if v else "–"),
            "errors": ("Errors the drone logged", lambda v: ", ".join(v) if v else "none")}
    rows = [(name, "–" if a.get(k) is None else f(a[k]), "–" if not before or before.get(k) is None else f(before[k])) for k, (name, f) in show.items()]
    remarks = []
    if a["ratePerSecond"] < 50:
        remarks.append("The log has the turn rates only %d times a second, so quick shaking may be missed. Fast logging "
                       "(LOG_BITMASK) shows it properly." % a["ratePerSecond"])
    if a["clipping"]:
        remarks.append("The motion sensor hit its limit %d times (clipping), which means hard knocks or very strong vibration." % a["clipping"])
    if a["hoverThrottle"] is not None and a["hoverThrottle"] > 0.65:
        remarks.append("It needs %d%% throttle to fly, which leaves little in hand. Heavy for its motors, or a tired battery." % round(a["hoverThrottle"] * 100))
    shake = max(a["shakeRoll"] or 0, a["shakePitch"] or 0)
    if before and before.get("airSeconds"):
        was = max(before.get("shakeRoll") or 0, before.get("shakePitch") or 0)
        if was and shake < 0.7 * was:
            remarks.append("It shook clearly less than in the flight before.")
        elif was and shake > 1.4 * was:
            remarks.append("It shook clearly more than in the flight before.")
    # One next step, the most pressing first
    if a["errors"]:
        step = "The drone logged %s. Find out why before flying again." % " and ".join(a["errors"])
    elif level(a["vibration"], VIBRATION) == "high" or a["clipping"]:
        step = "Deal with the vibration before any tuning: check the props for damage and balance, the motors for play, and that the flight controller sits on its soft mounts."
    elif level(shake, SHAKE) == "high":
        step = ("It is shaking a lot, which means the control settings are too strong or too weak for this drone. Don't fly it higher. "
                "Next: open \"Starting values for tuning\" on this card. If it has them already, halve the roll and pitch gains there. "
                "Either way you see the changes first and approve them.")
    elif a["steadySeconds"] < LONG_ENOUGH:
        step = ("It flew well enough to go on. Next: a level hover at about 1.5 m for %d seconds or more in calm air, in AltHold (mode switch "
                "in the middle), so that the motor noise can be measured for the noise filter." % LONG_ENOUGH)
    else:
        step = ("The hover was long and level enough to measure the motor noise. Next: set the noise filter from this log with ArduPilot's "
                "Filter Review tool (https://firmware.ardupilot.org/Tools/WebTools/FilterReview/), then tune the gains.")
    return rows, remarks, step


def changed_since(tuning, params):
    """The tuning settings that are different on the drone now from what it flew with in a log. Both are {setting: value}."""
    return sorted(p for p, v in (tuning or {}).items() if p in params and not ds.same(params[p], v))


def now_differs(found, params):
    """A report as the page shows it, corrected for a drone whose tuning has been changed since the flight: its advice was about
    the settings it flew with, so the next step is to fly again."""
    changed = changed_since(found.get("tuning"), params)
    if not changed or not found.get("rows"):
        return found
    names = [starting_values.LABELS[p][0].lower() for p in changed]
    said = ("%d tuning settings have been changed on the drone since this flight (%s%s), so the numbers above show how it flew before them."
            % (len(changed), ", ".join(names[:3]), " and others" if len(names) > 3 else "")) if len(changed) > 1 else (
            "The %s has been changed on the drone since this flight, so the numbers above show how it flew before that." % names[0])
    return dict(found, remarks=list(found.get("remarks") or []) + [said], changed=len(changed),
                next="The settings have changed since this flight. Fly again to see the effect: a level hover at about 1.5 m for 30 seconds in calm air, in AltHold (mode switch in the middle). Then read the new log.")


def newest(board, wait=lambda: None):
    """The drone's log list: [(id, bytes, when it was written as seconds since 1970)], oldest first. Asks only; changes nothing."""
    found, before = {}, board.also
    last = [None]

    def hear(t, x):
        if t == "LOG_ENTRY":
            last[0] = x.last_log_num
            if x.size:
                found[x.id] = (x.id, x.size, x.time_utc)
    board.also = hear
    try:
        for _ in range(3):
            board.m.mav.log_request_list_send(board.sysid, 1, 0, 0xFFFF)
            board.listen(2.5, lambda: last[0] is not None and (not last[0] or last[0] in found))
            wait()
            if last[0] is not None:
                break
    finally:
        board.also = before
    return [found[i] for i in sorted(found)]


def fetch(board, entry, path, progress=lambda done, size: None, stop=lambda: False):
    """Copies one log from the drone to a file, asking again for any part that didn't arrive. A Problem if it can't be completed."""
    number, size, _ = entry
    if board.armed:
        raise ds.Problem("The drone is ARMED. It only gives its log out while disarmed.")
    board.note("Fetching log %d from the drone: %d KB" % (number, size // 1024))
    data, got, before = bytearray(size), [0], board.also
    have = set()

    def hear(t, x):
        if t == "LOG_DATA" and x.id == number and x.count and x.ofs % CHUNK == 0 and x.ofs not in have and x.ofs < size:
            data[x.ofs:x.ofs + x.count] = bytes(x.data[:x.count])
            have.add(x.ofs)
            got[0] += x.count
    board.also = hear
    try:
        want, quiet, began = range(0, size, CHUNK), 0, time.time()
        board.m.mav.log_request_data_send(board.sysid, 1, number, 0, 0xFFFFFFFF)
        while len(have) < len(want):
            if stop():
                raise ds.Problem("Stopped. The log wasn't read.")
            at = len(have)
            board.listen(1.0, lambda: len(have) >= len(want))
            progress(got[0], size)
            if len(have) > at:
                quiet = 0
                continue
            quiet += 1
            if quiet > 12:
                raise ds.Problem("The drone stopped sending its log (%d of %d KB arrived). Check the cable and try again." % (got[0] // 1024, size // 1024))
            # Ask again from the first gap, a stretch at a time, so that one lost message doesn't restart the lot
            gap = next(o for o in want if o not in have)
            board.m.mav.log_request_data_send(board.sysid, 1, number, gap, 0xFFFFFFFF if quiet < 3 else CHUNK * 200)
        board.note("Log %d read: %d KB in %d seconds" % (number, size // 1024, time.time() - began))
    finally:
        board.also = before
        board.m.mav.log_request_end_send(board.sysid, 1)
    Path(path).parent.mkdir(parents=True, exist_ok=True)
    Path(path).write_bytes(bytes(data))
    return path


def review(folder, name):
    """Measures a fetched log, keeps the numbers beside it, and puts them next to the flight before. Returns what the page shows."""
    folder = Path(folder)
    a = analyse(folder / (name + ".bin"))
    (folder / (name + ".json")).write_text(json.dumps(a, indent=1), encoding="utf-8")
    before = None
    for f in sorted(folder.glob("*.json"), reverse=True):
        if f.stem < name:
            try:
                earlier = json.loads(f.read_text(encoding="utf-8"))
            except (OSError, ValueError):
                continue
            if earlier.get("airSeconds"):
                before = earlier
                break
    rows, remarks, step = words(a, before)
    return {"name": name, "rows": [list(r) for r in rows], "remarks": remarks, "next": step, "compared": bool(before), "tuning": a.get("tuning") or {}}


if __name__ == "__main__":
    measured = analyse(sys.argv[1])
    table, said, then = words(measured)
    for what, now, _ in table:
        print("%-28s %s" % (what, now))
    print("\n".join(said))
    print("\nNext:", then)

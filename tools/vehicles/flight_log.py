"""After a flight: fetches the drone's own log over USB and says in plain words how the flight went (the Drones page, fleet.py).

The radio link shows a flight a few times a second. The drone's own log has it hundreds of times a second, which is the only
place fast shaking, vibration and the drone's own errors can be seen. This reads the newest log, measures the part where the
drone was in the air, compares it with the flight before, and names one next step.

  python tools/vehicles/flight_log.py some-log.bin        # what the page would say about a log file you already have

Reading a log changes nothing on the drone. The drone only gives logs out while it is disarmed.

The limits below are first guesses for a small quad, apart from vibration, which follows ArduPilot's own guidance
(https://ardupilot.org/copter/docs/common-measuring-vibration.html: under 30 m/s/s is fine, over 60 is a problem).
"""
import cmath
import collections
import json
import math
import statistics
import sys
import time
from pathlib import Path

import drone_setup as ds
import noise_filter
import own_sets
import starting_values

M = ds.M
CHUNK = 90                              # bytes in one LOG_DATA message
AIRBORNE = 0.12                         # throttle output above which the drone is taken to be flying
SHAKE = (15.0, 40.0)                    # degrees a second of rate error (RMS): up to the first is low, over the second is high
VIBRATION = (30.0, 60.0)
SPAN = 0.02                             # seconds over which turn-rate errors are averaged before they count as shaking
GYRO = 1                                # the sensor type of a gyro batch in the log (ISBH.type)
MOST_BATCHES, FEWEST_BATCHES = 80, 6    # gyro batches read for the motor noise, and how few still give an answer
LOWEST_NOISE = 50                       # Hz: below this it is the drone moving, not its motors
HOVER_SECONDS = 20                      # a level stretch this long counts as a good hover for the tune in the air
HOLD_SECONDS, HOLD_WITHIN = 20, 1.5     # a Loiter hold: this long, and on average within this many metres of its spot (a guess)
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
    # Whether it is armed isn't known until the log says so. A log can begin with the drone already armed or in the air, with no
    # record of the arming in it: one that was started at the moment of arming, or any log when the drone starts a new file for
    # each flight (LOG_FILE_DSRMROT). Until told otherwise, throttle going to the motors is taken as proof enough: a disarmed
    # drone sends none.
    armed, flying, mode, tuning = None, False, None, {}
    batches, batch, north, hold, settings = [], None, None, [], {}
    while True:
        x = m.recv_match(type=["ARM", "CTUN", "RATE", "ATT", "VIBE", "ERR", "MODE", "BAT", "MSG", "PARM", "ISBH", "ISBD", "PSCN", "PSCE"])
        if x is None:
            break
        t, s = x.get_type(), getattr(x, "TimeUS", 0) / 1e6
        if t == "ARM":
            armed = bool(x.ArmState)
        elif t == "CTUN":
            now = armed is not False and x.ThO > AIRBORNE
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
            if x.Name in starting_values.PARAMS or x.Name in noise_filter.PARAMS:
                tuning[x.Name] = x.Value        # the tuning settings the drone flew with
            if x.Name in ("INS_LOG_BAT_OPT", "INS_LOG_BAT_MASK", "INS_HNTCH_ENABLE", "INS_HNTCH_FREQ", "INS_HNTCH_BW", "INS_GYRO_FILTER"):
                settings[x.Name] = x.Value
        elif t == "ISBH":
            # A batch of raw gyro readings, for the motor noise. Kept only from the first gyro, while flying
            batch = None
            if x.type == GYRO and x.instance == 0 and flying and len(batches) < MOST_BATCHES:
                batch = {"at": x.SampleUS / 1e6, "mul": x.mul, "rate": x.smp_rate, "throttle": thr[-1], "xyz": ([], [], [])}
                batches.append(batch)
        elif t == "ISBD":
            if batch is not None:
                for axis, values in zip(batch["xyz"], (x.x, x.y, x.z)):
                    axis.extend(values)
        elif t == "PSCN":
            north = x.TPN - x.PN
        elif t == "PSCE":
            if flying and mode == "Loiter" and north is not None:
                hold.append((s, math.hypot(north, x.TPE - x.PE)))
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
    rates = slowed(rates)
    # The longest unbroken stay in Loiter, and how far it was from where it meant to be
    stays, start = [], None
    for i, (s, _) in enumerate(hold):
        if start is None or s - hold[i - 1][0] > 1:
            start = i
            stays.append([i, i])
        stays[-1][1] = i
    stay = max(stays, key=lambda z: hold[z[1]][0] - hold[z[0]][0]) if stays else None
    held = [e for _, e in hold[stay[0]:stay[1] + 1]] if stay else []
    out = {"airSeconds": round(seconds), "steadySeconds": round(steady), "flights": hops,
           "shakeRoll": rms([r for _, r, _, _ in rates]), "shakePitch": rms([p for _, _, p, _ in rates]), "shakeYaw": rms([y for _, _, _, y in rates]),
           "leanError": rms([math.hypot(r, p) for _, r, p, _, _ in att]),
           "hoverThrottle": statistics.median(thr) if thr else None, "vibration": statistics.mean(vibe) if vibe else None, "clipping": clips,
           "lowestVolts": min(volts) if volts else None, "errors": sorted(set(errors)), "modes": list(dict.fromkeys(modes)),
           "ratePerSecond": round(per_second), "firmware": next((t for t in texts if t.startswith("ArduCopter")), None),
           "loiterSeconds": round(hold[stay[1]][0] - hold[stay[0]][0]) if stay else 0, "loiterError": rms(held)}
    out["noise"] = noise(batches, settings) if seconds else None
    return dict({k: round(v, 2) if isinstance(v, float) else v for k, v in out.items()}, tuning=tuning)


def slowed(rates):
    """Turn-rate errors averaged over short spans, so that fast logging measures the same shaking as slow logging does: wobble
    you can see, not the motors' buzz."""
    out, span = [], []
    for r in rates:
        if span and r[0] - span[0][0] >= SPAN:
            out.append(tuple(sum(v[i] for v in span) / len(span) for i in range(4)))
            span = []
        span.append(r)
    return out


def spectrum(values):
    """The strength of each frequency in a run of readings whose length is a power of two (a plain FFT, Hann window)."""
    n = len(values)
    mean = sum(values) / n
    a = [complex((v - mean) * (0.5 - 0.5 * math.cos(2 * math.pi * i / n))) for i, v in enumerate(values)]
    j = 0
    for i in range(1, n):
        bit = n >> 1
        while j & bit:
            j ^= bit
            bit >>= 1
        j |= bit
        if i < j:
            a[i], a[j] = a[j], a[i]
    size = 2
    while size <= n:
        step = cmath.exp(-2j * math.pi / size)
        for start in range(0, n, size):
            w = 1 + 0j
            for k in range(start, start + size // 2):
                u, v = a[k], a[k + size // 2] * w
                a[k], a[k + size // 2] = u + v, u - v
                w *= step
        size *= 2
    return [abs(v) * 4 / n for v in a[:n // 2]]


def noise(batches, settings):
    """Where the motors' noise sits in the gyro readings of a hover: {"freq": Hz, "level", "clear", "throttle", ...} or a reason
    why it can't be told. Uses the batches flown near the usual throttle, so that take-off and landing don't smear the peak."""
    if not batches:
        return {"why": "off" if not settings.get("INS_LOG_BAT_MASK") else "none"}
    usual = statistics.median(b["throttle"] for b in batches)
    used = [b for b in batches if abs(b["throttle"] - usual) <= 0.15 * usual and len(b["xyz"][0]) >= 256]
    if len(used) < FEWEST_BATCHES:
        return {"why": "short", "batches": len(used)}
    n = 1 << (min(len(b["xyz"][0]) for b in used).bit_length() - 1)
    rate = used[0]["rate"]
    power = [0.0] * (n // 2)
    for b in used:
        for axis in b["xyz"][:2]:              # roll and pitch: the two that the rate controller fights hardest over
            for i, v in enumerate(spectrum([r / b["mul"] for r in axis[:n]])):
                power[i] += v * v
    strength = [math.sqrt(v / len(used)) for v in power]
    hz = rate / n
    lo, hi = int(LOWEST_NOISE / hz) + 1, int(0.45 * rate / hz)
    band = strength[lo:hi]
    if not band:
        return {"why": "slow", "rate": round(rate)}
    peak = max(range(lo, hi), key=lambda i: strength[i])
    floor = statistics.median(band)
    aim = settings.get("INS_HNTCH_FREQ") if settings.get("INS_HNTCH_ENABLE") else None
    near = [strength[i] for i in range(lo, hi) if aim and 0.85 * aim <= i * hz <= 1.15 * aim]
    return {"freq": round(peak * hz), "level": round(math.degrees(strength[peak]), 2), "clear": round(strength[peak] / floor, 1) if floor else None,
            "throttle": round(statistics.median(b["throttle"] for b in used), 3), "batches": len(used), "rate": round(rate),
            "afterFilter": bool(int(settings.get("INS_LOG_BAT_OPT", 0)) & 2), "notch": aim, "left": round(math.degrees(max(near)), 2) if near else None}


def noise_words(v):
    if not v or v.get("why"):
        return "not recorded" if (v or {}).get("why") == "off" else "too short to tell"
    if v.get("afterFilter") and v.get("left") is not None:
        return "after the filter: %.1f left at %d Hz" % (v["left"], v["notch"])
    if v.get("afterFilter"):
        return "after filtering: %.1f at %d Hz" % (v["level"], v["freq"])
    return "%d Hz, %s (%.1f)" % (v["freq"], "clear" if (v.get("clear") or 0) >= noise_filter.CLEAR else "faint", v["level"])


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
            "noise": ("Motor noise", noise_words),
            "loiterSeconds": ("Holding its place in Loiter", lambda v: "–" if not v else "%d s" % v),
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
    else:
        step = after_shaking(a)
    return rows, remarks, step


def after_shaking(a):
    """The next step for a flight with nothing wrong in it: the noise filter, then a Loiter hold, then the tune in the air."""
    noise = a.get("noise") or {}
    if not noise.get("notch"):
        ok, why = noise_filter.usable(noise)
        if ok:
            return ("The motor noise shows clearly at %d Hz. Next: open \"Noise filter\" on this card to see the filter settings "
                    "this gives, and approve them." % noise["freq"])
        return ("It flew well enough to go on, but the motor noise can't be read yet: %s Next: a level hover at about 1.5 m for %d seconds "
                "or more in calm air, in AltHold (mode switch in the middle)." % (why[0].lower() + why[1:], LONG_ENOUGH))
    if holds(a):
        return ("The noise filter is on and it held its place in Loiter for %d seconds, within %.1f m. Next: the tune in the air. Open "
                "\"Tune in the air\" on this card." % (a["loiterSeconds"], a["loiterError"]))
    if a.get("loiterSeconds"):
        return ("It was in Loiter for %d seconds and wandered %.1f m from its spot. Next: try the Loiter hold again in calmer air, %d seconds "
                "with your hands off the sticks. If it still wanders, check the compass calibration and the GPS count before any tuning in the air."
                % (a["loiterSeconds"], a["loiterError"] or 0, HOLD_SECONDS))
    return ("The noise filter is on. Next: at about 1.5 m, switch to Loiter (mode switch at the last position) and let it hold its place "
            "for %d seconds with your hands off the sticks." % HOLD_SECONDS)


def holds(a):
    """Whether a flight shows a steady Loiter hold: long enough, and close enough to where it meant to be."""
    return (a.get("loiterSeconds") or 0) >= HOLD_SECONDS and a.get("loiterError") is not None and a["loiterError"] <= HOLD_WITHIN


def hovers(a):
    """Whether a flight shows a good hover: level for long enough, not shaking a lot, no errors, no bad vibration."""
    return (a.get("steadySeconds", 0) >= HOVER_SECONDS and not a.get("errors") and not a.get("clipping")
            and level(max(a.get("shakeRoll") or 0, a.get("shakePitch") or 0), SHAKE) != "high" and level(a.get("vibration"), VIBRATION) != "high")


def changed_since(tuning, params):
    """The tuning settings that are different on the drone now from what it flew with in a log. Both are {setting: value}."""
    return sorted(p for p, v in (tuning or {}).items() if p in params and not ds.same(params[p], v))


def now_differs(found, params):
    """A report as the page shows it, corrected for a drone whose tuning has been changed since the flight: its advice was about
    the settings it flew with, so the next step is to fly again."""
    changed = changed_since(found.get("tuning"), params)
    if not changed or not found.get("rows"):
        return found
    names = [own_sets.LABELS[p][0].lower() for p in changed]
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


def clock(seconds):
    return "%d min %02d s" % (seconds // 60, seconds % 60) if seconds >= 60 else "%d s" % seconds


def fetch(board, entry, path, progress=lambda done, size, rate=None, left=None, resumed=0: None, stop=lambda: False):
    """Copies one log from the drone to a file, asking again for any part that didn't arrive. A Problem if it can't be completed.

    What has arrived is kept beside the file as it goes (name.<size>.part), so a fetch that stops, because the cable was pulled,
    the drone went quiet or someone pressed Stop, carries on from there the next time instead of starting again. progress is
    called about once a second with the bytes so far, the size, bytes a second and seconds left."""
    number, size, _ = entry
    if board.armed:
        raise ds.Problem("The drone is ARMED. It only gives its log out while disarmed.")
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    part = path.with_name("%s.%d.part" % (path.stem, size))
    # Only an unbroken run from the start is kept on disk, so what is there needs no list of holes
    resumed = min(part.stat().st_size, size) // CHUNK * CHUNK if part.exists() else 0
    data, before = bytearray(size), board.also
    if resumed:
        data[:resumed] = part.read_bytes()[:resumed]
    have, got = set(range(0, resumed, CHUNK)), [resumed]
    board.note("Fetching log %d from the drone: %d KB%s" % (number, size // 1024, ", carrying on from %d KB that arrived before" % (resumed // 1024) if resumed else ""))

    def hear(t, x):
        if t == "LOG_DATA" and x.id == number and x.count and x.ofs % CHUNK == 0 and x.ofs not in have and x.ofs < size:
            data[x.ofs:x.ofs + x.count] = bytes(x.data[:x.count])
            have.add(x.ofs)
            got[0] += x.count
    board.also = hear
    kept, recent = resumed, collections.deque([(time.time(), resumed)], maxlen=12)
    try:
        with open(part, "r+b" if resumed else "wb") as f:
            f.truncate(resumed)
            f.seek(resumed)
            want, quiet, began = range(0, size, CHUNK), 0, time.time()
            board.m.mav.log_request_data_send(board.sysid, 1, number, resumed, 0xFFFFFFFF)
            while len(have) < len(want):
                at = len(have)
                board.listen(1.0, lambda: len(have) >= len(want))
                # Onto the disk as far as it is unbroken
                run = kept
                while run < size and run in have:
                    run += CHUNK
                run = min(run, size)
                if run > kept:
                    f.write(data[kept:run])
                    f.flush()
                    kept = run
                recent.append((time.time(), got[0]))
                rate = (recent[-1][1] - recent[0][1]) / max(0.5, recent[-1][0] - recent[0][0])
                progress(got[0], size, rate, (size - got[0]) / rate if rate > 0 else None, resumed)
                if len(have) >= len(want):
                    break
                if stop():
                    raise ds.Problem("Stopped. The %d KB of log %d that arrived are kept, so reading it again carries on from there." % (kept // 1024, number))
                if len(have) > at:
                    quiet = 0
                    continue
                quiet += 1
                if quiet > 12:
                    raise ds.Problem("The drone stopped sending its log (%d of %d KB arrived, and are kept). Check the cable, then read it again: it carries on from there."
                                     % (kept // 1024, size // 1024))
                # Ask again from the first gap, a stretch at a time, so that one lost message doesn't restart the lot
                gap = next(o for o in range(kept // CHUNK * CHUNK, size, CHUNK) if o not in have)
                board.m.mav.log_request_data_send(board.sysid, 1, number, gap, 0xFFFFFFFF if quiet < 3 else CHUNK * 200)
            f.write(data[kept:])
        board.note("Log %d read: %d KB in %s" % (number, (size - resumed) // 1024, clock(int(time.time() - began))))
    finally:
        board.also = before
        board.m.mav.log_request_end_send(board.sysid, 1)
    part.replace(path)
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
    return {"name": name, "rows": [list(r) for r in rows], "remarks": remarks, "next": step, "compared": bool(before), "tuning": a.get("tuning") or {},
            "noise": a.get("noise"), "hovers": hovers(a), "holds": holds(a), "filtered": bool((a.get("noise") or {}).get("notch"))}


if __name__ == "__main__":
    measured = analyse(sys.argv[1])
    table, said, then = words(measured)
    for what, now, _ in table:
        print("%-28s %s" % (what, now))
    print("\n".join(said))
    print("\nNext:", then)

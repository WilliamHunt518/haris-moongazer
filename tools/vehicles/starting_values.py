"""Starting values for tuning one drone, from its propeller size and battery cells.

They are ArduPilot's own advice for a first tuning flight, from two pages of its Copter manual:
  https://ardupilot.org/copter/docs/setting-up-for-tuning.html   (filters, thrust curve, battery range, by propeller size)
  https://ardupilot.org/copter/docs/initial-tuning-flight.html   (halve the roll and pitch gains if it shakes; log motor noise)
Only the numbers and the rules are taken from there. They are a place to start, not a tune: the tune comes from flights.

Nothing here talks to a drone. fleet.py keeps the choice with the drone, shows what would change, and writes on the usual press.
"""

NAME = "starting-values"
TITLE = "Starting values for tuning"
KEY = "tune"            # where the choice is kept in a drone's record
ASK = "Choose the propeller size and the number of battery cells first."

# By propeller size, as the manual's table has it. It has no row under 5 inches, so smaller props use the 5 inch row.
SIZES = {
    "5": {"name": "5 inches or smaller", "gyro": 80, "expo": 0.55},
    "10": {"name": "About 10 inches", "gyro": 40, "expo": 0.65},
    "20": {"name": "20 inches or larger", "gyro": 20, "expo": 0.75},
}
CELLS = range(1, 15)
HALVINGS = range(0, 4)
# ArduCopter's own roll and pitch gains (AC_AttitudeControl_Multi.h), which the halving starts from
GAINS = {"P": 0.135, "I": 0.135, "D": 0.0036}
FAST_ATTITUDE = 1           # LOG_BITMASK bit 0: turn rates logged at full speed, so that shaking shows in the log

LABELS = {
    "INS_GYRO_FILTER": ("Gyro filter", "Hz"),
    "ATC_RAT_RLL_FLTT": ("Roll target filter", "Hz"), "ATC_RAT_RLL_FLTD": ("Roll damping filter", "Hz"),
    "ATC_RAT_PIT_FLTT": ("Pitch target filter", "Hz"), "ATC_RAT_PIT_FLTD": ("Pitch damping filter", "Hz"),
    "ATC_RAT_YAW_FLTT": ("Yaw target filter", "Hz"), "ATC_RAT_YAW_FLTE": ("Yaw error filter", "Hz"),
    "ATC_RAT_RLL_P": ("Roll gain P", None), "ATC_RAT_RLL_I": ("Roll gain I", None), "ATC_RAT_RLL_D": ("Roll gain D", None),
    "ATC_RAT_PIT_P": ("Pitch gain P", None), "ATC_RAT_PIT_I": ("Pitch gain I", None), "ATC_RAT_PIT_D": ("Pitch gain D", None),
    "MOT_BAT_VOLT_MAX": ("Battery voltage when full", "V"), "MOT_BAT_VOLT_MIN": ("Battery voltage when empty", "V"),
    "MOT_THST_EXPO": ("Thrust curve", None),
    "INS_LOG_BAT_MASK": ("Log motor noise for the noise filter", None),
    "LOG_BITMASK": ("What the flight log records", None),
}
PARAMS = tuple(LABELS)


def choice(x, known=None):
    """A clean {props, cells, halved} from what the page sent, or None if it isn't one."""
    try:
        props, cells, halved = str(x.get("props")), int(x.get("cells")), int(x.get("halved") or 0)
    except (TypeError, ValueError):
        return None
    return {"props": props, "cells": cells, "halved": halved} if props in SIZES and cells in CELLS and halved in HALVINGS else None


def values(c, params):
    """{setting: value} for a choice. params is what the drone has now: only its logging switches are read, to keep them on."""
    size = SIZES[c["props"]]
    half = size["gyro"] / 2
    v = {"INS_GYRO_FILTER": size["gyro"], "ATC_RAT_YAW_FLTT": half, "ATC_RAT_YAW_FLTE": 2,
         "MOT_BAT_VOLT_MAX": round(4.2 * c["cells"], 2), "MOT_BAT_VOLT_MIN": round(3.3 * c["cells"], 2),
         "MOT_THST_EXPO": size["expo"], "INS_LOG_BAT_MASK": 1,
         "LOG_BITMASK": int(params.get("LOG_BITMASK", 0)) | FAST_ATTITUDE}
    for axis in ("RLL", "PIT"):
        v["ATC_RAT_%s_FLTT" % axis] = v["ATC_RAT_%s_FLTD" % axis] = half
        for gain, usual in GAINS.items():
            v["ATC_RAT_%s_%s" % (axis, gain)] = round(usual * 0.5 ** c["halved"], 6)
    return {p: float(x) for p, x in v.items() if p in params}


def says(c):
    size = SIZES[c["props"]]["name"].lower()
    gains = ("ArduCopter's usual roll and pitch gains", "roll and pitch gains halved", "roll and pitch gains halved twice",
             "roll and pitch gains halved three times")[c["halved"]]
    return "Props %s, %d battery cell%s, %s" % (size, c["cells"], "" if c["cells"] == 1 else "s", gains)

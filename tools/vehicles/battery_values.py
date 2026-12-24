"""Battery settings for one drone, from its pack: capacity and cells.

Packs differ between drones, so these are chosen per drone and never part of everyone's settings. The per-cell figures are the
ones Will agreed for Drone 1's four-cell 1000 mAh pack on 23 Dec 2026 (14.4 V low, 14.0 V critical, 16.0 V to arm, 35% left
counts as low); other packs get the same figures per cell. How much charge left counts as low can be typed instead, because
a bigger pack doesn't need a third of itself in hand: Drone 1's 2000 mAh packs use 400 mAh (24 Dec 2026). Nothing here talks to a drone: fleet.py keeps the choice with the
drone, shows what would change, and writes on the usual press.
"""

NAME, TITLE, KEY = "battery", "Battery", "battery"
ASK = "Type the pack's capacity in mAh and choose its number of cells first."
LOW, CRITICAL, TO_ARM = 3.6, 3.5, 4.0     # volts a cell
LOW_LEFT = 0.35                             # the share of the capacity that counts as a low battery

LABELS = {
    "BATT_CAPACITY": ("Battery capacity", "mAh"),
    "BATT_LOW_MAH": ("Capacity left that counts as low", "mAh"),
    "BATT_CRT_MAH": ("Capacity left that counts as critical", "mAh"),
    "BATT_FS_VOLTSRC": ("Voltage used for the low-battery check", None),
    "BATT_LOW_VOLT": ("Voltage that counts as low", "V"),
    "BATT_CRT_VOLT": ("Voltage that counts as critical", "V"),
    "BATT_ARM_VOLT": ("Lowest voltage it will arm at", "V"),
}
PARAMS = tuple(LABELS)


def choice(x, known=None):
    try:
        capacity, cells = int(x.get("capacity")), int(x.get("cells"))
    except (TypeError, ValueError):
        return None
    if not (100 <= capacity <= 50000 and 1 <= cells <= 14):
        return None
    c = {"capacity": capacity, "cells": cells}
    if x.get("low") not in (None, "", 0):
        try:
            low = int(x["low"])
        except (TypeError, ValueError):
            return None
        if not 0.1 * capacity <= low <= 0.6 * capacity:      # under a tenth leaves nothing to land on; over 60% is a typing slip
            return None
        if low != default_low(capacity):
            c["low"] = low
    if x.get("critical") not in (None, "", 0):
        try:
            critical = int(x["critical"])
        except (TypeError, ValueError):
            return None
        if not 0.05 * capacity <= critical < (c.get("low") or default_low(capacity)):     # the last resort comes after "low"
            return None
        c["critical"] = critical
    return c


def read(params):
    """The choice that a drone's present values amount to, or None if they aren't a pack this page could have set."""
    try:
        cells = round(params["BATT_LOW_VOLT"] / LOW)
        return choice({"capacity": params["BATT_CAPACITY"], "cells": cells, "low": params["BATT_LOW_MAH"], "critical": params.get("BATT_CRT_MAH")})
    except (KeyError, TypeError, ValueError):
        return None


def default_low(capacity):
    return int(round(LOW_LEFT * capacity))


def values(c, params):
    return {"BATT_CAPACITY": float(c["capacity"]), "BATT_LOW_MAH": float(c.get("low") or default_low(c["capacity"])),
            # The critical charge is left as the drone has it unless a figure is given
            **({"BATT_CRT_MAH": float(c["critical"])} if c.get("critical") else {}),
            "BATT_FS_VOLTSRC": 1.0,             # the voltage with the sag under load taken out, so a hard climb isn't a low battery
            "BATT_LOW_VOLT": round(LOW * c["cells"], 2), "BATT_CRT_VOLT": round(CRITICAL * c["cells"], 2),
            "BATT_ARM_VOLT": round(TO_ARM * c["cells"], 2)}


def says(c):
    return "%d mAh, %d cell%s, low with %d mAh left%s" % (c["capacity"], c["cells"], "" if c["cells"] == 1 else "s", c.get("low") or default_low(c["capacity"]),
                                                          ", critical with %d mAh left" % c["critical"] if c.get("critical") else "")

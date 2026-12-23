"""Battery settings for one drone, from its pack: capacity and cells.

Packs differ between drones, so these are chosen per drone and never part of everyone's settings. The per-cell figures are the
ones Will agreed for Drone 1's four-cell 1000 mAh pack on 23 Dec 2026 (14.4 V low, 14.0 V critical, 16.0 V to arm, 35% left
counts as low); other packs get the same figures per cell. Nothing here talks to a drone: fleet.py keeps the choice with the
drone, shows what would change, and writes on the usual press.
"""

NAME, TITLE, KEY = "battery", "Battery", "battery"
ASK = "Type the pack's capacity in mAh and choose its number of cells first."
LOW, CRITICAL, TO_ARM = 3.6, 3.5, 4.0     # volts a cell
LOW_LEFT = 0.35                             # the share of the capacity that counts as a low battery

LABELS = {
    "BATT_CAPACITY": ("Battery capacity", "mAh"),
    "BATT_LOW_MAH": ("Capacity left that counts as low", "mAh"),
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
    return {"capacity": capacity, "cells": cells} if 100 <= capacity <= 50000 and 1 <= cells <= 14 else None


def values(c, params):
    return {"BATT_CAPACITY": float(c["capacity"]), "BATT_LOW_MAH": float(round(LOW_LEFT * c["capacity"])),
            "BATT_FS_VOLTSRC": 1.0,             # the voltage with the sag under load taken out, so a hard climb isn't a low battery
            "BATT_LOW_VOLT": round(LOW * c["cells"], 2), "BATT_CRT_VOLT": round(CRITICAL * c["cells"], 2),
            "BATT_ARM_VOLT": round(TO_ARM * c["cells"], 2)}


def says(c):
    return "%d mAh, %d cell%s" % (c["capacity"], c["cells"], "" if c["cells"] == 1 else "s")

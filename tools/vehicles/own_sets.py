"""The sets of settings that are worked out for one drone at a time: its starting values for tuning, its battery, its noise filter,
the setting up of its tune in the air.

Each is a small module with the same shape (NAME, TITLE, KEY, LABELS, choice, values, says). A drone's record keeps the choice and
the values under KEY; drone_setup.Profile adds those to what is agreed for that drone, so the usual compare, approve, write and
read back covers them, and so does "Settings match the agreed set". None of them is ever part of every drone's settings.
"""
import math

import battery_values
import noise_filter
import quicktune
import starting_values

ALL = (starting_values, battery_values, noise_filter, quicktune)
BY_NAME = {m.NAME: m for m in ALL}
LABELS = {p: label for m in ALL for p, label in m.LABELS.items()}
MEANS = {p: v for m in ALL for p, v in getattr(m, "MEANS", {}).items()}
PARAMS = tuple(LABELS)


def values(drone):
    """{setting: value} from every set that someone has asked to have written to this drone and that isn't on it yet, as far as
    the drone showed those settings when last read.

    A set that has been on the drone is settled, and is no longer asked for: if the drone differs later, someone changed it on
    purpose with another tool (a new battery size, a tune in the air), and the card asks which is right instead of offering to
    write the old choice back. On 24 Dec 2026 a kept "1000 mAh" went back onto a drone that had been given 2000 that way."""
    out = {}
    for m in ALL:
        t = (drone or {}).get(m.KEY) or {}
        if t.get("pending"):
            out.update(t.get("values") or {})
    return out


META = ("values", "all", "when", "beforeFrom", "pending", "kept")      # in a set's record, what isn't part of the choice itself


def on(t, params):
    """Whether the drone has every value of this set's record."""
    return bool(t) and all(p in params and same(params[p], v) for p, v in (t.get("all") or t["values"]).items())


def same(a, b):
    return math.isclose(a, b, rel_tol=1e-6, abs_tol=1e-6)       # as drone_setup.same: settings travel as 32-bit floats


def settle(drone, params):
    """Marks as settled every set that was waiting to be written and is now on the drone. Returns whether anything changed."""
    changed = False
    for m in ALL:
        t = (drone or {}).get(m.KEY) or {}
        if t.get("pending") and on(t, params):
            t["pending"], changed = False, True
    return changed


def title(params):
    """The sets that some settings belong to, in words, for a warning."""
    names = [m.TITLE.lower() for m in ALL if any(p in m.LABELS for p in params)]
    return ", ".join(names[:-1]) + (" and " if len(names) > 1 else "") + names[-1] if names else ""

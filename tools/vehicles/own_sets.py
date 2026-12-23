"""The sets of settings that are worked out for one drone at a time: its starting values for tuning, its battery, its noise filter,
the setting up of its tune in the air.

Each is a small module with the same shape (NAME, TITLE, KEY, LABELS, choice, values, says). A drone's record keeps the choice and
the values under KEY; drone_setup.Profile adds those to what is agreed for that drone, so the usual compare, approve, write and
read back covers them, and so does "Settings match the agreed set". None of them is ever part of every drone's settings.
"""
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
    """{setting: value} from every set chosen for this drone, as far as the drone showed those settings when last read."""
    out = {}
    for m in ALL:
        out.update(((drone or {}).get(m.KEY) or {}).get("values") or {})
    return out


def title(params):
    """The sets that some settings belong to, in words, for a warning."""
    names = [m.TITLE.lower() for m in ALL if any(p in m.LABELS for p in params)]
    return ", ".join(names[:-1]) + (" and " if len(names) > 1 else "") + names[-1] if names else ""

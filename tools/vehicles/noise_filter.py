"""The noise filter for one drone (ArduPilot's harmonic notch, following the throttle), from the motor noise measured in a hover.

Motors shake the gyro at a frequency that rises with throttle. A notch filter that follows the throttle takes that out before it
reaches the controller, which is what lets the gains go up later. The rules are the manual's
(https://ardupilot.org/copter/docs/common-throttle-based-notch.html): the frequency measured in a hover, the throttle it was
measured at, and a width of half the frequency. flight_log.py does the measuring; nothing here talks to a drone.
"""

NAME, TITLE, KEY = "noise-filter", "Noise filter", "notch"
ASK = "There is no hover with a clear motor noise peak to set the filter from yet. Read a flight log first."
AFTER_FILTER = 2            # INS_LOG_BAT_OPT bit 1: log the gyro after filtering, so the next flight shows what is left

LABELS = {
    "INS_HNTCH_ENABLE": ("Noise filter", None),
    "INS_HNTCH_MODE": ("What the noise filter follows", None),
    "INS_HNTCH_FREQ": ("Motor noise frequency in a hover", "Hz"),
    "INS_HNTCH_BW": ("Width of the noise filter", "Hz"),
    "INS_HNTCH_REF": ("Throttle the noise was measured at", None),
    "INS_LOG_BAT_OPT": ("Which gyro readings the log keeps", None),
}
PARAMS = tuple(LABELS)
MEANS = {"INS_HNTCH_ENABLE": {1: "on"}, "INS_HNTCH_MODE": {1: "the throttle"}, "INS_LOG_BAT_OPT": {2: "after filtering"}}


def usable(noise):
    """Whether a log's noise measurement can set the filter, and if not, why not, in words."""
    if not noise:
        return False, "No flight log has been read yet."
    why = noise.get("why")
    if why == "off":
        return False, "That flight didn't record the motor noise. Write the starting values (they switch the recording on), then fly a hover."
    if why in ("none", "short"):
        return False, "The hover was too short to measure the motor noise. It takes about 15 seconds at a steady throttle."
    if why == "slow":
        return False, "The gyro was logged too slowly to see the motor noise."
    if noise.get("afterFilter"):
        return False, "That flight recorded the gyro after filtering, which shows what the filter left, not where the noise is."
    if (noise.get("clear") or 0) < CLEAR:
        return False, "No clear motor noise stood out in that hover, so there is nothing for the filter to aim at."
    return True, None


CLEAR = 2.5                 # the peak must stand this many times over the level around it


def choice(x, known=None):
    """The filter comes from the newest log that was read, not from anything typed."""
    noise = ((known or {}).get("log") or {}).get("noise")
    if not usable(noise)[0]:
        return None
    return {"freq": int(noise["freq"]), "throttle": round(float(noise["throttle"]), 2), "level": noise.get("level"),
            "log": (known.get("log") or {}).get("name")}


def values(c, params):
    return {"INS_HNTCH_ENABLE": 1.0, "INS_HNTCH_MODE": 1.0, "INS_HNTCH_FREQ": float(c["freq"]), "INS_HNTCH_BW": float(round(c["freq"] / 2)),
            "INS_HNTCH_REF": float(c["throttle"]), "INS_LOG_BAT_OPT": float(int(params.get("INS_LOG_BAT_OPT", 0)) | AFTER_FILTER)}


def says(c):
    return "Aimed at %d Hz, measured at %d%% throttle" % (c["freq"], round(c["throttle"] * 100))

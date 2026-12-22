"""Guides a person through ArduPilot's own compass and motion sensor calibration, for the Drones page (fleet.py).

The drone does the measuring and the sums. This starts them, says what to do next, and never sends calibration values itself.
Nothing is saved on the drone unless it worked. After a failed motion sensor calibration, ArduPilot runs without one until it
is restarted; its old one is still stored and comes back then.
"""
import math
import queue
import time

import drone_setup as ds

M = ds.M
LEVEL = 2.0             # degrees off level in the flat position that are worth a remark
POSITIONS = {1: "Flat, the right way up, on a level table", 2: "On its left side", 3: "On its right side", 4: "Nose pointing down", 5: "Nose pointing up", 6: "Upside down"}
DONE, FAILED = 16777215, 16777216       # what the drone sends in place of a position once it has finished
STILL_THERE = "Nothing was saved, so its old calibration is still there."
WHY = {5: "Readings didn't fit together. Metal, magnets, cables or a phone nearby are the usual reason, or not enough different ways up.",
       6: "The compass seems to be mounted a different way round from what the drone's settings say.",
       7: "The magnetic field was too strong or too weak. Move away from metal, cars and buildings."}


class Guide:
    """One calibration. show(**what the page needs) is called whenever something changes; signals holds what the page pressed."""

    def __init__(self, board, show, signals, meanwhile=lambda: None):
        self.board, self.show, self.signals, self.meanwhile = board, show, signals, meanwhile
        self.acks, self.progress, self.reports, self.asked, self.next = {}, {}, {}, None, None
        self.mask = 0
        board.also = self.hear

    def hear(self, t, x):
        if t == "COMMAND_ACK":
            self.acks[x.command] = x.result
            if x.command in (M.MAV_CMD_DO_START_MAG_CAL, M.MAV_CMD_PREFLIGHT_CALIBRATION):
                self.progress, self.reports, self.asked = {}, {}, None      # anything earlier was about the last calibration
        elif t == "MAG_CAL_PROGRESS":
            self.progress[x.compass_id], self.mask = x.completion_pct, self.mask | x.cal_mask
        elif t == "MAG_CAL_REPORT" and x.compass_id in self.progress:
            self.reports[x.compass_id] = x
        elif t == "COMMAND_LONG" and x.command == M.MAV_CMD_ACCELCAL_VEHICLE_POS:
            self.asked = int(x.param1)

    def wait(self, seconds, until):
        """Listens until something is true, unless the page says stop or the drone goes quiet. Returns whether it became true."""
        end = time.time() + seconds
        while not self.board.listen(min(0.3, max(0.0, end - time.time())), until):
            self.meanwhile()
            while not self.signals.empty():
                x = self.signals.get()
                if x.get("type") == "calibrateStop":
                    raise ds.Problem("Stopped. " + STILL_THERE)
                self.next = x.get("position")
            if self.board.armed:
                raise ds.Problem("The drone was armed, so I stopped. " + STILL_THERE)
            if time.time() - self.board.beat > 40:          # it can be silent for a while as it zeroes its gyros
                raise ds.Problem("The drone stopped answering. Check the cable, then plug it in again.")
            if time.time() >= end:
                return False
        return True

    def ask(self, cmd, *params, seconds=5):
        """Sends a command once. True if the drone accepted it."""
        self.acks.pop(cmd, None)
        self.board.command(cmd, *params)
        return self.wait(seconds, lambda: cmd in self.acks and self.acks[cmd] != M.MAV_RESULT_IN_PROGRESS) and self.acks[cmd] == M.MAV_RESULT_ACCEPTED

    def said(self):
        """The drone's own words since the start, for when it refuses."""
        return " It says: \"%s\"." % self.board.texts[-1] if self.board.texts else ""

    def compass(self):
        """Returns remarks for the person. Every compass must succeed before any is saved."""
        self.board.texts = []
        self.show(message="Starting...")
        for m in (M.MAVLINK_MSG_ID_MAG_CAL_PROGRESS, M.MAVLINK_MSG_ID_MAG_CAL_REPORT):
            self.ask(M.MAV_CMD_SET_MESSAGE_INTERVAL, m, 250000)
        # All compasses in use; no retry and no autosave, so that nothing is saved unless we accept it below
        if not self.ask(M.MAV_CMD_DO_START_MAG_CAL, 0, 0, 0, 0, 0):
            raise ds.Problem("The drone won't start its compass calibration." + self.said())
        try:
            moved, best = time.time(), 0
            while not self.mask or any(self.mask >> i & 1 and i not in self.reports for i in range(8)):
                self.wait(0.5, lambda: False)
                self.show(yours=True, message="Turn the drone slowly, all the way round, in every direction: flat, on each side, nose up, nose down and upside "
                                  "down. If the bar stops, try a way up it hasn't had yet.",
                          percents={str(i): 100 if i in self.reports else p for i, p in sorted(self.progress.items())})
                bad = [r.cal_status for r in self.reports.values() if r.cal_status != M.MAG_CAL_SUCCESS]
                if bad:
                    raise ds.Problem("The compass calibration didn't work. %s %s" % (WHY.get(bad[0], ""), STILL_THERE))
                if sum(self.progress.values()) > best:
                    moved, best = time.time(), sum(self.progress.values())
                if time.time() - moved > 180:
                    raise ds.Problem("Nothing new for three minutes, so I stopped. " + STILL_THERE)
        except ds.Problem:
            self.board.command(M.MAV_CMD_DO_CANCEL_MAG_CAL, 0)
            raise
        if not self.ask(M.MAV_CMD_DO_ACCEPT_MAG_CAL, 0):
            raise ds.Problem("The drone measured its compass but didn't confirm that it saved the result. Do it again before flying." + self.said())
        remarks = []
        if any("No location" in t for t in self.board.texts):
            remarks.append("It had no GPS position, so it couldn't check the strength of the field. Better to do it again once GPS has found it.")
        return remarks

    def accelerometer(self):
        self.board.texts = []
        self.show(message="Put the drone flat and keep it still. It is zeroing its gyros...")
        if not self.ask(M.MAV_CMD_PREFLIGHT_CALIBRATION, 0, 0, 0, 0, 1, seconds=45):
            raise ds.Problem("The drone won't start its motion sensor calibration. Was it still?" + self.said())
        self.next, sampled = None, 0
        while True:
            if not self.wait(10, lambda: self.asked is not None and self.asked > sampled):
                raise ds.Problem("The drone stopped asking for positions." + self.said())
            if self.asked == DONE:
                return []
            if self.asked not in POSITIONS:
                raise ds.Problem("The motion sensor calibration didn't work. The drone may have moved, or two positions were too alike. "
                                 "Try again, or unplug the drone and plug it in again to get its old calibration back.")
            position = self.asked
            view = {"position": position, "of": len(POSITIONS), "place": POSITIONS[position]}
            self.show(message="Keep it still, then press Next. It doesn't have to be exact. Lean it on something solid if you can.", ready=True, yours=True, **view)
            if not self.wait(300, lambda: self.next == position or self.asked != position):
                raise ds.Problem("Nothing happened for five minutes, so I stopped. " + STILL_THERE)
            if self.asked != position:
                continue
            self.show(message="Measuring. Keep it still...", **view)
            if not self.ask(M.MAV_CMD_ACCELCAL_VEHICLE_POS, position):
                raise ds.Problem("The drone didn't take that position." + self.said())
            sampled = position


def calibrate(board, what, show, signals, meanwhile=lambda: None):
    """Runs one calibration to its end. Returns (settings now, remarks). A Problem says what became of the old calibration."""
    while not signals.empty():
        try:
            signals.get_nowait()
        except queue.Empty:
            break
    guide = Guide(board, show, signals, meanwhile)
    try:
        remarks = getattr(guide, what)()
    finally:
        board.also = lambda t, x: None
    show(message="Reading the result back...")
    params = board.read_all()
    tilt = math.degrees(math.hypot(params.get("AHRS_TRIM_X", 0), params.get("AHRS_TRIM_Y", 0)))
    if what == "accelerometer" and tilt > LEVEL:
        remarks.append("In the flat position the flight controller sat %.1f degrees off level. If the drone wasn't on a level table, do this "
                       "again on one. If it was, the flight controller is mounted at that angle, and this is right." % tilt)
    if what not in ds.calibration(params):
        raise ds.Problem("The drone said it worked, but its settings show no calibration. Don't fly it; do it again.")
    return params, remarks

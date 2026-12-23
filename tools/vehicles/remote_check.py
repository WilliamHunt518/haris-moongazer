"""Checks the remote against one drone, for the Drones page (fleet.py): sticks, flight mode switch, arming switch, and what the
drone does when the remote is switched off.

It only listens. The person moves the sticks and switches; this reads the channels the drone receives and compares them with
the drone's own settings. It never arms, never asks for the arming switch to be moved, and never asks for the stick position
that arms a drone (throttle down with yaw right).
"""
import time

import drone_setup as ds

M = ds.M
MOVED, BACK = 300, 150                  # microseconds a channel must move to count, and how near its start counts as let go
STILL = 20                              # a channel that stays within this many microseconds isn't moving
SLOTS = (1230, 1360, 1490, 1620, 1749)  # ArduPilot's bands for the six positions of the flight mode channel
ARMING = {153: "arms and disarms", 154: "arms and disarms", 165: "arms, and stops the motors", 81: "disarms", 31: "stops the motors"}
# Kept with the result: if one of these changes, the check is out of date
SETTINGS = (["RCMAP_ROLL", "RCMAP_PITCH", "RCMAP_THROTTLE", "RCMAP_YAW", "FLTMODE_CH", "FS_THR_ENABLE"]
            + ["FLTMODE%d" % i for i in range(1, 7)] + ["RC%d_REVERSED" % i for i in range(1, 5)])
# (what to do, which stick function, which way the drone must see it go)
STICKS = [("Push the throttle stick all the way up.", "THROTTLE", 1), ("Now pull the throttle stick all the way down.", "THROTTLE", -1),
          ("Push the roll stick all the way to the right, then let go.", "ROLL", 1),
          ("Push the pitch stick all the way forward (away from you), then let go.", "PITCH", -1),
          ("Push the yaw stick all the way to the left, then let go.", "YAW", -1)]
OF = len(STICKS) + 5


class Stopped(ds.Problem):
    pass


class Remote:
    """One check. show(**what the page needs) is called whenever something changes; signals holds what the page pressed."""

    def __init__(self, board, params, show, signals, meanwhile=lambda: None):
        self.board, self.p, self.show, self.signals, self.meanwhile = board, params, show, signals, meanwhile
        self.channels, self.healthy, self.pressed, self.step = [], None, False, 0
        self.throttle = int(params.get("RCMAP_THROTTLE", 3))  # until the throttle step has shown which channel it is
        board.also = self.hear
        for message, micros in ((M.MAVLINK_MSG_ID_RC_CHANNELS, 100000), (M.MAVLINK_MSG_ID_SYS_STATUS, 300000)):
            board.command(M.MAV_CMD_SET_MESSAGE_INTERVAL, message, micros)

    def hear(self, t, x):
        if t == "RC_CHANNELS":
            self.channels = [getattr(x, "chan%d_raw" % i) for i in range(1, 1 + min(x.chancount, 16))]
        elif t == "SYS_STATUS":
            bit = M.MAV_SYS_STATUS_SENSOR_RC_RECEIVER
            self.healthy = bool(x.onboard_control_sensors_present & bit and x.onboard_control_sensors_health & bit)

    def say(self, message, yours=True, ready=False):
        self.step += 1
        self.pressed = False
        self.show(message=message, yours=yours, ready=ready, position=self.step, of=OF, place="Remote check")

    def wait(self, seconds, until):
        """Listens until something is true or the page presses Next. Returns whether it became true. Stop and arming end the check."""
        end = time.time() + seconds
        while not self.board.listen(min(0.2, max(0.0, end - time.time())), until):
            self.meanwhile()
            while not self.signals.empty():
                x = self.signals.get()
                if x.get("type") == "calibrateStop":
                    raise Stopped("Stopped. The remote check isn't done.")
                self.pressed = True
            if self.board.armed:
                raise ds.Problem("The drone armed, so I stopped. Disarm it. The remote check isn't done.")
            if time.time() - self.board.beat > 10:
                raise ds.Problem("The drone stopped answering. Check the cable, then plug it in again.")
            if self.pressed or time.time() >= end:
                return False
        return True

    def pwm(self, channel):
        return self.channels[channel - 1] if 0 < channel <= len(self.channels) else 0

    def seen(self, channel, start):
        """How far the drone sees this channel from where it started, the way round the drone reads it."""
        return (self.pwm(channel) - start[channel - 1]) * (-1 if self.p.get("RC%d_REVERSED" % channel) else 1)

    def settle(self, most=8.0, still=0.6):
        """Waits until no stick or switch has moved for a moment: a hand takes a second or two to push a stick to its end."""
        end, held, since = time.time() + most, list(self.channels[:8]), time.time()
        while time.time() < end:
            self.wait(0.1, lambda: False)
            now = self.channels[:8]
            if len(now) != len(held) or any(abs(x - y) > STILL for x, y in zip(now, held)):
                held, since = list(now), time.time()
            elif time.time() - since >= still:
                return True
        return False

    def stick(self, ask, function, way, again=False):
        """One stick, one direction. Returns (what is wrong: None, "silent", "channel" or "way"; the finding)."""
        want = int(self.p.get("RCMAP_" + function, 0))
        self.settle()                                            # the stick of the step before may still be on its way
        start = list(self.channels)
        # Once the throttle stick is known, the other sticks are looked for on the other channels
        among = [c for c in range(1, min(8, len(start)) + 1) if function == "THROTTLE" or c != self.throttle]
        if again:
            self.show(message=ask, yours=True, ready=False, position=self.step, of=OF, place="Remote check")
        else:
            self.say(ask)
        if not self.wait(30, lambda: [c for c in among if abs(self.pwm(c) - start[c - 1]) > MOVED]):
            return "silent", "No stick movement arrived for \"%s\"" % ask
        self.settle()                                            # read it at the end of its travel, not on the way there
        which = max(among, key=lambda c: abs(self.pwm(c) - start[c - 1]))
        wrong = finding = None
        if which != want:
            wrong = "channel"
            finding = "The %s stick moves channel %d, but the drone reads %s from channel %d." % (function.lower(), which, function.lower(), want)
        elif self.seen(which, start) * way < 0:
            wrong = "way"
            finding = ("The %s stick read the wrong way round for the drone, twice. Check that channel's direction on the remote first%s"
                       % (function.lower(), ": the throttle is reversed on the remote, never on the drone." if function == "THROTTLE"
                          else ". Only if the remote is right, the drone's RC%d_REVERSED is the setting for it." % which))
        elif function == "THROTTLE":
            self.throttle = which
        if function != "THROTTLE":
            self.show(message="Good. Let go of the stick.", yours=True, position=self.step, of=OF, place="Remote check")
            self.wait(6, lambda: abs(self.pwm(which) - start[which - 1]) < BACK)
        return wrong, finding

    def sticks(self):
        """All the stick steps. A stick that reads the wrong way round is asked for once more before it is called reversed."""
        findings = []
        for k, (ask, function, way) in enumerate(STICKS):
            if function == "YAW":
                # Its own step: moving the throttle there must not be taken for the yaw stick
                self.say("Move the throttle stick to the middle and leave it there.")
                self.wait(30, lambda: 1350 < self.pwm(self.throttle) < 1650)
            wrong, finding = self.stick(ask, function, way)
            if wrong == "way":
                once_more = "That read the other way round to what I expected. Once more, to be sure. "
                if function == "THROTTLE" and way < 0:            # down again needs up first
                    self.stick(once_more + STICKS[0][0], function, 1, again=True)
                    wrong, finding = self.stick(ask, function, way, again=True)
                elif function == "THROTTLE":
                    self.show(message=once_more + "Pull the throttle stick all the way down first.", yours=True, position=self.step,
                              of=OF, place="Remote check")
                    self.wait(30, lambda: self.pwm(self.throttle) < 1150)
                    wrong, finding = self.stick(ask, function, way, again=True)
                else:
                    wrong, finding = self.stick(once_more + ask, function, way, again=True)
            if wrong:
                findings.append(finding)
        return findings

    def mode_switch(self):
        """Returns (findings, a note). The drone doesn't change mode for this: positions are read from the channel."""
        channel = int(self.p.get("FLTMODE_CH", 0))
        if not channel:
            return ["The drone has no flight mode switch set (FLTMODE_CH is 0)."], None
        start, seen, others = list(self.channels), [], set()
        names = lambda: ", ".join(self.mode(s) for s in seen)

        def watch():
            slot = 1 + sum(self.pwm(channel) > edge for edge in SLOTS)
            if slot not in seen:
                seen.append(slot)
                self.show(message="Move the flight mode switch to each of its positions, about a second in each. Seen so far: %s. "
                                  "Press Next when you have been through them all." % names(),
                          yours=True, ready=True, position=self.step, of=OF, place="Remote check")
            others.update(c for c in range(5, len(start) + 1) if c != channel and abs(self.pwm(c) - start[c - 1]) > MOVED)
            return False
        self.say("Move the flight mode switch to each of its positions, about a second in each. Press Next when you have been through them all.",
                 ready=True)
        self.wait(120, watch)
        modes = [int(self.p.get("FLTMODE%d" % s, -1)) for s in seen]
        findings = []
        if len(seen) < 2:
            findings.append("The flight mode switch didn't move channel %d, which is where the drone listens for it (FLTMODE_CH).%s"
                            % (channel, " A switch on channel %s did move: is that the one?" % " and ".join(map(str, sorted(others))) if others else ""))
        elif 5 not in modes:
            findings.append("No position of the switch gives Loiter, which HARIS needs for the hand-over. The positions give: %s." % names())
        return findings, "Flight mode switch (channel %d): %s." % (channel, names()) if len(seen) > 1 else None

    def mode(self, slot):
        value = int(self.p.get("FLTMODE%d" % slot, -1))
        return ds.mavutil.mode_mapping_acm.get(value, "mode %d" % value).replace("_", " ").title()

    def arming_switches(self):
        """Only looked at, never moved: a finding if one is in its armed position, and a note of what there is."""
        findings, notes = [], []
        for c in range(1, len(self.channels) + 1):
            does = ARMING.get(int(self.p.get("RC%d_OPTION" % c, 0)))
            if does:
                notes.append("The switch on channel %d %s." % (c, does))
                if self.pwm(c) > 1800 and int(self.p["RC%d_OPTION" % c]) in (153, 154, 165):
                    findings.append("The arming switch (channel %d) is in its armed position. Move it to disarmed." % c)
        return findings, notes

    def run(self):
        """Returns (findings, notes). No findings means the remote and the drone agree."""
        findings, notes = [], []
        self.say("Take the props off, put the battery in and switch the remote on. The receiver gets its power from the battery, not from the USB cable.")
        if not self.wait(90, lambda: self.healthy and len(self.channels) >= 4):
            return ["The drone isn't receiving the remote. Is the battery in, is the remote on, and is it the remote this drone is bound to?"], notes
        findings += self.sticks()
        found, note = self.mode_switch()
        findings += found
        notes += [note] if note else []
        found, more = self.arming_switches()
        findings += found
        notes += more
        self.say("Now switch the remote off, and wait.")
        began = time.time()
        if self.wait(40, lambda: self.healthy is False):
            notes.append("With the remote off, the drone noticed after %d seconds." % round(time.time() - began))
        else:
            findings.append("The drone didn't notice that the remote was switched off. In flight it would carry on as if you were still "
                            "holding the sticks. Check FS_THR_ENABLE, and what the receiver sends when it loses the remote.")
        self.say("Switch the remote on again.")
        if not self.wait(90, lambda: self.healthy):
            findings.append("The remote didn't come back after being switched on again.")
        return findings, notes


def check(board, params, show, signals, meanwhile=lambda: None):
    try:
        return Remote(board, params, show, signals, meanwhile).run()
    finally:
        board.also = lambda t, x: None

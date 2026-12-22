#!/usr/bin/env python3
"""Checks calibrate.py, as the Drones page uses it, against simulated ArduCopters (SITL). No hardware; takes about a minute.

  python tools/vehicles/check_calibration.py ~/ardupilot/build/sitl/bin/arducopter ~/ardupilot/Tools/autotest/default_params/copter.parm

SITL's "calibration" model is a drone in someone's hands: servo outputs 5 to 8 say which way up it is held, or turn it all
the way round. The simulated sensors get known errors, so a calibration has a right answer.
"""
import subprocess
import sys
import tempfile
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from types import SimpleNamespace

import drone_setup as ds
import fleet

HERE = Path(__file__).resolve().parent
SITL, DEFAULTS = (Path(p).expanduser().resolve() for p in sys.argv[1:3])
tmp = Path(tempfile.mkdtemp(prefix="calibration-check-"))
failed = []
HELD = {1: (0, 0), 2: (-90, 0), 3: (90, 0), 4: (0, -90), 5: (0, 90), 6: (180, 0)}      # roll, pitch in degrees


def check(what, ok, output=""):
    print("  ok  " if ok else " FAIL ", what, flush=True)
    if not ok:
        failed.append(what)
        print("      ", output)


class Sim:
    def __init__(self, n):
        self.dir, self.address = tmp / ("sim%d" % n), "tcp:127.0.0.1:%d" % (5760 + 10 * n)
        self.dir.mkdir()
        self.n = n
        self.power_on()
        a = SimpleNamespace(data=tmp / ("data%d" % n), baud=115200, bench=[self.address])
        self.bench, self.key = fleet.Bench(a, ds.Profile(HERE / "drone_profile.json")), self.address
        self.bench.look()
        self.bench.set_up(self.key, self.pressed(number=n, name="Drone %d" % n))
        self.hands = None
        self.restarted = self.back()

    def power_on(self):
        self.p = subprocess.Popen([str(SITL), "-I%d" % self.n, "--model", "calibration", "--speedup", "5", "--defaults", str(DEFAULTS), "--home", "51.5,-0.12,20,0"],
                                  cwd=self.dir, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        time.sleep(1.5)

    def back(self):
        """If the page restarted the drone, waits until the page has read it again. Returns whether it had."""
        if self.key not in self.bench.restarting:
            return False
        if self.hands:
            self.hands.close()
        end = time.time() + 60
        while self.key in self.bench.restarting and time.time() < end:
            time.sleep(0.5)
            self.bench.look()
        self.take_hold()
        return True

    def take_hold(self):
        self.hands = ds.Board("tcp:127.0.0.1:%d" % (5762 + 10 * self.n))        # a second line to the simulator
        self.hands.meet()

    def restart(self):
        self.hands.close()
        self.p.kill()
        self.p.wait()
        self.power_on()
        b = ds.Board(self.address)          # SITL starts once someone listens to its first line
        b.meet()
        b.close()
        self.take_hold()

    @property
    def card(self):
        return self.bench.cards[self.key]

    def pressed(self, **more):
        return dict({"key": self.key, "board": self.card.get("board"), "approve": self.card.get("approve")}, **more)

    def servo(self, *pwm):
        for i, v in enumerate(pwm):
            self.hands.command(ds.M.MAV_CMD_DO_SET_SERVO, 5 + i, v)
        self.hands.listen(0.3)

    def hold(self, position, lean=0):
        roll, pitch = HELD[position]
        self.servo(1150, 1500 + round(500 * (roll + lean) / 180), 1500 + 500 * pitch // 180, 1500)
        self.hands.listen(1.5)

    def set(self, **values):
        for p, v in values.items():
            if not self.hands.write(p, v):
                raise RuntimeError("SITL refused " + p)

    def params(self):
        return self.hands.read_all()

    def calibrate(self, what, person):
        """Runs it as the page does. person(card) is called several times a second and does what someone would."""
        t = threading.Thread(target=self.bench.calibrate, args=(self.key, self.pressed(what=what)))
        t.start()
        while t.is_alive():
            if self.card["stage"] == "calibrate":
                person(self.card)
            time.sleep(0.1)
        self.back()
        return self.card


def unchanged(before, after):
    differ = [p for p in before if ds.is_calibration(p) and not ds.same(before[p], after[p])]
    return not differ


MAGNETS = {"SIM_MAG%d_OFS_%s" % (i, axis): v for i in (1, 2, 3) for axis, v in (("X", 60 + 20 * i), ("Y", -90), ("Z", 35 * i))}


def compass_not_saved(sim):
    sim.set(COMPASS_AUTO_ROT=0, **MAGNETS)
    before = sim.params()
    seen = []

    def stop_part_way(card):
        seen.append(card.get("percents", {}))
        if sum(seen[-1].values()) > 60:
            sim.bench.signal(sim.pressed(type="calibrateStop"))
    sim.servo(1250)
    card = sim.calibrate("compass", stop_part_way)
    check("compass: stopped part way, nothing saved", "Stopped" in str(card.get("trouble")) and unchanged(before, sim.params()), card)
    check("compass: the page is told how far each one is", len(seen[-1]) == 3, seen[-1])

    sim.set(SIM_MAG2_OFS_X=2500)            # one compass next to a magnet; the other two are fine
    card = sim.calibrate("compass", lambda card: None)
    check("compass: one of three fails, so none is saved", "didn't work" in str(card.get("trouble")) and unchanged(before, sim.params()), card)


def compass(sim):
    errors = MAGNETS
    sim.set(COMPASS_AUTO_ROT=0, **errors)
    sim.servo(1250)
    card = sim.calibrate("compass", lambda card: None)
    after = sim.params()
    wrong = {p: (after[p.replace("SIM_MAG1", "COMPASS").replace("SIM_MAG2_OFS", "COMPASS_OFS2").replace("SIM_MAG3_OFS", "COMPASS_OFS3")], v)
             for p, v in errors.items()}
    wrong = {p: x for p, x in wrong.items() if abs(abs(x[0]) - abs(x[1])) > 12}
    check("compass: works, and finds the errors put into the simulator", "is calibrated" in str(card.get("done")) and not wrong, (card, wrong))
    book = ds.Book(sim.bench.a.data)
    check("compass: remembered for this drone", ds.same_calibration(book.drones[card["board"]]["calibration"]["compass"], ds.calibration(after)["compass"]))


def person(sim, places, stop_at=None, lean=0):
    """Turns the drone as places(position) says, presses Next, and presses Stop at stop_at. Returns (positions seen, what to do each time)."""
    done = set()

    def do(card):
        n = card.get("position")
        if not card.get("ready") or n in done:
            return
        done.add(n)
        if n == stop_at:
            sim.bench.signal(sim.pressed(type="calibrateStop"))
            return
        sim.hold(places(n), lean if n == 1 else 0)
        sim.bench.signal(sim.pressed(type="calibrateNext", position=n - 1))        # a second press of the last Next: ignored
        sim.bench.signal(sim.pressed(type="calibrateNext", position=n))
    return done, do


def motion_sensor(sim):
    errors = {"SIM_ACC1_BIAS_X": 0.7, "SIM_ACC1_BIAS_Y": -0.3, "SIM_ACC1_BIAS_Z": 0.8, "SIM_ACC2_BIAS_X": -0.6}
    sim.set(**errors)
    before = sim.params()
    done, do = person(sim, lambda n: n, stop_at=3)
    card = sim.calibrate("accelerometer", do)
    check("motion sensor: stopped at the third position, nothing saved",
          done == {1, 2, 3} and "Stopped" in str(card.get("trouble")) and unchanged(before, sim.params()), (done, card))
    done, do = person(sim, lambda n: 1)
    card = sim.calibrate("accelerometer", do)
    check("motion sensor: carries on from the third position", min(done, default=0) == 3, done)
    check("motion sensor: fails if the drone isn't turned over", "didn't work" in str(card.get("trouble")), card)
    done, do = person(sim, lambda n: n)
    card = sim.calibrate("accelerometer", do)
    after = sim.params()
    wrong = {p: (after[p.replace("SIM_ACC1_BIAS", "INS_ACCOFFS").replace("SIM_ACC2_BIAS", "INS_ACC2OFFS")], v) for p, v in errors.items()}
    wrong = {p: x for p, x in wrong.items() if abs(x[0] - x[1]) > 0.05}
    check("motion sensor: works straight after a failed one, and finds the errors put into the simulator",
          done == set(HELD) and "is calibrated" in str(card.get("done")) and "off level" not in card["done"] and not wrong, (done, card, wrong))
    check("after a calibration the page restarts the drone itself, and reads it again",
          "restarted the drone" in card["done"] and card["stage"] == "right" and "Unplug" not in str(card.get("step")), card)


def failed_then_restarted(sim):
    before = sim.params()
    _, do = person(sim, lambda n: 1)
    card = sim.calibrate("accelerometer", do)
    without = "accelerometer" not in ds.calibration(sim.params())
    sim.restart()
    check("motion sensor: after a failed one, a restart brings the old calibration back", "didn't work" in str(card.get("trouble")) and without
          and "accelerometer" in ds.calibration(before) and unchanged(before, sim.params()), (without, card))
    check("setting a drone up ends with the page restarting it", sim.restarted)
    _, do = person(sim, lambda n: n, lean=5)
    card = sim.calibrate("accelerometer", do)
    check("motion sensor: a flat position that wasn't level is remarked on", "degrees off level" in str(card.get("done")), card)


def copied():
    """Calibrating one of two drones that had the same calibration must not make the other look fine."""
    folder = tmp / "copied"
    (folder / "backups").mkdir(parents=True)
    boards = [SimpleNamespace(id="AAAA 000%d" % i, firmware="x") for i in (1, 2)]
    shared = dict({"P%d" % i: i for i in range(100)}, **{"COMPASS_OFS_%s" % a: v for a, v in (("X", 5), ("Y", 6), ("Z", 7))})
    book = ds.Book(folder)
    ds.backup(folder, boards[0], "New drone", shared)
    ds.remember(book, boards[0], {"name": "One", "number": 1}, dict(shared, COMPASS_OFS_X=50))
    ds.remember(book, boards[1], {"name": "Two", "number": 2}, shared)
    due = {d["name"]: d["calibrate"] for d in ds.Book(folder).drones.values()}
    check("the list says which drones still need calibrating", due == {"One": ["accelerometer"], "Two": ["accelerometer", "compass"]}, due)
    todo = ds.left_to_do(boards[1], book, shared, False)
    check("a copied calibration is still reported after the other drone gets a new one", any("same as One had" in t for t in todo), todo)
    todo = ds.left_to_do(boards[0], book, dict(shared, COMPASS_OFS_X=50), False)
    check("and the newly calibrated drone is no longer told to", not any("compass" in t for t in todo), todo)


def own_settings(sim):
    """A set of settings for one drone only: here the one for motors that turn the other way round."""
    name, profile = "motors-reversed-betaflight", sim.bench.profile
    check("an extra set is not part of every drone's settings",
          "FRAME_TYPE" not in profile.values({"number": 2}) and profile.values({"number": 1, "extras": [name]})["FRAME_TYPE"] == 18)
    sim.set(SERVO1_FUNCTION=36, SERVO2_FUNCTION=33, SERVO3_FUNCTION=34, SERVO4_FUNCTION=35)       # as Drone 1 was found
    sim.bench.inspect(sim.key)
    check("without the extra set, the page leaves the motor layout alone", sim.card["stage"] == "right" and not sim.card["changes"], sim.card)

    def choose(on):
        book = ds.Book(sim.bench.a.data)
        book.drones[sim.card["board"]]["extras"] = [name] if on else []
        book.save()
        sim.bench.inspect(sim.key)
    choose(True)
    offered = {c["param"] for c in sim.card["changes"]}
    check("choosing it only shows the five changes, and waits", sim.card["stage"] == "differs" and "Write" in sim.card["step"] and offered ==
          {"FRAME_TYPE", "SERVO1_FUNCTION", "SERVO2_FUNCTION", "SERVO3_FUNCTION", "SERVO4_FUNCTION"} and sim.params()["FRAME_TYPE"] != 18, sim.card)
    sim.bench.set_up(sim.key, sim.pressed())
    sim.back()
    now = sim.params()
    check("after the press they are written, the drone restarted and read back",
          [now[p] for p in sorted(offered)] == [18, 33, 34, 35, 36] and sim.card["stage"] == "right" and "restarted" in sim.card["done"], sim.card)
    check("the drawing follows the drone's new layout", sim.card["frame"]["motors"] == ds.QUADS[18] and sim.card["extras"][0]["on"], sim.card["frame"])
    choose(False)
    check("unticking it does not offer the old values back", sim.card["stage"] == "right" and not sim.card["changes"] and sim.params()["FRAME_TYPE"] == 18, sim.card)


# A drone wired as Drone 1 was found: Betaflight's motor order, every motor turning the other way. Output: [corner, clockwise?]
REVERSED = {1: ["rear right", False], 2: ["front right", True], 3: ["rear left", True], 4: ["front left", False]}


def motor_check(sim, real, see=None):
    """Does the four steps as the page does. real is how the drone is really built; see(k) can answer differently."""
    outputs = []
    for k in range(4):
        raw = {}
        sim.hands.also = lambda t, x: [raw.__setitem__(o, max(raw.get(o, 0), getattr(x, "servo%d_raw" % o))) for o in (1, 2, 3, 4)] if t == "SERVO_OUTPUT_RAW" else None
        sim.hands.command(ds.M.MAV_CMD_SET_MESSAGE_INTERVAL, ds.M.MAVLINK_MSG_ID_SERVO_OUTPUT_RAW, 50000)
        t = threading.Thread(target=sim.bench.motor_spin, args=(sim.key, sim.pressed()))
        t.start()
        while t.is_alive():
            sim.hands.listen(0.1)
        sim.hands.also = lambda t, x: None
        turned = [o for o in raw if raw[o] > min(raw.values()) + 20]
        outputs.append(turned)
        corner, cw = see(k) if see else real[turned[0]] if len(turned) == 1 else (None, None)
        sim.bench.motor_answer(sim.key, dict(sim.pressed(), corner=corner, cw=cw))
    return outputs


def motors(sim):
    """The motor check, on a drone that has the reversed layout written (own_settings), then on one that still needs it."""
    v = ds.motor_verdict
    quad_x = {"FRAME_CLASS": 1, "FRAME_TYPE": 1, "SERVO1_FUNCTION": 33, "SERVO2_FUNCTION": 34, "SERVO3_FUNCTION": 35, "SERVO4_FUNCTION": 36}
    right = [{"corner": c, "cw": cw} for c, cw in (("front right", False), ("rear right", True), ("rear left", False), ("front left", True))]
    check("verdict: a standard quad X passes", v(quad_x, right)[0])
    one = [dict(a, cw=not a["cw"]) if k == 2 else a for k, a in enumerate(right)]
    check("verdict: one motor the wrong way is named, and no settings are offered", not v(quad_x, one)[0] and "rear left motor turns the wrong way" in v(quad_x, one)[1] and not v(quad_x, one)[2], v(quad_x, one))
    check("verdict: a motor that never turned", "Motor C never turned" in v(quad_x, [right[0], right[1], None, right[3]])[1])
    check("verdict: the same corner twice is not guessed at", "same corner" in v(quad_x, [right[0], right[0], right[2], right[3]])[1])

    sim.bench.inspect(sim.key)
    check("motors: a drone that hasn't been checked is told to", "Motor check" in str(sim.card["step"]) and sim.card["motorCheck"]["letter"] == "A", sim.card)
    t = threading.Thread(target=sim.bench.motor_spin, args=(sim.key, sim.pressed()))
    began = time.time()
    t.start()
    while t.is_alive():
        if sim.card.get("spinning"):
            sim.bench.stop_motor.set()
        time.sleep(0.05)
    check("motors: Stop ends a spin early, and that step is asked for again", not sim.card["motorCheck"]["spun"] and sim.card["motorCheck"]["step"] == 1, sim.card)
    sim.bench.motor.pop(sim.key, None)
    outputs = motor_check(sim, REVERSED)
    check("motors: each press turns one motor only, in the drone's test order", outputs == [[2], [1], [3], [4]], outputs)
    check("motors: a drone built as its settings say passes", sim.card["motors"]["ok"] and sim.card["motors"]["current"] and not sim.card["step"], sim.card)
    check("motors: the drone is left disarmed", not sim.hands.armed)

    sim.set(FRAME_TYPE=1, SERVO1_FUNCTION=36, SERVO2_FUNCTION=33, SERVO3_FUNCTION=34, SERVO4_FUNCTION=35)       # as Drone 1 was found
    sim.hands.listen(2.5)                   # the drone takes a new layout within a second when disarmed
    sim.bench.inspect(sim.key)
    check("motors: after the motor settings change, the check is out of date", not sim.card["motors"]["current"] and "Motor check" in str(sim.card["step"]), sim.card)
    sim.bench.motor_spin(sim.key, sim.pressed())
    sim.bench.motor_answer(sim.key, dict(sim.pressed(), none=True))
    check("motors: after 'nothing turned', the next press is a little stronger", sim.card["motorCheck"]["power"] == 9 and sim.card["motorCheck"]["step"] == 1, sim.card)
    sim.bench.motor.pop(sim.key, None)
    outputs = motor_check(sim, REVERSED)
    offered = {c["param"] for c in sim.card["changes"]}
    check("motors: a reversed drone fails, and the settings that fix it are shown, not written", not sim.card["motors"]["ok"] and sim.card["stage"] == "differs"
          and offered == {"FRAME_TYPE", "SERVO1_FUNCTION", "SERVO2_FUNCTION", "SERVO3_FUNCTION", "SERVO4_FUNCTION"} and sim.params()["FRAME_TYPE"] == 1, (outputs, sim.card))
    sim.bench.set_up(sim.key, sim.pressed())
    sim.back()
    motor_check(sim, REVERSED)
    check("motors: once they are written, the same drone passes", sim.card["motors"]["ok"] and sim.card["motors"]["current"] and sim.card["stage"] == "right", sim.card)


sims = []
try:
    copied()
    with ThreadPoolExecutor() as pool:
        sims = list(pool.map(Sim, (5, 6, 7, 8)))
    with ThreadPoolExecutor() as pool:
        for j in [pool.submit(compass, sims[0]), pool.submit(motion_sensor, sims[1]), pool.submit(compass_not_saved, sims[2]),
                  pool.submit(failed_then_restarted, sims[3])]:
            j.result()
    own_settings(sims[2])
    motors(sims[2])
finally:
    for s in sims:
        s.p.kill()
        s.p.wait()
print("\n%s" % ("%d FAILED" % len(failed) if failed else "All passed"))
sys.exit(bool(failed))

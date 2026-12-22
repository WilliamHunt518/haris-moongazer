#!/usr/bin/env python3
"""Pretends to be an mLRS radio and a drone that someone carries out of range and back, to try the signal page (range.html).

No hardware. With HARIS and fleet.py running, add the radio link udpin:127.0.0.1:14555 on the Drones page, then:

  python tools/vehicles/fake_walk.py                          # walks 150 m out and back at 1.5 m/s; contact ends near 120 m
  python tools/vehicles/fake_walk.py --speed 8 --range 400 --out 500

The signal is made up: a simple fall with distance plus some noise. It says nothing about how far a real radio reaches.
"""
import argparse
import math
import random
import time

from pymavlink import mavutil

M = mavutil.mavlink
HOME = (50.9365, -1.3965)
DEAD = -112                 # dBm at which the pretend link ends


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--to", default="udpout:127.0.0.1:14555", help="where the adapter listens")
    ap.add_argument("--range", type=float, default=120, help="metres at which contact ends")
    ap.add_argument("--out", type=float, default=150, help="how far to walk before turning round")
    ap.add_argument("--speed", type=float, default=1.5, help="metres a second")
    ap.add_argument("--wait", type=float, default=15, help="seconds at the start, before walking")
    ap.add_argument("--radio-off", type=float, nargs=2, metavar=("AFTER", "FOR"), help="also stop the radio itself, as if its cable came out")
    a = ap.parse_args()
    random.seed(1)
    drone = mavutil.mavlink_connection(a.to, source_system=1, source_component=1)
    radio = M.MAVLink(drone, srcSystem=51, srcComponent=M.MAV_COMP_ID_TELEMETRY_RADIO)
    t0, tick = time.time(), 0
    while True:
        t = time.time() - t0
        walked = max(0.0, t - a.wait) * a.speed
        d = walked if walked < a.out else max(0.0, 2 * a.out - walked)
        level = DEAD - 28 * math.log10(max(d, 2) / a.range)
        linked = level > DEAD
        if not (a.radio_off and a.radio_off[0] < t < sum(a.radio_off)):
            if tick % 10 == 0:
                radio.heartbeat_send(M.MAV_TYPE_GENERIC, M.MAV_AUTOPILOT_INVALID, 0, 0, M.MAV_STATE_ACTIVE)
                if linked:
                    down, up = level + random.gauss(0, 1.5), level + 4 + random.gauss(0, 1.5)
                    squeeze = [max(0, min(254, round((v + 120) * 254 / 70))) for v in (down, up)]
                    radio.radio_status_send(squeeze[0], squeeze[1], 100, int(min(127, max(0, 10 - (level + 108) / 3))), 255, 0, 0)
            send(drone, tick, d, linked and random.random() > max(0, (DEAD + 8 - level) / 14))
        tick += 1
        time.sleep(max(0, t0 + tick / 10 - time.time()))


def send(drone, tick, d, through):
    """One message, numbered like all the others but sent only if it gets through."""
    m, lat = drone.mav, HOME[0] + d / 111320.0
    ms = int(tick * 100)
    k = tick % 10
    if k == 0:
        x = m.heartbeat_encode(M.MAV_TYPE_QUADROTOR, M.MAV_AUTOPILOT_ARDUPILOTMEGA, M.MAV_MODE_FLAG_CUSTOM_MODE_ENABLED, 5, M.MAV_STATE_STANDBY)
    elif k == 5:
        x = m.gps_raw_int_encode(0, 3, int(lat * 1e7), int(HOME[1] * 1e7), 20000, 80, 120, 0, 0, 14)
    elif k == 7:
        x = m.sys_status_encode(0, 0, 0, 100, 16200, -1, 91, 0, 0, 0, 0, 0, 0)
    else:
        x = m.global_position_int_encode(ms, int(lat * 1e7), int(HOME[1] * 1e7), 21000, 1000, 0, 0, 0, 0)
    packed = x.pack(m)
    m.seq = (m.seq + 1) % 256
    if through:
        drone.write(packed)


if __name__ == "__main__":
    main()

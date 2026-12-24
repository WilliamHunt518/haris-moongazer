# Real vehicles

HARIS can put real drones into a mission next to (or instead of) simulated ones. A real drone appears on the map like any other agent, takes tasks from the same allocator, and is shown with a **Real vehicle** box in its popup (link, who is in control, altitude, battery, and Hold / Return home / Resume tasks buttons).

Each real drone also has a **drone screen** (`drone.html?id=UAV-1`, opened from the popup's "Open drone screen" link): live telemetry, its camera, a north-up map of the geofence, its track and the tasks, the gateway's events for it, and buttons to follow tasks, hold, return home or fly it by hand (see [Manual control](#manual-control-teleop)). The [fleet monitor](#fleet-monitor-and-tablets) (`monitor.html`) shows all of them at once on a tablet.

HARIS doesn't talk to any drone directly. It runs a **vehicle gateway**: a small, platform-neutral protocol that each kind of drone speaks through an **adapter**.

```
 DJI drone ⇄ RC ⇄ Android app (controller-msdk5/) ─┐
 ArduPilot / PX4 (MAVLink) ⇄ mavlink_adapter.py ────┼─ HTTP+JSON ─▶ HARIS vehicle gateway ⇄ allocator, map, logs
 Crazyflie (cflib radio or CrazySim) ⇄ crazyflie_adapter.py ┤
 tools/vehicles/fake_drone.py (no hardware) ────────┘                         │
 camera (RTMP/RTSP) ─▶ MediaMTX ─▶ WebRTC ─────────────────────────────▶ View Scans (see video-feeds.md)
```

The gateway thinks in HARIS terms (positions, waypoints, hold, return home); each adapter translates those into its drone's own way of flying and reports back in the same terms. A new drone family needs a new adapter only, with no change to HARIS.

| Adapter | Where | Status |
|---|---|---|
| Fake drone | `tools/vehicles/fake_drone.py` | Working, Python standard library only. The reference adapter. |
| DJI (Mobile SDK v5) | `controller-msdk5/` | Written, not yet built or flown. See its [README](../controller-msdk5/README.md). Research and search-and-rescue use only. |
| ArduPilot copters (MAVLink) | `tools/vehicles/mavlink_adapter.py` | Tested on ArduCopter 4.7 SITL, not yet flown. Needs pymavlink. HARIS flies only in GUIDED mode, after the pilot types `go`; `--steps` makes small typed moves without HARIS. Manual control from the drone screen works too (tested in SITL). |
| PX4 copters (MAVLink) | `tools/vehicles/mavlink_adapter.py` (the same adapter) | Tested on PX4 1.16 SITL (SIH), not yet flown. Found from the heartbeat. HARIS flies only in OFFBOARD, after the pilot types `go` from HOLD or POSITION; targets are streamed at 5 Hz and paced to the scenario's `maxSpeed`. If the adapter stops, PX4's offboard-loss failsafe takes over. |

| Crazyflie (Bitcraze) | `tools/vehicles/crazyflie_adapter.py` | Tested on CrazySim (Crazyflie firmware in the loop, MuJoCo physics), not yet flown. Needs cflib and a positioning system (Lighthouse, Loco, motion capture or Flow deck). Maps the Crazyflie's metres to the map with `--origin`, `--x-bearing` and `--scale`; the person running it types `takeoff`, `go`, `hold` and `land`. |

## Who is in control

Safety is part of the protocol, not an add-on:

- **HARIS never takes off or lands a drone.** The pilot takes off, then hands control to HARIS in the adapter. The pilot lands.
- **The pilot can take over at any time** (on DJI: move the sticks or press Pause). The adapter then reports `"control": "pilot"`, the gateway stops sending commands, and the agent shows "pilot" on the map. When the pilot gives control back, HARIS sends the current mission again from where the drone is.
- **Real vehicles must be allowed by the scenario** (`realVehicles` below). Without it, registration is refused.
- **Every waypoint is checked** against the geofence and the altitude and speed limits. A mission stops at the first waypoint that fails; if none pass, the drone is told to hold. Hard caps that no scenario can raise: 120 m altitude, 15 m/s. The DJI app checks the limits again on the phone (and caps speed at 10 m/s).
- **Link loss.** No telemetry for `staleSeconds`: link "stale", no new commands. For `lostSeconds`: link "lost", the drone's task is dropped and it is marked timed out. On the drone side, if HARIS hasn't answered for `linkLossSeconds`, the adapter holds (or returns home, if `linkLossAction` is `rth`) on its own.
- **Real time only.** While a real vehicle is connected, the sim speed is forced to 1.0.
- **Not online.** The hosted demo (`HARIS_HOSTED`) refuses all vehicle endpoints. On a lab network, set `HARIS_VEHICLE_KEY` to require a key at registration.

## Scenario keys

```json
"realVehicles": {
  "geofence": { "centre": { "lat": 50.9365, "lng": -1.3965 }, "radius": 350 },
  "maxAltitude": 40, "minAltitude": 10, "cruiseAltitude": 25,
  "maxSpeed": 5, "arrivalRadius": 4,
  "staleSeconds": 3, "lostSeconds": 15,
  "linkLossSeconds": 5, "linkLossAction": "hold"
}
```

| Key | Default | Meaning |
|---|---|---|
| `geofence` | circle of 300 m round `gameCentre` | `{centre, radius}` (metres) or `{polygon: [{lat, lng}, ...]}`. |
| `maxAltitude`, `minAltitude` | 40, 10 | Metres above take-off. `maxAltitude` is capped at 120. |
| `cruiseAltitude` | 25 | Altitude of every waypoint HARIS sends. |
| `maxSpeed` | 5 | m/s, capped at 15. |
| `arrivalRadius` | 4 | Metres; a waypoint is reached inside this distance. |
| `staleSeconds`, `lostSeconds` | 3, 15 | Server side link states, see above. |
| `linkLossSeconds`, `linkLossAction` | 5, `hold` | Drone side: what the adapter does when HARIS goes quiet (`hold` or `rth`). |
| `keepOut` | none | No-fly areas inside the fence: a list of `{label, centre, radius}` or `{label, polygon}`, at most 200. HARIS treats each as outside the fence at every height, and also refuses a straight line that crosses one. |

`"realVehicles": true` uses all the defaults; `false` or `{"enabled": false}` turns real vehicles off. `scenarios/RealVehicles_Test.json` is a mission with no simulated drones, three waypoint tasks and six targets, ready for the fake drone or a real one.

## Protocol (version 1)

Plain HTTP and JSON, so any language can speak it. The adapter polls: each telemetry post returns the latest command. (A WebSocket was the first idea; polling at 4 Hz needs no new server dependency, works through any proxy, and makes reconnecting trivial.)

### Register: `POST /vehicles`

```json
{ "protocol": 1, "platform": "dji-msdk5", "model": "Mini 4 Pro", "name": "Alpha",
  "position": { "lat": 50.9365, "lng": -1.3965 },
  "key": "only if HARIS_VEHICLE_KEY is set",
  "video": { "kind": "whep", "src": "http://${host}:8889/alpha/whep" } }
```

Answer: `{ "protocol": 1, "id": "UAV-1", "token": "...", "telemetryHz": 4, "limits": { ...the realVehicles block, filled in... } }`. Errors: 403 (no `realVehicles` in the mission, wrong key, hosted mode), 400 (bad body). A `video` source becomes a camera feed for that agent in View Scans.

### Telemetry: `POST /vehicles/<id>/telemetry`

Header `X-Vehicle-Token: <token>`. About 4 times a second:

```json
{ "position": { "lat": 50.9366, "lng": -1.3963, "alt": 24.8 },
  "heading": 87.0, "battery": 0.82,
  "control": "haris", "flightState": "flying",
  "command": { "id": 7, "status": "accepted", "reason": "" },
  "message": "optional text shown in the popup" }
```

- `control`: `haris` or `pilot`.
- `positionAge`: optional, seconds since the position was measured.
- `flightState`: free text such as `landed`, `flying`, `landing`, `returning`.
- `command`: the status of the latest command: `accepted`, `done`, `rejected` or `failed` (with a `reason`).

Answer: `{ "command": {...} }`, always the latest command. 404 means HARIS has forgotten the vehicle (a new scenario was loaded): register again.

### Commands

The adapter runs a command only when its `id` is new, so repeating it in every answer is safe.

```json
{ "id": 7, "type": "mission", "taskId": "Task-2", "speed": 5, "onComplete": "hold",
  "waypoints": [ { "lat": 50.9371, "lng": -1.3958, "alt": 25 } ] }
{ "id": 8, "type": "hold" }
{ "id": 9, "type": "rth" }
```

```json
{ "id": 12, "type": "velocity", "vn": 1.5, "ve": -0.5, "vu": 0.0, "yawRate": 15, "ttl": 1.0 }
```

`mission` flies the waypoints in order, then holds. With `"asFlown": true` (a repeat of a path that was flown with the remote) it goes straight from point to point, heights included, counts a point as reached within `arrivalRadius` metres, reports `reached` (points so far) with the command status, and reports `failed` if it is broken off. `hold` stops and hovers. `rth` is the drone's own return to home (it lands there). `velocity` (manual control) flies north, east and up at the given m/s and turns at `yawRate` degrees a second, for `ttl` seconds after the adapter last saw it in an answer; then the adapter hovers. There is no take-off command.

An answer may also carry `guide`, for a flight worked from the remote: `{listen, switch: {channel, on}, handover}`. While it does, the adapter reports `remote`: the channels as the drone hears them and their age, which ones are in use, whether the throttle stick is in the middle, the mode, why the drone can't be handed over, and what became of the last hand-over asked for (`asked`, `refused`). A new `handover` number asks for one hand-over; the adapter refuses it unless it sees the switch at `on` itself. After that hand-over the adapter gives the drone back to its pilot as soon as the switch leaves `on`, without waiting for HARIS.

### Operator and admin

| Endpoint | Purpose |
|---|---|
| `GET /vehicles` | All connected vehicles, with link, control, flight state, seconds since telemetry, current command. |
| `GET /vehicles/<id>` | One vehicle for the drone screen: the above plus position, heading, battery, speed, task, camera feed, teleop state, the last 5 minutes of track (one point a second) and its last 40 events. |
| `POST /vehicles/<id>/command` | `{"type": "hold" \| "rth" \| "teleop" \| "resume"}` from the operator (popup or drone screen). `hold`, `rth` and `teleop` stick until `resume`. |
| `POST /vehicles/<id>/teleop` | `{"vn", "ve", "vu", "yawRate"}` in manual control. Returns what was applied after the limits, and a note such as "Stopped at the geofence". **409** if the drone isn't in manual control, the pilot has it, or the link isn't ok. |
| `DELETE /vehicles/<id>` | Remove the vehicle (the adapter calls this when it disconnects). |

The old `POST /register` (RabbitMQ era) now answers 410 and points here.

## Manual control (teleop)

On the drone screen, **Manual control** switches the drone to teleop: it stops following tasks and hovers until you fly it. Hold W A S D (or the arrows, or the on-screen pad) to move, Q E to turn, R F to climb or descend; a gamepad works too (left stick moves, right stick turns and climbs). Movement is relative to the drone's heading unless you untick that box. **Follow tasks** hands it back to the allocator.

It is a dead-man control at every step:

- The page sends the wanted velocity about 7 times a second only while a control is held, and a zero when you let go. Leaving the page or switching tabs counts as letting go.
- The server keeps a velocity for 0.7 s after the last update, then sends `hold`. The adapter keeps it for `ttl` (1 s) after it last saw it, then hovers. So a frozen browser, a lost network or a lost radio all stop the drone.
- The server clamps speed to `maxSpeed`, climb to 2 m/s and turning to 45°/s, and stops any motion that would leave the geofence or the altitude band within 2 s (logged as `VSAFE`). The adapter checks the same again.
- The pilot's takeover still wins: teleop is refused while `control` is `pilot`, and the drone hovers when control comes back.

Expect about a quarter to half a second of delay from key to drone on a local network.

With `mavlink_adapter.py`, manual control flies ArduPilot in GUIDED (and PX4 in OFFBOARD) with velocity targets sent 10 times a second. The drone's own mode switch still wins at once. ArduPilot also stops by itself if velocity targets stop for 3 seconds, as a last resort behind the adapter's `ttl`.

## Logs

The gateway writes to the normal mission log:

| Code | When |
|---|---|
| `VCONF` | The scenario's limits, at load. |
| `VREG`, `VBYE` | A vehicle registers or leaves. |
| `VTEL` | Telemetry, once a second per vehicle. |
| `VCMD`, `VACK` | A command is sent; the vehicle reports its status. |
| `VOPCMD` | An operator pressed Hold, Return home or Resume. |
| `VCTRL`, `VFLT`, `VLINK` | Control, flight state or link state changed. |
| `VSAFE` | A waypoint was refused (outside the geofence, too high, ...). |

## Try it without a drone

```bash
./gradlew run                                   # in server/
# load "RealVehicles_Test" from the launch page, then:
python3 tools/vehicles/fake_drone.py --count 3 --speed 6
python3 tools/vehicles/fake_drone.py --pilot-at 40 --pilot-for 15         # pilot takeover
python3 tools/vehicles/fake_drone.py --drop-link-at 30 --drop-link-for 20 # radio silence
```

Auto-allocate in the browser; the fake drones fly their tasks at real speed, hold when done, and react to the popup buttons. Add `--video 'http://${host}:8889/live1/whep'` together with `tools/feeds/push_test_stream.sh` to give one a camera.

## The Drones page

`fleet.html` shows every real drone this computer knows. Start HARIS, then its helper, which looks after the USB ports and radios:

```bash
pip install pymavlink pyserial
python tools/vehicles/fleet.py            # then open http://localhost:44101/fleet.html
```

Each card says whose move it is: **Your turn** names the one thing for you to do next, **HARIS is working** means wait, and **HARIS has done** says what it just finished.

- **Plugged in by USB.** Plug in a flight controller (props off, battery unplugged). The page recognises it, saves a backup and shows what differs from the agreed settings. Give a new drone its number and name, tick that the props are off, and press the button. **Load an earlier backup** puts old settings back, for example to return a borrowed drone.
- **Calibrate** (on a drone that has been set up, props off). *Compass:* outdoors, away from metal, turn the drone every way up while the page shows how much is covered. *Motion sensor:* put it in the six positions the page asks for and press Next in each. The drone does its own calibration; the page only guides you. Nothing is saved unless it worked. If the first, flat position was more than 2 degrees off level, the page says so: redo it on a level table, unless the flight controller really is mounted at that angle. Before you start, the Calibrate section shows which way is the front and, for a quad X, which way each motor turns. Until both are done, a drone whose calibration is missing or copied is marked **Calibrate before flying**, and HARIS won't take it. (HARIS can't stop you from flying it with the remote.) Set a new drone up first, then calibrate it: the settings don't depend on the calibration.
- **Your drones.** The ones that have been set up, and what each is doing now.
- **Radio links.** Add the port or address of each radio (`COM5`, `udpin:0.0.0.0:14550`). The helper runs one `mavlink_adapter.py` per link. When a drone that has been set up is switched on, it joins the running mission by itself, under its own name. A drone that hasn't been set up doesn't join. The mission must allow [real vehicles](#scenario-keys).

Joining is not flying. The pilot takes off, switches to Loiter, and **Hand over to HARIS** then does what typing `go` in the adapter does, with the same checks. The mode switch still takes the drone back at once.

One link carries one drone ([a sketch for several drones over mLRS](mlrs-fleet.md)). For several drones, use a radio pair each, or mesh radios that give each drone its own address on the computer; see ArduPilot's [Multi-Vehicle Flying](https://ardupilot.org/copter/docs/common-multi-vehicle-flying.html).

The page can change a drone's settings, so it only works in a browser on the computer that runs HARIS, and never in the online demo.

**Motor check** (on a drone that has been set up; props off, battery in). The page turns one motor at a time and you say which corner turned and which way. This is the only place where HARIS makes a motor turn. Each turn needs its own "The props are off" tick and its own press, runs at 6% of the motor range for 2 seconds, and ends by itself on the drone (ArduPilot's motor test); there is a Stop button, and no way to turn several at once. It only works on a USB drone that is disarmed, never over a radio link. If nothing turned, the next press uses 9%, then 12%. After the fourth motor the page says whether order and directions match the drone's settings. The result starts with "Passed" or "Not passed", says whether anything needs rewiring, and ends with what to do. If what you saw fits a set under "Settings for this drone only", the page ticks that set and shows the changes. If it fits what the drone had before such a set was written, the page takes the set off and shows the old values going back. Either way nothing is written without Write. Reading every motor the wrong way round looks the same as a drone that needs the reversed set, so the page asks you to check one motor with a bit of tape on it first. If single motors turn the wrong way it names them, since only the speed controller or the wiring can fix that. A passed check counts until the motor settings change. 
**Remote check** (props off, battery in, remote on). The page asks for one stick or switch at a time, waits until the stick has stopped moving, and reads what the drone receives then. A stick that reads the wrong way round is asked for a second time before the page says so, and its advice is to check the remote first (the throttle is never reversed on the drone). It checks: each stick on the channel and in the direction the drone expects, the flight mode switch reaching Loiter, any arming switch in its disarmed position, and the drone noticing within seconds that the remote was switched off. It only listens. It never asks you to arm, to move the arming switch, or for the stick position that arms a drone. What doesn't fit is listed with what to change. A passed check counts until the stick mapping, mode switch or lost-remote settings change.

**What HARIS is doing.** While HARIS talks to a drone on the cable, its card says which step it is on ("Reading its settings: 600 of 1286"). At the foot of the page, "Details: what HARIS is doing, line by line" shows the helper's own record: ports opened, what the drone answered, each setting written and read back, backups saved, and what each radio link's adapter says. Positions and the server's key are left out of it. The same lines are printed in the helper's window.

**A radio port that isn't there.** For every radio link on a serial port, the helper checks every two seconds whether the port still exists, without anyone pressing anything. On Windows a Bluetooth serial port vanishes when the laptop's Bluetooth is switched off, so the page then says at the top "Your laptop's Bluetooth is off", with a button that opens Windows' Bluetooth settings; the link connects by itself once the port is back. The helper remembers whether each port was a Bluetooth or a USB one when it last saw it (`port-kinds.json`), and asks Windows whether its Bluetooth radio is on. A USB radio that is unplugged is only called unplugged, with no talk of Bluetooth, and it raises no alarm at the top while another link has a drone. "Connect the remote by Bluetooth" lists Bluetooth serial ports that aren't links yet. Pairing itself stays in Windows.

**A drone's own screen.** "Open its map and live data" on a drone's card opens HARIS's drone screen when the drone is in a mission. Otherwise it opens `watch.html`, which only listens: height, mode, battery, GPS, heading and the drone's track in metres from where it was first seen. That needs no mission and no hand-over, and sends the drone nothing.

**Test flights.** The same screen (`watch.html`, thinking in `tools/vehicles/test_flight.py`) follows a flight flown with the remote:

Tick "Say the important changes out loud" on the test flight page or in the Mission page's Drones section, and the page speaks them with the browser's own voice (a British English one that lives on the computer, if there is one), so the pilot can keep their eyes on the drone. Every line is the drone's name and a fact, such as "Drone 1, HARIS flying", and is said when the fact changes. In order of importance: the link going quiet and coming back; the battery (landing itself on a low battery, under a minute left, and every ten percent with the time left until the drone lands by itself); who is flying it ("HARIS flying", "you have control", and "hand-over not taken" with the reason); why HARIS stopped short; armed, disarmed and a change of flight mode made by the pilot; and on the ground what the drone is waiting for ("GPS configuring" with the satellite count, once a minute; "not ready" with its own reason), then "ready to arm". The link and the last-minute battery lines are said at once, ahead of anything still waiting to be said. The time left comes from how fast the charge has fallen in this flight and the share of the pack at which the drone's low-battery setting acts, and is only said after a minute of flying and four percent used. With both pages open only the Mission page speaks. The choice is kept in the browser, though a browser may stay silent until the page has been clicked once. A dial on the remote can set the volume: press "Find the volume dial" under the tick box, with a drone and the remote switched on, and turn the dial slowly from end to end (a switch, which jumps between positions, is not taken for it). The page reads the remote's channels as the drone hears them, which the Drones page helper asks the drone for twice a second; nothing is set on the drone. The dial's channel and the last volume are kept in the browser, so a link that drops or a channel that goes missing leaves the volume where it was, and the link and battery warnings are never quieter than half volume. If turning the dial moves nothing, it has no channel on the remote yet. The wording and the voice are in `server/web/app/voice.js`; the path section of the Mission page says its own steps through the same file. The test flight page also keeps the laptop's screen on while it is open and in view (the browser's screen wake lock, which works on `localhost` and https), and says so if the browser refuses. None of it needs the internet or sends the drone anything.

- *Before*, while the drone is disarmed: a list filled in from what the drone reports (ready-to-fly list, link, GPS, battery, the drone's own pre-arm complaints in its words, mode), two boxes that only the pilot can tick, and a line for what the flight is for. It says "Not yet" with the first thing to wait for. It never arms and can't stop anyone arming.
- *During*, once armed: height, tilt, drift from where it was armed, time, battery, and one plain line such as "Holding height. Rocking gently side to side." Rocking means several changes of direction within five seconds; one lean and back is called leaning, and a steady climb is called climbing. The radio link brings tilt about four times a second, so fast shaking can't be seen live and the line says "the log will tell" when too little arrives to judge.
- *Afterwards*: each armed spell is kept in `local-data/drones/flights/<board>/`, with its goal, a row a second and a summary, and listed under "Flights so far". Distances only, no positions.

For this the adapter asks the drone for its attitude four times a second, the way it already asks for position, and keeps the drone's "PreArm:" messages for 45 seconds. The limits in `test_flight.py` (what counts as steady, gentle, a lot) are first guesses for a 3 inch quad and want adjusting from real flights. The screen also shows the position now, as numbers, under the track. That stays on the screen: it is not kept with the flight or in the details lines.

**After a flight** (on the drone's card, plugged in by USB): "Read the newest flight log" fetches the drone's own log (`tools/vehicles/flight_log.py`, into `local-data/drones/logs/<board>/`), measures the part where it was in the air, and shows it beside the flight before: time in the air, the longest level stretch, shaking in roll and pitch (how far the turn rates were from what was asked), throttle while flying, vibration, lowest voltage and the errors the drone logged, then one next step. It changes nothing on the drone, which only gives logs out while disarmed. Plugging in can start a new, empty log, so the newest of the last four that has a flight in it is used. The limits for "low" and "high" shaking are first guesses; vibration follows ArduPilot's guidance (under 30 fine, over 60 a problem). `python tools/vehicles/flight_log.py file.bin` says the same about a log file you already have. While the log comes off the drone the card shows a bar with the size, how much has arrived, the speed and the time left, and a Stop button. What has arrived is kept beside the log as `<name>.<size>.part`, so a read that was stopped or interrupted carries on from there, and if the drone goes quiet HARIS asks again by itself up to three times. With fast logging on for tuning (`LOG_BITMASK` bit 0) a log grows by roughly 14 MB a minute of flying. Anything that can post to `/fleet/action` can start the same read (`{"type": "readLog", "key": ..., "board": ...}` with the `X-HARIS-Fleet: 1` header), and the page then shows its progress too.

**A camera, when a drone has one.** On the test flight screen, "This drone's camera" takes an address a browser can play (WebRTC/WHEP, MJPEG, or a video file). It is kept with the drone in `local-data/drones`, and the Camera panel appears only when an address is set. HARIS doesn't carry the video. A camera needs its own video link to the laptop, such as WiFi from the drone's onboard computer through MediaMTX (see `docs/video-feeds.md`): the mLRS radio is far too slow for pictures. The drones we have carry no camera.

**Ready to fly.** Each card lists what must be done before HARIS may fly that drone: settings match, motor check, remote check, calibration. The list as it stood when the drone was last plugged in is kept with the drone, and **Hand over to HARIS** is refused, with the reason, while a line is open. A drone that was set up before this list existed must be plugged in once. Someone who has done the motor or remote check another way can tick "I have checked this myself" and count it as checked by hand; the list then says so. None of this stops anyone flying a drone with the remote.

**Starting values for tuning** (on a drone's card, once it is set up). A new drone flies on ArduCopter's general-purpose values. Choose the propeller size and the number of battery cells, and say whether it shook in a hover; the card then lists the 18 settings that would change, and waits for the usual tick and Write. The values are the ones ArduPilot's manual gives for a first tuning flight ([setting up for tuning](https://ardupilot.org/copter/docs/setting-up-for-tuning.html), [initial tuning flight](https://ardupilot.org/copter/docs/initial-tuning-flight.html)): the gyro filter and thrust curve by prop size, the rate filters at half the gyro filter, the battery range at 4.2 V and 3.3 V a cell, motor-noise and fast logging on, and the roll and pitch gains halved once for each time it still shakes. The manual's table starts at 5 inch props, so smaller ones use that row. They are a place to start, not a tune. The choice is kept with the drone (`tune` in `local-data/drones/drones.json`), and from then on "Settings match the agreed set" counts these settings too, so one changed by another program shows up. "Take them off" puts back what the drone had before, again as changes to approve. If the values were already on the drone when you chose them, written by another tool, what it had before is taken from the newest of its own backups that differs, and the card names that backup. Comparing a drone with an earlier backup warns when loading it would change tuning settings. The code is `tools/vehicles/starting_values.py`.

**Battery** (same place). Type the pack's capacity and choose its cells; the card lists six settings and waits for Write: the capacity, 35% of it left counting as low, 3.6 V a cell as low and 3.5 V as critical (measured with the sag under load taken out), and no arming under 4.0 V a cell. 1000 mAh and 4 cells give the values agreed for Drone 1. Packs differ, so this is kept per drone (`battery` in `drones.json`) and no other drone gets it. Code: `tools/vehicles/battery_values.py`. A third box takes the charge left that counts as low, for packs where 35% is more than is needed. After "Show what these would change", the answer appears under the button: either the number of settings that would change, or that they are already on the drone and there is nothing to write. A fourth box takes the charge left that counts as critical.

**When the drone no longer has what was chosen.** A choice in one of these sections is listed for writing only from the press of "Show what these would change" until the drone has it. If the drone is later found with other values (another tool changed the pack size, or a tune in the air changed the gains), the card does not list the old choice as a change. The section shows both side by side and asks: "The drone is right: keep what it has" or "My earlier choice is right: show the changes". The helper keeps its details lines in `helper-log/` in the data folder, one file a day, with one line for every Write press giving each old and new value.

**Noise filter** (same place). The motors shake the gyro at a pitch that rises with the throttle, and ArduPilot can filter that out with a notch that follows the throttle ([throttle-based notch](https://ardupilot.org/copter/docs/common-throttle-based-notch.html)). The starting values switch on the recording it needs; "Read the newest flight log" then finds the strongest pitch above 50 Hz in the gyro's roll and pitch readings during the hover (the "Motor noise" row), and "Noise filter" offers the filter aimed at it: that frequency, half of it as the width, and the throttle it was measured at. About 15 seconds at a steady throttle is enough. The drone hides most of the filter's settings until the filter is on, so it takes two presses of Write with a restart between. It also switches the log to the gyro after filtering, so the next flight's report says how much is left ("The noise filter took the motor noise at 283 Hz from 5.4 down to 0.1"). Code: `noise_filter.py`, and `noise()` in `flight_log.py`.

**Tune in the air** (same place) sets up ArduPilot's [QuikTune](https://github.com/ArduPilot/ardupilot/blob/master/libraries/AP_Scripting/applets/VTOL-quicktune.md), which finds the drone's own gains while it hovers in Loiter. The pilot starts it with a spare switch on the remote: middle starts, high saves, low puts every gain back. HARIS never starts it and takes no part in the flight. The section stays locked, on the page and in `fleet.py`, until flight logs have shown a good hover (level for 20 seconds, no heavy shaking, no errors) and, with the noise filter on, a Loiter hold of 20 seconds within 1.5 m. Then:

1. *How it fits on a battery.* In the simulator the whole tune took 68 seconds from ArduCopter's usual gains and 193 seconds from a quarter of them (roll alone 93). So on short packs do one part a flight, roll, then pitch, then yaw, and put the switch high before landing: that keeps what is finished, and the next flight with the same part carries on. The card says how many batteries to expect for a pack of 60 to 300 seconds. Under about 50 seconds in the air nothing gets finished, and it says what fits instead.
2. *The script.* QuikTune is a script that runs on the flight controller, and it is ArduPilot's, under the GPLv3. HARIS downloads the one that belongs to the drone's firmware from ArduPilot's repository (into `local-data/drones/scripts/`, never into this repository), copies it to the drone's memory card over the USB cable, and reads it back to make sure.
3. *The switch and what to tune.* The settings (scripts on, the switch channel, which part) are shown and written like any others. The drone shows the script's own settings only once the script runs, so this too takes two presses.
4. *In the air*, the card lists what the pilot does.

A tune changes the gains on purpose, so afterwards "Starting values for tuning" would see a mismatch. "Keep what the drone has now" there makes the drone's present values the agreed ones, and writes nothing. Code: `quicktune.py`.

The four sets above share one mechanism (`own_sets.py`): each is worked out for one drone, kept in its record, added to what is agreed for that drone, and can be taken off again with the old values shown first.

The flight report knows which tuning settings the drone flew with, from the log itself. If they have been changed since, it says so and its next step becomes "fly again", since its advice was about the old settings.

**Settings for one drone only.** `drone_profile.json` can hold extra sets beside the settings every drone gets (`"extras"`). On a drone's card, under "Settings for this drone only", tick the set that fits it. Ticking writes nothing: the card shows what would change and waits for Write, as for any other setting. The choice is kept with the drone in `local-data/drones`, so no other drone gets it. The set included is for a quad whose motors turn the opposite way to ArduPilot's quad X and are wired in Betaflight's order (`FRAME_TYPE` 18, outputs 1 to 4 driving motors 1 to 4). Run the motor check, props off, before and after. Neither of our drones is known to need it: Drone 1 is a standard quad X whose outputs are mapped 36/33/34/35, and the set was written to it once on a misread direction.

**Taking a set off.** HARIS keeps what a set changed on a drone. Untick the set, or press "Put back what this set changed": the card shows the old values, and Write puts them back and reads them back. Until then the card says that the drone still has the set's settings, "Settings match" stays open on the ready-to-fly list, and HARIS won't take the drone over. The motor check is out of date afterwards. If HARIS has no record of the old values (it didn't write the set), nothing is offered: load a backup.

**Restarts.** After writing settings or a calibration, the page restarts the flight controller itself (only when it is disarmed), waits for it to come back, on another port if Windows moves it, and reads it again. It asks you to unplug and replug only if the drone refuses the restart.

**When a radio link has no drone,** the link's card lists what to check. With an mLRS module it can tell "the module is on but connected to no receiver" (is the battery in? is the remote holding the receiver?) from "connected, but no drone data".

**Starting it on Windows.** Double-click `tools\vehicles\start-drones.bat`: HARIS and the helper each get a window of their own and keep running until you close it.

**Session files.** While the helper runs, each drone on a radio link gets one line a second in `local-data/drones/sessions/<start time>/<drone>.csv`: time, position, height, mode, armed, who is in control, battery, satellites and radio strength. They are written as they happen, so a closed window loses nothing. They hold where you flew, so they stay out of the repository like the rest of `local-data`.

### A guide for your type of drone

`server/web/guides/guides.json` lists photo guides. Add an entry and put its photo beside it, and a "Type of drone" list appears in the Calibrate section; the choice is remembered per drone.

```json
{"guides": [{"id": "my-quad", "name": "My 5-inch quad",
             "notes": ["The battery lead plugs in at the back."],
             "photos": [{"file": "my-quad.jpg", "alt": "The drone from above, front at the top", "caption": "From above."}]}]}
```

Strip a phone photo's metadata before adding it: it can hold where the photo was taken. The drawing of the motors comes from the drone's own `FRAME_TYPE` (X, and the two Betaflight-numbered X layouts, 12 and 18), not from the guide.

Backups from elsewhere (Mission Planner or QGroundControl `.param` files) can be loaded too: copy them into `local-data/drones/backups`. For SITL, use `--bench tcp:127.0.0.1:5760` in place of a USB cable.

## A mission from where you are

For flying somewhere new, with no scenario file: "I'm here, I want to connect my drones and build a mission now". Setting up a mission needs internet on site, for example a phone hotspot with data: the Mission map loads Google's map code, and the building and tree guesses ask public servers. With no connection the Mission tab stays blank, though the Monitor tab and each drone's own screen still draw their own map. On the launch page, press **Open deployment mode** (only shown on the computer that runs HARIS). Deployment mode is a way of working, not a scenario: its own window, `deploy.html`, with four tabs. **Mission** is the map with one more panel on the right, **Mission from here**. **Drones**, **Monitor** and **Signal** are the Drones page, the fleet monitor and the signal page, so nothing else needs to be open. A strip under the tabs lists every drone in the mission and marks each one **REAL** or **SIMULATED**. Once the fence is in force, **+ Add a simulated drone** puts one beside the hub for rehearsing, alone or next to real drones; it flies at the mission's speed and height. **Between drones** (3 m unless changed) gives each drone, real or simulated, its own flying height: the first to join flies at the flying height, the next that much higher, and so on, never above the greatest height. When more drones join than heights fit, heights are shared again from the lowest, and the panel says how many fit. A drone keeps its height for as long as it is in the mission, and the panel and the strip show it ("flies at 12 m"). After the hand-over the MAVLink adapter takes a drone straight up or down to its height before it moves off. Use 2 m or more, because two drones' barometers can disagree by a metre or more; 0 puts every drone at the flying height. No-fly areas apply at every height, and the tree guess should be judged against the flying height, which is the lowest drone's. Height layers reduce the chance of two drones meeting where paths cross; they do not replace the pilots watching. **Saying what HARIS flies** (card 4 in the panel). There are two ways, and neither needs Run Auto Allocation for one drone.

- *A plotted path.* Press **Plot a path on the map**, click its corners in order, press **Done**. HARIS refuses it there and then if part of it is outside the fence or in a no-fly area. The card then gives the check before take-off: inside the fence, the flying height against the height limit, and for each drone the round trip in metres and in time at 1 m/s with the landing, against one full pack (and against what is left in the pack that is in it). After take-off and the hand-over, **Fly it with Drone 1** sends the drone from where it is, up or down to its flying height, round the corners and back to above where it started, where it holds for the pilot to land. A red **Stop and hold here** is at the top of the panel while it flies.
- *A task* drawn with Task Edit (a point, a patrol, an area). Each task is listed with **Give Task-1 to Drone 1**. A drone the pilot is flying, or one still on the ground, keeps the task. Being given a task never makes a drone move: after the hand-over it holds still until **Fly Task-1 with Drone 1** is pressed. The same holds after every hand-over, also when the pilot took the drone back in the middle of a task. **Run Auto Allocation** and dragging a drone onto a task, each followed by **Confirm Allocation**, also give a task to a drone its pilot still has, in the air or on the ground, with the same result; a drone that is lost or down on low battery is passed over. Confirm Allocation counts as saying go only for a drone HARIS is already holding whose task it changes: a drone that waits with an earlier task goes on waiting.

Every patrol, in any scenario, shows a disc beside its start point with the number of full laps flown, green from the first. A drone adds one each time it comes back to the start having passed every corner since it joined or since its last lap, so a drone that joins partway does not add one at its first pass, and with several drones each one's laps count. A patrol goes round until it is stopped: the red **Stop** holds the drone, **Carry on** resumes, **Take it off** frees the task. Run Auto Allocation only gives tasks to drones HARIS is already flying, which is why a patrol allocated before take-off got no drone.

**GPS.** HARIS flies by GPS alone. When the GPS loses its fix or its position jumps for a second, HARIS stops the drone, says on the page and aloud to take over, and does not carry on by itself afterwards. Move the mode switch to the middle (altitude hold), which needs no GPS, and fly it by eye: it can drift. Left alone, the drone lands itself after about 10 s, and it can move sideways while it does.

**Battery.** Under **Battery packs** in the Drones card, say for each drone how long it flies on a full pack before it lands itself, and the charge at which it does that (35 % unless changed). The flight time is a judgement from a hover or a past flight, not something HARIS measures, and it is kept on this computer by the drone's name. HARIS counts the time in the air from take-off, across flights, until **Fresh pack fitted** is pressed (or the reported charge jumps up on the ground). If the drone reports a charge, the time left is the smaller of the two guesses. For a drone with a task, HARIS estimates the seconds to fly its route at the mission's speed, get back to where it took off and come down, and adds a quarter. The panel says, before the hand-over, whether that fits: "Task-1 needs about 85 s there and back, and Drone 1 has about 60 s of flying left. It won't fit". When HARIS has control, a new task that doesn't fit is not sent: the drone holds, the task is freed for another drone, and the panel says why. A task already being flown is not called back. When the drone announces a low or critical battery (ArduPilot: "Battery 1 is low"), the adapter reports it, and HARIS shows "Low battery: HARIS has let go", frees its tasks and sends it nothing more, whatever mode the drone's own failsafe puts it in. Once that has happened the adapter refuses a hand-over of that drone, and says why, through landings and re-arming, until the drone has been switched off and on (the adapter sees its clock start again) and no longer reports the same charge; HARIS takes the drone again when the adapter stops reporting it on the ground, or on **Fresh pack fitted**. ArduPilot counts the charge used from zero after every start, so the same tired pack put back in reads as full: its own voltage check before arming is what catches that, and the time flown on the pack is only reset by a jump of 30 points in the charge or by the button. A task handed to a drone while it is down on low battery is not kept, and nothing allocated before the pack change is started by the next hand-over: the tasks are shared out again by the operator. After a pack change (the drone comes back from a low battery, its charge jumps on the ground, or **Fresh pack fitted** is pressed) the drone has no task, and the tasks that were on the map during its flight and that no drone has are set aside: Run Auto Allocation leaves them out until the operator presses **Put them back** in the panel, drags one onto a drone, or deletes them. A task drawn while every drone is busy gets no drone; once a drone is holding with nothing to do, the panel names the task and says to press Run Auto Allocation and Confirm Allocation, and HARIS does not start it by itself. Before that point, within ten points of the landing charge or with under 20 s left by the clock, the panel and the strip say "Bring it back now". Without a flight time for a drone HARIS only shows the reported charge and checks nothing. Simulated drones are not covered. The estimate knows nothing of wind, an ageing pack or a hover while waiting, so treat it as a first check and keep to the drone's own failsafe. **When a drone's link drops and comes back.** The drone stays the vehicle it was, with its flying height, whether its adapter restarted or the radio went quiet. A drone silent for 15 s is marked lost and its task is freed for another drone. Coming back never gives the drone to HARIS by itself: the adapter reports the pilot as flying it, with "Came back in GUIDED: switch out of it, then hand over again", and HARIS sends nothing but "hold" until the pilot has switched out of the HARIS mode and handed over afresh. A task freed while it was lost needs allocating again. **A hand-over just before an allocation.** HARIS hears of a hand-over with the drone's next report. If that arrives within 5 s after an allocation was confirmed, and the drone has no task while a task has no drone, HARIS runs the allocation once more, so the task is not left waiting. The panel shows "Waiting for the hand-over" in between. A simulated drone is held to the same rules as a real one: when the straight line to its next waypoint leaves the fence or crosses a no-fly area it holds where it is, and the strip says its way is blocked, so a rehearsal shows what the real flight would do. If a mission is already running, the button and the launch page's **Resume** carry on with it. The panel always shows one next step under **Your turn**, apart from what HARIS is doing or waiting for.

1. **Where I am, and the hub.** Use the position of a drone that is switched on (its GPS is read from the radio link before it joins), click the map, type `latitude, longitude`, or use the computer's own location, which can be a long way off. That places the hub. The hub can be moved at any time. It only marks your base: a drone that returns home goes back to where it took off.
2. **Fence, heights and no-fly areas.** An orange circle appears round the hub. Drag it, resize it, or draw the fence as a shape. Choose the flying height. Add a red no-fly circle or shape over each tree, building or wire that is taller than the flying height, and name it. Then press **Use this fence**. Nothing is in force before that, and no real drone can join before that: the form suggests a 25 m radius, 20 m greatest height and 2 m/s, but there is no default flying height and the server has no defaults at all.
3. **Drones.** A drone that has been set up on the [Drones page](#the-drones-page) joins by itself when it is switched on and `fleet.py` is running. One that can't join is listed with the reason. Take off with the remote, then press **Hand over to HARIS** next to the drone. The fake drone and other adapters join in the same way.
4. **Tasks.** Draw tasks with the map tools as in any sandbox, then **Run Auto Allocation** and **Confirm Allocation**. A task outside the fence, in a no-fly area, or whose line crosses one is refused, and the panel says why.

**Guess buildings and trees** makes a first guess at the no-fly areas, from two public sources:

| Source | What it gives | How it is asked | Licence |
|---|---|---|---|
| OpenStreetMap (Overpass servers) | Buildings, mapped trees, woods, hedges, power lines. Outlines are widened by 2 to 3 m; a line becomes a strip 5 m either side (8 m for a power line). | By the HARIS server, for whole squares of a grid of about 1 km, so the request doesn't give the exact spot. If both public servers fail, the page says what each answered. | ODbL |
| Canopy height map by Meta and the World Resources Institute | Tree heights at about 1 m, as a model's estimate from satellite photographs of about 2009 to 2020. Every patch 5 m below the flying height or taller (3 m or taller if none is chosen) becomes a circle or an outline, with its height in the name. A wood is cut into 15 m squares, so a ring of trees doesn't close off the field inside it. | By the HARIS server (`server.vehicles.CanopyHeights`), which reads whole rows of a 78 km file: the storage server sees a band of latitude a few hundred metres deep and nothing of the longitude. | CC BY 4.0 |

Both look at most 500 m from the middle of the fence; with a larger fence the page says so. Each guess is listed with its source and is not in force until **Use this fence** is pressed. A guess can be removed but not reshaped; draw your own area for what is missing. **It is only a guess.** The height map is years old, can be several metres out, and can miss a tree altogether; neither source knows about wires, masts, washing lines or a building put up last year. Look round you before you fly.

What stays the same: HARIS never arms or takes off, the pilot's remote always wins, and every limit above is checked by the server and again by the adapter. What is new:

- The fence, the heights and the no-fly areas can't be changed while any drone is in the air, and a new mission can't be started then either.
- Changing them on the ground makes every drone leave and join again, because an adapter is given its limits when it registers.
- HARIS doesn't plan a way round a no-fly area. If the straight line to a task crosses one, the drone holds and says "Mission cut short". Place tasks so that the lines are clear, or fly that leg by remote.
- No-fly areas apply at every height. They are HARIS's own check: the drone's flight controller doesn't know them, so the pilot still watches.
- The drone's own fence and return height (set on the Drones page) still apply. Keep the fence here inside the drone's own.

The mission is saved after every change to `local-data/missions/last.json`, on this computer only. `local-data` is ignored by git, because the file holds where you are. After a restart the panel offers **Carry on with the last mission**; saved tasks that no longer fit the fence are left out.

Tested with the fake drone and ArduCopter 4.7 SITL (join, hand over from the panel, fly to a task, fence locked in the air). The tree heights were read for real (Southampton Common, where they match the photograph); the OpenStreetMap part was tested on a made-up answer only. Not yet tried outdoors. It needs the Google map, so it needs an internet connection for now.

### Weather

The **Weather** card at the top of the Mission panel, and one line in the strip that shows on every tab. It appears once the hub is placed. **It only warns:** it never refuses a hand-over, stops a task or moves a drone, and nothing that flies a drone waits for it.

| What | Source | Limits of it |
|---|---|---|
| Gusts, wind and rain, hour by hour | [Open-Meteo](https://open-meteo.com/en/docs/ukmo-api), the Met Office 2 km model in the UK (elsewhere, its best model for the place). No key, for non-commercial use. CC BY 4.0; Met Office data CC BY-SA 4.0 | A forecast for the area at 10 m above open ground, from a model run several hours old. Fetched every 15 minutes |
| Rain radar for the last 2 hours | [RainViewer](https://www.rainviewer.com/api/weather-maps-api.html). No key, for personal and educational use | A picture every 10 minutes, about 400 m to a pixel. No forecast. Fine drizzle can be missed, and some echoes never reach the ground |

- **Gust limits**, set in the card and kept in `local-data/weather/limits.json`: fine up to 15 mph, marginal up to 20, a warning above. These are a rule of thumb for a small drone, not its maker's figures.
- **Rain** in the forecast is marginal from 0.1 mm in the hour and a warning from 0.5 mm. On the radar, rain within 2 km is a warning; within 10 km, or closing in and due within 45 minutes, it is marginal (a warning at 15 minutes or less). The arrival time only assumes that the nearest edge keeps coming at the speed of the last half hour.
- **The card is green only when everything is known and within the limits:** a forecast for this hour fetched in the last 2 hours, and a radar picture from the last 30 minutes of a place the radar reaches. Otherwise it is grey and says what is missing, why, and how old the last data is. A warning from the half that still works is kept.
- **Aloud**, when the readouts are on: "Weather, gusts 24 miles an hour, above your limit", once for each new warning, and "Weather, no longer up to date" when the data stops.
- **Show the rain on the big map** zooms the map out and lays the radar over it; press it again to go back to the mission.
- **What is sent:** the HARIS server asks Open-Meteo for a position rounded to 0.1 degree (about 10 km) and RainViewer for map tiles about 200 km across, never the exact spot.
- **On a phone's hotspot** many people can share one internet address, so Open-Meteo may answer that it has had too many requests. The card then says "No wind forecast" and HARIS tries again after 15 minutes.

To rehearse bad weather, run `python tools/vehicles/fake_weather.py gusty` (or `shower`, `rain`, `building`, `nowind`, `noradar`) and start HARIS with `JAVA_OPTS=-Dharis.weather=http://localhost:8099`. The page then says **PRETEND WEATHER**. The code is `server.vehicles.Weather`, `server.vehicles.RainRadar` and `app/weather.js`.

### Repeat a path you have flown

Card 4 of the Mission panel. You fly a path with the remote; HARIS then flies the same path, once. It suits a first flight under HARIS, because HARIS only goes where the drone has just been.

1. Set the hub and the fence as above (greatest height above the path, speed limit 1 m/s or more). Draw no tasks.
2. Take off and hold in Loiter where the path should start. Press **Record what I fly**. It can also be pressed on the ground: recording starts once the drone reads half a metre or more. The card shows the height and the metres recorded so far; when nothing is kept it says why until the next recording.
3. Fly the path slowly, well clear of everything. For a loop, finish where you began. Hold still and press **Stop recording**. The climb and the landing are left out if they were recorded. The blue line on the map is what HARIS will fly; S is the start.
4. Bring the drone to the start if it isn't there, hold in Loiter, throttle stick in the middle, and press **Hand over to HARIS**. It holds still.
5. Press **Fly this path**. It goes to the height the path starts at, flies the line at 1 m/s unless changed, then holds where the path ends. The card says how far that is from the start, and why, if it doesn't start or is stopped; each of these also goes in the log (`VPATH`). Take over with the mode switch and land.

What HARIS checks. The drone must be within 3 m of the start, seen from above, so the way there is yours. HARIS only corrects the height: straight up first if the start is higher, across and then down if it is lower. The path must be inside the fence and the height limits and clear of no-fly areas, all the way. A stretch where the link dropped and the drone moved more than 3 m is never filled in with a guess: the path is refused. If the drone's flight time is set under Battery packs, the path and the landing must fit in what is left. While it flies, HARIS stops and holds if the drone gets more than 4 m from the path, or if it can't get to the next point (15 s over the time that should take). A point counts as reached within 1 m (0.7 m in height), or once the drone has gone past it at 1.5 m or less.

A repeat that is broken off, by you, by **Stop and hold here**, by a lost link or by HARIS going quiet, is never taken up again by itself. It starts again from the start, when you press the button.

The path is flown at the heights it was recorded at, not at the mission's flying height, even where that is below the 2 m that HARIS would choose itself. Anything lower than 1 m is flown at 1 m. A low path (under 2 m) or a very short one (under 5 m) is flown with a warning on the page; height layers don't apply to it. Heights count from the take-off spot and GPS wanders by a metre or more, so repeat a path on the same flight if you can: every arming sets a new height zero, and switching the drone on gives it a new GPS fix, which can move the whole path a few metres. The page warns about a path from an earlier flight, or one more than 15 minutes old.

**From the remote.** The same without touching the laptop in the air, worked from a three-position switch on the remote (SD) with HARIS talking you through it. ArduPilot only. Turn on the spoken readouts in the Drones card first.

| SD | |
|---|---|
| Away from you | Records what you fly. With a task such as a patrol there is nothing to record, and it says so |
| Middle | You fly. Ends a recording and keeps it, and takes the drone back from HARIS, in Loiter |
| Towards you | HARIS flies the path just recorded, or does the task the drone was given: a recorded path, a plotted path, or a patrol, area or point |

Once for each remote, press **Find the switch** with the drone on its battery and its motors off, and move SD from the middle to away, towards you and back when told. Then the page names each position as HARIS reads it, and you confirm all three; nothing is kept before that. If SD didn't start in the middle, HARIS notices and begins again. HARIS refuses a channel that already does something on the drone (arming, flight mode, a stick) and channel 7, which is kept for the in-air tune. The answer is kept in `local-data/missions/switches.json`.

For each flight, on the ground: give the drone its task if it is to have one, put SD in the middle, press **Start**, take off and hold in Loiter. HARIS says "ready". Record and fly as often as you like in one flight. For "fly", HARIS says what is missing (which way the start is from the drone's nose, throttle stick in the middle, switch to Loiter) and takes the drone once it is still, and for a recorded path within 3 m of the start. A plotted path and a task start from wherever the drone is; after 45 s it gives up. It ends when the drone is disarmed.

- Moving SD out of "fly" gives the drone back at once. The adapter does that by itself, also when HARIS has stopped answering. If the throttle stick isn't in the middle it holds the drone still first and says so, because the drone would drop.
- The flight mode switch (SG) always wins, as before. It is also the only way back after a lost laptop link, when the drone brakes by itself.
- When nothing has come from the drone for a few seconds, HARIS says the link has gone quiet, and says so when it is back. The drone may fly on for a few seconds: it stops by itself only after about 5 seconds without the laptop. A low-battery landing is announced as one, and nothing more is offered on that pack. While recording, HARIS warns as soon as the drone is where it may not fly.
- If the drone itself breaks off a task or a path, HARIS says why, holds it and doesn't send it on. When the reason is the GPS, take over with SG in its middle position: Loiter, which SD's middle means, needs a GPS.
- "Record" and "fly" count only from the middle, and the middle only once it has been seen for about half a second (the drone's reports arrive four times a second). A switch left over at take-off, knocked right across, or flicked faster than that starts nothing. After a take-over, a refused hand-over or a path that was stopped, nothing starts again until SD has been in the middle.

**On the map.** S marks where a path starts and E where it ends, if that is somewhere else: the drone holds at E, not at the hub. (A plotted path ends where the drone set out, so it gets no E.) The part HARIS has flown turns green as it goes. When the whole path has been flown the line is green, a tick marks the end, and the card says **Finished**. A path that was broken off stays green as far as the drone got.

**Paths as tasks.** **Add a path to record** puts a task where the path should start; recording from the remote fills it in and moves its marker to where the path really starts. A path recorded from the remote without one becomes a task by itself, and **Make the blue path a task** does it for one from before. Give it to a drone like any other task: the drone holds until you start the path, by SD or by **Fly this path**. Run Auto Allocation leaves paths alone. A task stays when its path has been flown, so that it can be flown again.

**From the drone's own log.** The recording depends on the radio link. When that drops, read the flight's log on the Drones page, then run `python tools/vehicles/flown_path.py`: it takes the longest flight above 0.5 m out of the newest log and lists it on the page. `--from 40 --to 95` keeps only that part, in seconds.

Paths are saved in `local-data/missions/paths` on this computer only, because they hold where you are. **Delete this path** moves the file to `paths/deleted`.

Tested with ArduCopter 4.7.1 SITL and the MAVLink adapter only; not yet with a real drone.

## Fleet monitor and tablets

`monitor.html` shows every drone in the mission on one screen, made for a tablet next to the pilot: a card per drone (real ones first, then simulated ones) with link, who is in control, battery, altitude, speed and task, a north-up map of the geofence, hub, tasks, tracks and drones, and alerts when a link goes stale or is lost, the pilot takes over, a battery drops below 25% or a simulated drone times out (the tablet vibrates where it can). Real drones get Hold, Resume and Home buttons, plus **Hold all** and **Return all home** at the top, each behind a confirm. Tap a drone on the map to find its card, or **Open** for its drone screen, which links back with **All drones**. It is linked from the real-vehicle popup too.

**Opening HARIS on a tablet.** The server listens on every network interface, so a tablet on the same wifi opens `http://<laptop IPv4>:44101/monitor.html` (find the address with `ipconfig`; allow Java on private networks if Windows Firewall asks). University and guest wifi usually stop devices reaching each other: use the laptop's mobile hotspot, or a USB cable with `adb reverse tcp:44101 tcp:44101` and `http://localhost:44101` on the tablet, which also lets the page keep the screen awake and avoids any address limits on the Maps key. In the Android emulator the laptop is `http://10.0.2.2:44101`. The Drones page (`fleet.html`) only works on the laptop itself.

**Touch on the main map** (`theme/touch.js`): a long press (about half a second, finger still) does what a right-click does, so the drone, task and allocation-line popups open by touch; a tap on a task opens its popup; dragging a drone onto a task for manual allocation snaps to the task under the finger, since a finger can't hover. The drone screen's manual-control pads are larger on touch screens and don't bring up the browser's long-press menu.

## Signal on your phone

`range.html` shows how well the radio reaches a drone, on a phone, and records a **range walk**: how strong the signal was at each distance, and where the drone was lost. It needs HARIS and `fleet.py` running with the remote's radio added on the Drones page, which also shows the address to open on the phone. No mission is needed, and the drone doesn't have to be set up first.

The page shows the chain phone, laptop, remote, drone, and which part of it is broken, because each can fail by itself:

| It says | Meaning |
|---|---|
| In contact, Weak signal | Weak: either direction below -93 dBm, or fewer than 80% of the drone's messages arriving. |
| Drone lost | Nothing from the drone for 3 seconds, while the remote's radio module still answers. This is the drone's range. |
| Laptop lost the remote | The laptop hears neither. Check the Bluetooth or cable. It doesn't count as losing the drone. |
| Phone lost the laptop | The phone is off the laptop's network. The laptop goes on recording, and the page catches up afterwards. |

**Do the walk on the ground, props off, drone disarmed.** A drone in the air may land by itself when it loses the remote. A drone held low, with a body next to it, gets a weaker signal than one in the air, so expect a shorter distance than in flight.

1. Put the drone next to the remote, wait for its GPS, and press **Start walk**.
2. Choose what moves:
   - *The drone.* Leave the remote and laptop where they are and carry the drone away. Distance comes from the drone's GPS. The phone loses the laptop once it leaves the wifi, so take the phone only to see the first part, or have a second person watch it.
   - *The remote, laptop and phone.* Leave the drone and carry the rest, with the laptop set not to sleep when its lid is closed. The phone shows everything live. Distance comes from the phone's GPS (below).
3. Walk until it says **Drone lost**, then back. **Mark this spot** notes a place in the recording.
4. Stay well inside the distance where the signal turned weak, not the one where the drone was lost. Buildings, trees and which way the antennas point change it, so walk in more than one direction.

Every walk is saved on the laptop as a CSV file in `local-data/drones/range-walks` (not in git; it holds positions).

**Connecting the phone away from home.** Turn on the phone's own hotspot and join it with the laptop. The Drones page then shows the new address. If the page doesn't open, allow Java through Windows Firewall for that network.

**The phone's position.** Browsers share it only with secure pages, and `http://192.168...` isn't one. On Android, either use a USB cable (`adb reverse tcp:44101 tcp:44101`, then `http://localhost:44101/range.html`), or in Chrome open `chrome://flags/#unsafely-treat-insecure-origin-as-secure`, add the address with its port (`http://192.168.43.20:44101`) and restart Chrome. An iPhone has no such setting: carry the drone instead. The same goes for keeping the screen on, so otherwise lengthen the phone's screen timeout.

**Where the numbers come from.** mLRS sends the laptop a `RADIO_STATUS` message once a second while it is connected to the drone's receiver: the signal at the remote (*drone to remote*, telemetry) and at the drone (*remote to drone*, the sticks). HARIS turns them back into dBm the way [mLRS packs them](https://github.com/olliw42/mLRS/blob/main/mLRS/Common/common_types.cpp), so anything above -50 reads as -50. Other radios, such as SiK, use a different scale. mLRS lists receiver limits of [-105 to -112 dBm](https://github.com/olliw42/mLRS#readme) for its long-range modes; "weak" is 12 dB above the first. If there is no signal strength, set *Tx Snd RadioStat* to *1 Hz* in the remote's mLRS settings; to tell a lost drone from a lost remote, leave *Tx Mav Component* on. Both are on by default.

To try it with no hardware, add the link `udpin:127.0.0.1:14555` and run `python tools/vehicles/fake_walk.py`. `tools/vehicles/check_range.py` checks the recording. Tested only this way so far, not yet with a real radio.

## Setting up an ArduPilot drone by plugging it in

The Drones page uses `tools/vehicles/drone_setup.py`, which also works on its own in a terminal. Props off, battery unplugged:

```bash
pip install pymavlink pyserial
python tools/vehicles/drone_setup.py            # waits; plug drones in one after another
python tools/vehicles/drone_setup.py --check    # compare and back up only, never change a drone
python tools/vehicles/drone_setup.py --undo     # put back what the last setup of the drone changed
python tools/vehicles/drone_setup.py --restore FILE   # put a whole backup back (all but calibration)
python tools/vehicles/drone_setup.py --list     # the drones it knows
```

For each drone it:

1. **Recognises the board** by its permanent ID. You give a new drone its name and the number on its label, which becomes its MAVLink system ID (`MAV_SYSID`). Two drones can't have the same number.
2. **Backs up** every setting to a `.param` file, which Mission Planner can also load.
3. **Compares** it with the agreed settings in `tools/vehicles/drone_profile.json` and lists what differs.
4. **Writes** those settings only, after you type `yes`, and reads each one back. If the drone refuses one, the others are put back. Unplug the drone and plug it in again to confirm that they survived a restart.
5. **Lists what is left for you**, such as calibration, together with what the drone's own pre-arm checks say.

It never arms, never writes to an armed drone, and never writes calibration: that belongs to each board. It does warn when two drones have identical calibration, because one was then copied from the other. It looks in the backups too, so calibrating one of the two doesn't hide the warning on the other. The Drones page can guide you through a new calibration.

Backups and the list of known drones are kept in `local-data/drones` on that computer (not in git). `mavlink_adapter.py` uses the same list: without `--name`, a drone it knows appears in HARIS under the name you gave it.

The profile holds the safety checks, geofence, return-home height, speeds and mode-switch positions for the garden test. In it, a drone that loses the remote, runs low on battery or crosses the geofence lands where it is; it flies home only when someone asks it to. **Check the return-home height against the site before flying**: it must clear everything there, and be at least 2 m below the geofence height. The profile uses ArduCopter 4.7 names; if a drone's firmware lacks one of them, nothing is written. If it loses the laptop for 5 seconds while HARIS is flying it, it stops and hovers (`FS_GCS_ENABLE` 7, Brake; it lands if it can't hold its place). The sticks do nothing in Brake: take over by moving the mode switch to another position. While the pilot is flying, losing the laptop changes nothing (ArduCopter's default `FS_OPTIONS`).

The tool picks out flight controllers by their USB identity and leaves other serial devices, such as radio modules, alone. If it doesn't recognise yours, name the port with `--connect COM7`.

Tested on ArduCopter 4.7 SITL, not yet on a real board. `tools/vehicles/check_drone_setup.py` repeats those tests: new drone, clashing numbers, copied calibration, refused values, a cable pulled half way, undo, loading a backup, and an armed drone. `tools/vehicles/check_calibration.py` does the same for calibration, with known sensor errors to find: one that works, one that fails and one that is stopped, for each sensor.

## Simulated MAVLink drones (SITL)

ArduPilot and PX4 both run their real flight code in a simulator (SITL), so the MAVLink adapter can be tried with no hardware. `scenarios/Interop_Mixed.json` is a ten-task mission for that. With HARIS running and the scenario started, one adapter per drone:

```bash
# ArduPilot SITL instance N (arducopter -IN): the adapter takes serial 0, a pilot script or MAVProxy takes serial 2
python tools/vehicles/mavlink_adapter.py --connect tcp:127.0.0.1:5760 --name Alpha --model "ArduCopter SITL"
# PX4 SITL instance N (build/px4_sitl_default/bin/px4 -i N, e.g. PX4_SIM_MODEL=sihsim_quadx): its onboard link
python tools/vehicles/mavlink_adapter.py --connect udpin:0.0.0.0:14542 --name Charlie --model "PX4 SITL"   # 14540 + N
```

Take off as the pilot would (ArduPilot: arm and climb in LOITER; PX4: `px4-commander --instance N arm` then `takeoff`, after setting `MIS_TAKEOFF_ALT`), then type `go` in each adapter. Both autopilots also send to UDP 14550, so one QGroundControl shows every drone. The SITL GPS gives a home anywhere: ArduPilot `--home lat,lng,alt,heading`, PX4 `PX4_HOME_LAT`/`PX4_HOME_LON`/`PX4_HOME_ALT`.

### Everything one drone sends

`tools/vehicles/mavlink_panel.py` is a browser page for one drone: flight state, attitude, a height and speed graph, battery, GPS, CPU, vibration, estimator flags, RC channels, motor outputs, the drone's text messages, and every MAVLink message with its rate (click one to see its fields). It only listens, so give it a copy of the ground station link, not the link the adapter uses:

```bash
python tools/vehicles/mavlink_panel.py --connect udpin:127.0.0.1:14590 --port 8100 --name Alpha   # then open localhost:8100
```

Use MAVProxy's `--out` or any UDP splitter to make the copy. Keep away from UDP 14580+N: PX4 instance N listens there.

## Simulated Crazyflies (CrazySim)

[CrazySim](https://github.com/gtfactslab/CrazySim) runs the Crazyflie firmware on a PC against a MuJoCo (or Gazebo) world, and cflib talks to it over UDP. Its MuJoCo backend needs no GPU (`pip install mujoco`). `scenarios/Interop_Crazyflie.json` is a six-task mission for it. Crazyflies fly indoors, so the adapter scales: with `--scale 25`, 1 m in the room is 25 m on the map, and the scenario's 25 m cruise altitude becomes 1 m.

```bash
# in CrazySim/crazyflie-firmware, after building sitl_make: two drones in one world
bash tools/crazyflie-simulation/simulator_files/mujoco/launch/sitl_multiagent_text.sh -m cf2x_T350 -f two.txt   # two.txt in drone_spawn_list/: lines "0,0" and "1,0"
# one adapter per drone (cflib port 19850 + N), then type takeoff, then go
python tools/vehicles/crazyflie_adapter.py --uri udp://127.0.0.1:19850 --origin 50.929378,-1.408015 --scale 25 --arena 12,12,2 --name Echo
```

Add `--panel 8100` to an adapter for a live page of everything that Crazyflie reports (the Crazyflie takes one client at a time, so the page is served by the adapter on the same link): position in the room and on the map, attitude, a height and speed graph, motors and thrust, battery, link quality, the controller's target, the firmware console, and every log group and parameter (click a group to stream it).

Two things we hit building it on Ubuntu 24.04 (GCC 13): the SITL firmware hung at "Wait for sensor calibration" until `lastWakeTime` in `src/modules/src/stabilizer.c` was declared `TickType_t` (it is 64-bit in the POSIX port, so the 32-bit variable was overwritten); and on a busy machine `src/hal/src/socketlink.c` asserted when its packet queue filled, so drop the packet there instead.

## Writing a new adapter

Copy what `fake_drone.py` does, with the real drone underneath:

1. Register; keep the `id`, `token` and `limits`.
2. Send telemetry at about 4 Hz; read the command in each answer.
3. Run a command only when its `id` is new; report `accepted`, then `done`, `rejected` or `failed`.
4. Fly nothing for HARIS unless the pilot has handed over control; report `"control": "pilot"` the moment they take it back.
5. Check every waypoint against `limits` yourself too.
6. If HARIS hasn't answered for `limits.linkLossSeconds`, do `limits.linkLossAction` on your own.
7. Register again on a 404.

For MAVLink, a mission maps to `MISSION_ITEM_INT` uploads or offboard position setpoints, hold to `MAV_CMD_NAV_LOITER_UNLIM` or `LOITER` mode, and rth to `MAV_CMD_NAV_RETURN_TO_LAUNCH`; pilot control is the flight mode leaving `AUTO`/`OFFBOARD`.

## Rules and licences

- **Flying.** Follow your country's drone rules (in the UK, the CAA's Drone and Model Aircraft Code: Flyer ID and Operator ID, visual line of sight, 120 m limit, distance from people). Automated flight beyond the open category may need an operational authorisation. Always keep a pilot on the sticks.
- **DJI.** The DJI SDK is free but closed source and governed by DJI's developer terms. DJI is on the US 1260H list and the FCC Covered List, and US federally funded work faces parts restrictions; UK funders may object too. Keep DJI to civil research and search-and-rescue, and prefer PX4/MAVLink (BSD) for anything defence-facing.
- Everything in this repository is MIT licensed.

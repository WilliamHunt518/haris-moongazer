# Testing

| Check | What it covers | When | Time |
|---|---|---|---|
| `server`: `./gradlew test` | The server's rules: vehicle gateway, limits, missions, switch steps, study games | Every pull request | 30 s |
| `tools/strattac-golden/check.sh` | The StratTac study engine gives exactly its recorded outputs | Every pull request | 3 min |
| Smoke and gateway tests (in `ci.yml`) | Every launch page tile loads, the studies answer, the online demo's gateway | Every pull request | 1 min |
| `tools/world/check_world.py` | Making a place with hills and trees from a made-up map, and reading it back as Eardstapa does; buildings measured from a made-up laser survey, with the map and guesses where it has nothing; the same map as a place ten times coarser. The Unreal code itself isn't compiled anywhere yet | Every pull request | 5 s |
| `tools/world/check_place.py` | Building a place from a point on the map: its files, a scenario with the hub and targets on dry ground, and the names and points it refuses. Nothing is downloaded | Every pull request | 5 s |
| `tools/world/check_companion.py` | Whole scan missions with a stand-in for the 3D companion, with one that sends nothing, and without one: every scan arrives, with the right image | Every pull request | 1 min |
| `tools/world/check_replay.py` | A simulated mission is kept, listed and played back to the 3D companion where it was flown; the running mission doesn't notice; a pretend real drone in the air keeps the 3D view | Every pull request | 1 min |
| `tools/vehicles/check_flight_replay.py` | A drone's own log, made up here, becomes a flight to watch | Every pull request | 1 s |
| `node tools/browser/check_pages.js` | The Mission page from an empty map to a flown path, a task and a low battery, with a made-up drone; a drone is taken out of the swarm, flown with wingmen and handed back; every other page opens without an error; the weather card warns of gusts and never shows green without a forecast; nothing is asked of another site | Every pull request | 1 min |
| `tools/vehicles/check_no_real_drones.py` | No check can see or open a serial port, so none can read or change a real drone | Every pull request | 5 s |
| `tools/vehicles/check_adapter.py` | The MAVLink adapter's rules: who is flying, refused hand-overs, limits, low battery wording (ArduPilot and PX4), HARIS going silent, manual control | Every pull request | 1 s |
| `tools/vehicles/check_test_flight.py`, `tools/vehicles/check_range.py`, `node tools/check_voice.js` | The test flight sheet, the range walk (a drone carried out of range and back), what is said aloud | Every pull request | 75 s |
| `tools/vehicles/check_flights.py` | Twenty simulated flights, below | When drone code changes | 9 min |
| `tools/vehicles/check_drone_setup.py`, `tools/vehicles/check_calibration.py` | The Drones page's set-up and calibration | When drone code changes | 1 and 9 min |

Nothing runs on a timer. The last two rows run by themselves only when a pull request changes drone code. To run them at another time, press **Run workflow** on "Simulated flights" in the Actions tab, or run them yourself as below.

## The simulated flights

Each one starts its own HARIS server, the MAVLink adapter and ArduPilot's own flight code in its simulator (SITL), with the settings from `tools/vehicles/drone_profile.json`. A script plays the pilot, over the simulator's radio input, so a lost laptop link and a lost remote are two different things, as they are outside. The checks go by what the drone does, seen by an onlooker that HARIS knows nothing of.

| Flight | What must hold |
|---|---|
| `take_over` | A hand-over alone never moves the drone. A flick of the mode switch takes it back within 2 s, and nothing carries on by itself afterwards |
| `lost_haris` | HARIS stops answering: the drone holds, the pilot can take it, and nothing resumes |
| `lost_laptop` | The laptop's link drops: the drone brakes by itself. The adapter crashes and restarts: the drone isn't flown until it is handed over again |
| `lost_remote` | The remote goes silent: the drone lands, whatever HARIS says |
| `laptop_asleep` | HARIS and the adapter both stop for a while: the drone brakes, and waking up doesn't take it back |
| `haris_restarted` | HARIS crashes and is started again: the drone holds until a person sends it somewhere |
| `bad_radio` | The radio is out for a moment just as Fly or Stop is pressed: both still get through. A hand-over that arrives late moves nothing |
| `gps_lost`, `gps_jumps` | HARIS stops the drone when its GPS fails or is suddenly 20 m out, and doesn't carry on by itself afterwards |
| `drones_page` | The adapter run by the Drones page's helper, as on the laptop: a drone with an open ready-to-fly list is refused, and an adapter that gets stuck in flight is replaced |
| `switch_patrol` | A patrol flown from the SD switch while the link, the GPS and the battery fail in turn: HARIS never flies on by itself, and says what is really wrong |
| `switch_outside` | A path recorded with SD that leaves the fence: said at once, and never flown |
| `two_drones` | Two pilots and two drones pass at different heights; Stop, a take-over or a lost link of one leaves the other alone |
| `limits` | Fence, no-fly areas and heights, for tasks, manual control and hand-overs, and the drone's own fence |
| `low_battery` | The drone lands itself, HARIS lets go, and refuses it with another tired pack but not with a fresh one |
| `repeat_path` | A path flown by hand is flown again on the same line; a repeat that is broken off never goes on by itself |
| `plotted_path` | A path plotted on the map, and refused when it leaves the fence |
| `switch` | Finding the remote's three-position switch, recording and repeating a path with it |
| `switch_wrong` | Finding the switch when it didn't start in the middle: mixed-up positions are never kept |
| `switch_trouble` | The switch knocked across, a take-over with it still on, HARIS frozen: nothing starts by itself, and the pilot always gets the drone |

In all of them HARIS must answer the page within 2 s throughout.

## Running them yourself

On Linux, or in WSL on Windows (or [on Windows itself](#on-windows)):

```bash
(cd server && ./gradlew installDist test)
pip install pymavlink==2.4.50 pyserial
python tools/vehicles/check_adapter.py

pip install pillow                                                               # for the pretend weather
npm install --no-save --no-package-lock --prefix tools/browser playwright-core   # then an installed Chrome, or CHROME=/path/to/it
node tools/browser/check_pages.js --shots /tmp/pages

tools/vehicles/get_sitl.sh ~/sitl                        # once: builds the simulator, about 6 minutes
python tools/vehicles/check_flights.py ~/sitl/arducopter ~/sitl/copter.parm              # all of them, as many at a time as there are processors
python tools/vehicles/check_flights.py ~/sitl/arducopter ~/sitl/copter.parm take_over    # or one
```

Each flight's `checks.log` says what held and what didn't, with the time in seconds, beside the logs of the server, the adapter and the simulator.

The checks never touch a real drone, even one that is plugged in: each calls `no_real_drones.block()` first, which blocks serial ports in that program and in every Python program it starts. A new check has to do the same, and `check_no_real_drones.py` fails if it doesn't.

HARIS needs Java 21. The checks take the one in `JAVA_HOME`, on the PATH, or among those Gradle has downloaded, whichever is new enough first.

A new flight is a function in `check_flights.py`, added to `CASES`. Check the drone's mode, where it is, and the `step` that `GET /mission` reports, not the words on the page or spoken. Then break the code it is meant to guard, and see it fail.

### On Windows

All the checks passed on Windows on 25 December 2026, at commit `0d95f18`: Python 3.11, Java 21, and the simulator in WSL.

- **As they are:** the server's tests, the browser check, `check_adapter.py`, `check_test_flight.py`, `check_range.py` and `check_voice.js`. `check_no_real_drones.py` and StratTac's `check.sh` were run there at commit `32fda26`. `check.sh` runs as it is in Git Bash, finds Java 21 by itself, and took 8 minutes there against 3 on Linux. Where Python is called something other than `python`, name it in `PYTHON`.
- **Not without help:** `check_flights.py`, `check_drone_setup.py` and `check_calibration.py`. They stop and freeze programs in ways that only Linux has, and the simulator is a Linux program. It is simplest to run them in WSL altogether. The run on Windows used about 130 lines of stand-ins that aren't in this repository:
  - A `sitecustomize.py` that gives Python on Windows `SIGKILL`, `SIGSTOP`, `SIGCONT`, `os.killpg` and `pgrep`. They have to act on a program and all that it started, because the Python of a virtual environment starts the real one as a second program.
  - A `.cmd` in place of `arducopter`, which starts the simulator in WSL and passes on its messages, one to a datagram, and the pretend remote. WSL's network can't reach the laptop's own `127.0.0.1`.

ArduPilot is GPLv3: it is fetched and built when it is needed, and never copied into this repository. Tests use a made-up place, and no keys, real positions or real flight logs.

## What no check covers

- Real radios: range, interference, Bluetooth, and a remote's own switches.
- Wind, bad GPS, vibration, and how a real drone is tuned.
- More than two drones in the air at once, and several drones through one drone helper (`fleet.py`). One drone through it is flown.
- PX4 in flight: only the adapter's rules for it are checked.
- Windows, on GitHub: the checks run there on Linux only. The drone helper's COM ports and `start-drones.bat` aren't covered anywhere.
- Google's own map: the browser check uses a stand-in, `tools/browser/fake_maps.js`.

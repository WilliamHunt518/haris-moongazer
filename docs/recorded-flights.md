# Recorded flights

HARIS keeps where every vehicle was during a mission, and plays it back: on the **Recorded flights** page (`recordings.html`, linked from the launch page), and in 3D from any angle when [Eardstapa](../unreal/README.md) or another [3D companion](companion.md) is running.

![The Recorded flights page with a made-up flight over Southampton Common](images/recorded-flights/page.jpg)

## Watching one

1. Open `http://localhost:44101/recordings.html` and choose a flight. It starts to play.
2. Play and pause (Space), drag the slider or step five seconds (left and right arrows), and choose a speed from a quarter to thirty times. A click on a vehicle's way moves to the moment it was there.
3. With Eardstapa running (`unreal\start-eardstapa.bat`), its window shows the same moment in 3D: hold the right mouse button to look around, and click a vehicle or press Tab to follow it. The vehicle chosen under **View from** is the one its window follows, until you take the view there with the mouse or keys (untick **Follow it in the 3D window** to leave the window alone). The page can also show Eardstapa's view from one vehicle: from behind, under the nose, from the cockpit or straight down, as an ordinary, thermal or night-vision picture.
4. **Close** gives the 3D view back to the mission.

The drawing on the page has the roads, tracks, water and buildings of the flight's place when the scenario had a [terrain file](terrain.md). A flight somewhere with no 3D place yet is drawn over flat ground in Eardstapa.

## A replay can't move a drone

A replay reads a file and answers the page and the companion. It never touches the mission, its vehicles or their tasks, and it has no way to the vehicle gateway, so nothing of it reaches a real drone. A mission can go on running while a flight is watched.

The 3D view belongs to a real drone that is in the air. While one is flying, no flight can be opened, and a flight that is open closes by itself when one takes off. While a flight is open, the companion takes no scan pictures for the mission: those scans show the scenario's own images.

## Where flights come from

| On the page | What it is | Where it is |
|---|---|---|
| Mission | Every mission that ran for more than ten simulated seconds, simulated or real, kept by HARIS itself | `local-data/flights/*.jsonl` |
| Path flown with the remote | A path recorded for [HARIS to repeat](real-vehicles.md) | `local-data/missions/paths/*.json` |
| From the drone's own log | A log turned by `tools/vehicles/flight_replay.py` | `local-data/flights/*-log-real.jsonl` |
| Example | Made-up flights that come with HARIS | `server/web/recordings/*.jsonl` |

`local-data` is on this computer only and never in git: **a flight with a real drone in it holds where you were.** Don't copy one into the repository, a pull request or a message. The file name of such a flight ends in `-real`, and HARIS never deletes it. Of the simulated ones it keeps the newest 40.

Nothing is recorded in the online demo, or with `HARIS_RECORD_FLIGHTS=0`. `HARIS_LOCAL_DATA` moves the folder.

### From a drone's own log

HARIS records a real drone only as often as the radio link brings its position, and only while HARIS is running. The drone's own log has every flight without gaps:

```
python tools/vehicles/flight_replay.py                          # the newest log the Drones page has read
python tools/vehicles/flight_replay.py some-log.bin --name "Drone 1"
python tools/vehicles/flight_replay.py --all                    # every log that hasn't been turned yet
```

It takes the position and heading five times a second, from two seconds before the first take-off to two seconds after the last landing, and talks to no drone. It has been checked with made-up records, not yet with a log from a real flight.

## What is kept

A text file with one line of JSON about the mission and then a line for each moment, twice per simulated second:

```json
{"harisFlight":1,"name":"Eardstapa test: Southampton Common","started":1798213200408,"centre":{"lat":50.9294,"lng":-1.408},"hub":{"lat":50.929,"lng":-1.4088},"terrain":"terrain/Common.geojson","targets":[{"lat":50.93,"lng":-1.41,"id":"T1","real":true}]}
{"t":0.2,"v":{"UAV-1":[50.9288,-1.409,40.0,0.0,"air",false]}}
{"t":0.7,"v":{"UAV-1":[50.9288364,-1.409063,40.0,312.5]}}
{"t":61.2,"gone":["UAV-1"]}
```

- `v` has the vehicles that moved since the line before: latitude, longitude, metres above the ground (above take-off for a real drone), and heading in degrees clockwise from north. The first time a vehicle appears, its kind (`air`, `ground` or `water`) and whether it is real follow.
- `t` is the mission's clock in seconds. A line with nothing but `t` is written every ten seconds while nothing moves, and at the end.
- `conditions` and `camera` of the scenario are kept too, so the weather and the look are the same again.

Between two positions a vehicle moves along the straight line. Across more than two seconds with no position it is not moved along a guess: it waits where it was last seen, then jumps. A path flown with the remote has no headings, so the drone points the way it moves.

What isn't kept: tasks, scans and their pictures, batteries, and what the operator did. Those are in the mission's [log](api.md).

## Requests

All refused in the online demo.

| Method | Path | Body | Answer |
|---|---|---|---|
| GET | `/recordings` | | `{flights, now}`: every flight with `id`, `name`, `source`, `started`, `duration`, `vehicles`, `real`, `metres` |
| POST | `/recordings/open` | `{id}` | What is open. **409** while a real drone is in the air, **404** for an id that isn't in the list |
| GET | `/recordings/now` | | `{open, name, t, duration, playing, speed, vehicles, companion}`, and `flying` with the name of a real drone in the air |
| POST | `/recordings/set` | any of `{playing, t, speed, follow}` | The same. Speeds: 0.25, 0.5, 1, 2, 5, 10, 30. `follow` names the vehicle the companion's window should stay with; an empty one lets it go |
| GET | `/recordings/tracks` | | Each vehicle's way as `[seconds, lat, lng, height]`, thinned to 800 points |
| POST | `/recordings/look` | `{agent, view, mode, tilt}` | `{camera}`: whether the companion's picture from that vehicle is at `/companion/cameras/<agent>` |
| POST | `/recordings/close` | | |

For the companion nothing changes: `/companion/world` and `/companion/update` describe the flight in place of the mission, each with `"recorded": true`, and `time`, `speed` and `running` are the replay's. Two optional extras come with a flight, described on [the companion's page](companion.md#protocol): each vehicle's whole way in the world, and which vehicle to follow in the update.

## Log

| Code | Meaning |
|---|---|
| `RPLON` | A flight was opened: name, source, seconds, vehicles |
| `RPLOFF` | It was closed: `closed`, or `a real drone took off` |

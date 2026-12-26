# Flying one drone by hand

In a scenario with a `handFlight` block, the operator can take one simulated drone out of the swarm, fly it with its camera view, and hand it back. HARIS carries on with the others. Up to three drones can fly along as wingmen. Try it with `SwarmPilot_Demo.json`.

It can also be flown from [Eardstapa's own window](../unreal/README.md#flying-from-the-window), without the browser.

Real drones have their own manual control, on the [drone screen](real-vehicles.md).

## Using it

1. Click a drone on the map, then **Fly UAV-n**. Its task becomes free for the others.
2. Fly it. The drone moves only while a control is held.

   | Keys | |
   |---|---|
   | W A S D, or arrows | Move |
   | Q E | Turn |
   | R F, or Page Up and Down | Climb and descend |
   | T G | Tilt the camera |
   | C | Small pictures from the wingmen's cameras on and off, likewise |
   | M | The same camera in a second style, small, beside the main picture: thermal, night vision, none |
   | N | Feed data on each picture: pictures a second, how old the picture is, bit rate |
   | L | A searchlight under the drone on and off, likewise |
   | Mouse | Drag on the picture to turn the camera, turn the wheel to zoom up to 8 times, and double-click to look ahead again, likewise |
   | P | The next camera, when a [3D companion](companion.md) draws the view: under the nose, from behind, the cockpit with its head-up display (in a helicopter the panel's own dials have the speed and height), straight down |
   | I | The next style of picture, likewise: ordinary, thermal with white hot, thermal with black hot, night vision |
   | 0 to 3 | Number of wingmen |
   | V | Wingmen's places: behind, beside or ahead |
   | Esc | Hand back |

   A gamepad works like a drone's remote: left stick to climb and turn, right stick to move. A touch screen shows buttons.
3. **Hand back** returns to the map. The drone goes back to its task if that is still open and nobody else took it. Otherwise it is free for the next one.

The small map shows the rest of the swarm. Click another drone there to hand this one back and take that one.

HARIS takes the drone back by itself when the battery is below 15%, when contact with the drone is lost, or when the page has been silent for 10 seconds. After 0.7 seconds of silence the drone already stops and hovers.

## Wingmen

Drones that are waiting for a task are asked first, then those nearest. Each keeps its own place, 12 m from the next and 3 m higher (lower when flying ahead, where the pilot's camera looks). They fly at up to 1.5 times the pilot's top speed to catch up, and swing round at 15 degrees a second when the pilot turns.

## The camera

If the drone has a live feed in [Camera and video feeds](video-feeds.md), the pilot sees that. If a [3D companion](companion.md) is connected, HARIS asks it for the drone's view and the pilot sees that, with the names of the other drones still drawn over it. Otherwise the browser draws a simple sketch from the scenario's `terrain` file: roads, tracks, water, buildings and the other drones. Building heights are guesses from their floor area. Without a terrain file there is only grass.

The ground is flat and bare unless the terrain file has [real heights and trees](terrain.md#hills-and-trees). `Common.geojson` has them. Drones then fly at their height above the ground below them, and nothing stops them from flying through a tree.

## Scenario

```json
"handFlight": { "maxSpeed": 10, "minHeight": 10, "maxHeight": 120, "cameraLink": { "delay": 0.4, "rate": 5, "loss": 0.1 } }
```

| Field | Default | Meaning |
|---|---|---|
| `maxSpeed` | 10 | Top speed when flown by hand, in metres per simulated second, from 1 to 25 |
| `minHeight`, `maxHeight` | 5, 120 | Lowest and highest flying height by hand, in metres |
| `cameraLink` | none | A poor video link, for studies of flying over one. `delay`: seconds each picture is held back, up to 3. `rate`: the most pictures a second that get through, from 1 to 30. `loss`: the share of pictures that never arrive, up to 0.9, the same ones in every run. It acts on a [3D companion](companion.md)'s pictures, the wingmen's too, and not on the sketch. The drone itself answers the sticks as promptly as ever |

### A helicopter

A vehicle you take stays what it is: a drone is flown and drawn as a drone. A scenario can place a crewed helicopter with `"model": "helicopter"` on one of its `agents` (it is named `HELI-n`); the [3D companion](companion.md) draws it as one, with a cockpit, whether or not somebody flies it. It moves as a drone does. Example: `SwarmPilot_Helicopter.json`.

### A jet

`"model": "jet"` on one of the scenario's `agents` places a jet (`JET-n`), and `"model": "jet-drone"` a fast uncrewed aircraft (`UCAV-n`) that only a jet takes as a wingman. A jet that you take always flies forwards, between 45 and 160 m/s: W and S are the throttle, A D or Q E bank it up to 60 degrees and it turns as that bank turns it at its speed, R and F climb and descend at up to 30 m/s, between 40 m and 3 km up. Its wingmen keep 60 m apart. This is a first, simple fixed wing, kept in `HandFlightController.jet` and `follow` for a fuller model to replace; until it is taken, and after it is handed back, the jet holds where it is. The reply to `/flight/stick` has `"aircraft": "jet"` and `"bank"`, and the companion's update has the jet's `"roll"`. Example: `SwarmPilot_Jet.json`, over 20 km of the Lake District.

That place is too large for the repository. Build it once, in about two minutes, from the repository's folder:

```
python tools/world/make_place.py Lakes --at 54.4287,-2.9613 --across 20
```

It needs `pip install -r tools/world/requirements.txt`. Without it the scenario still opens and the jet still flies, but over flat empty ground, and ground vehicles drive straight.

### Boats and ground vehicles

A simulated boat or ground vehicle that the scenario does not mark `programmed` can be taken in the same way, and is then driven: W and S go forwards and back the way it points, Q and E steer, and it stays on the surface. It is as fast as the scenario's [terrain](terrain.md) allows where it is (a road, a track, open ground, water), never faster than `maxSpeed`, and it stops at a shore. Its wingmen are drones, which fly 30 m up beside it; from the driver's seat and from behind, the camera can look up to 50 degrees up to see them. The reply to `/flight/stick` has `"aircraft"`: `drone`, `helicopter`, `jet`, `boat` or `vehicle`. Example: `SwarmPilot_Boat.json`.

How the vehicle moves is kept in one place (`HandFlightController.step`, `drive` and `move`), apart from the cameras and the swarm, so that a fuller model of flight or driving can replace it later.

`"handFlight": true` uses the defaults. Set `simSpeed` to 1.0, or the drone flies faster or slower than its speed says. Predictive modelling (PFM) scenarios can't use it.

A drone that is handed back is at its old height at once, because simulated drones don't climb by themselves.

## Log

| Code | Meaning |
|---|---|
| `HFTAKE` | Take-over: drone, the task it leaves, where |
| `HFBACK` | Hand-back: drone, reason (`operator`, `page gone`, `contact lost`, `low battery`), task it goes to, how long in simulated and real seconds, metres flown, where |
| `HFSWRM` | What the rest of the swarm is doing, at take-over, every 5 simulated seconds and at hand-back: drones busy and idle, open tasks, tasks with no drone, tasks completed since take-over, scans to review |
| `HFPATH` | The flight, about once per simulated second: where, height, heading, speed, and how far each wingman is from its place |
| `HFLATE` | The page left more than half a second between two messages of the sticks: how long, and whether the sticks counted as let go meanwhile (after 1.5 s) |
| `HFWING` | Wingmen set by the operator: how many asked for, how many flying, places |
| `HFWON`, `HFWOFF` | A drone joins, or goes back to the swarm: the task it leaves or goes to, and why |

## Requests

| Method | Path | Body | Answer |
|---|---|---|---|
| POST | `/flight/take` | `{id}` | `{token, id, limits}`, limits being `{maxSpeed, minHeight, maxHeight}`. **409** with the reason when it can't be flown |
| POST | `/flight/stick` | `{token, forward, right, climb, turn}`, each -1 to 1 | Where the drone is, and the rest of the swarm. Send it several times a second, also when nothing is held. A stick counts for as long as it was held, also for part of a step of the simulation. **410** once the drone is back with the swarm |
| POST | `/flight/wingmen` | `{token, count, shape}`, shape `v`, `line` or `ahead` | How many are flying |
| POST | `/flight/give-back` | `{token}` | The task the drone goes back to |

# 3D companion

The companion is a separate program that draws the mission in 3D and takes the drones' scan pictures. It runs on the operator's machine, or on another one on the same network, and connects to HARIS. HARIS flies the mission as always: the companion only looks. Without one, HARIS behaves as it always has.

Eardstapa, the companion we are building in Unreal, is in [`unreal/`](../unreal/README.md). It draws real places with their hills, trees, buildings and weather; only the targets are still plain blocks. `tools/world/test_companion.py` stands in for it, with plain drawings.

```
 HARIS server ──▶ where every vehicle is, which scans are wanted ──▶ companion
      ▲                                                                  │
      └──────────── the picture, and what a detector found in it ◀───────┘
```

Try it:

```bash
(cd server && ./gradlew run)                 # then load a Resolution study scenario and start it
python3 tools/world/test_companion.py        # in another terminal
```

Scan a target and open View Scans: the picture is the companion's, and Details says which drone took it, from what height, and when. A chip on the picture says "Simulated camera".

## What happens to a scan

1. A drone reaches its target. HARIS asks the companion for a picture from the drone's position, height and heading at that moment.
2. The companion sends it.
3. The operator gets it when they would have got the scan anyway: 3 simulated seconds later for a low resolution scan, and when the drone is back at the hub for a high resolution one.

If the picture isn't there when it is due, that scan waits until 10 seconds (real time) after it was asked for. After that, or as soon as the companion has been silent for 5 seconds, the operator gets the image file that the scenario names. Give every target its `lowRes` and `highRes` files even when you plan to use a companion.

A target has one picture of each kind per mission. A scan with no drone involved (revealing a hidden target, progressive scouting) always uses the scenario's files.

## Flying height

`flyingHeight` in the scenario sets how high simulated drones fly, in metres above the ground, from 1 to 120:

```json
"flyingHeight": 40
```

It changes what the companion's cameras see, not how the mission runs: drones don't climb, and speed and battery stay the same. Without it, the companion is told 30 m, and `altitude` in the state stays at the 3 m it has always been. `POST /agents/<id>` with `altitude` changes one drone. Ground vehicles and boats are at 0. Real drones report their own height, which is above their take-off point.

## Protocol

HTTP and JSON, version 1. Refused in the online demo.

| Method | Path | Body | Purpose |
|---|---|---|---|
| POST | `/companion` | `{protocol: 1, name}` | Connect. Needs the header `X-Companion: 1`, which web pages on other sites can't send. Answers `{protocol, token}`; send the token as `X-Companion-Token` from then on. **409** while another companion is connected. |
| GET | `/companion/world` | | What to build: `mission`, `name`, `centre`, `hub`, `conditions` and `camera` (see [Light and weather](#light-and-weather)), `terrain` (a file under `server/web/`, see [Ground vehicles and boats](terrain.md)) and `targets` (`id`, `lat`, `lng`, `real`). |
| GET | `/companion/update` | | What moves. Ask 10 or more times a second. |
| POST | `/companion/scans/<id>` | `{picture, visible, through_fog, detections}` | A scan's picture: a JPEG or PNG in base64, at most 8 MB. |
| POST | `/companion/cameras/<agent>` | `{picture, lat, lng, height, heading, tilt, fov, roll, seen}` | A frame of a live view: a JPEG or PNG in base64, at most 1 MB. The rest is optional, and says where the frame was drawn from: metres above the ground, degrees clockwise from north and degrees below level. `seen` lists the other vehicles in it, `{id, lat, lng, height}`, for their names. **404** when nobody is looking through that camera any more. |
| DELETE | `/companion` | | Disconnect. |
| GET | `/companion` | | For anyone: `{protocol, connected, name}`. |
| GET | `/companion/pictures/<id>`, `/companion/pictures/<id>/about` | | For the browser: the picture, and its drone, height, time and detections. |
| GET | `/companion/cameras/<agent>` | | For the browser: the newest frame of a live view. |

An update:

```json
{ "mission": 2, "time": 41.3, "speed": 1.0, "running": true, "targets": 12,
  "vehicles": [ { "id": "UAV-1", "kind": "air", "real": false, "lat": 50.9288, "lng": -1.409, "height": 30, "heading": 271.5 } ],
  "scans": [ { "id": "S4", "target": "Target-Unknown-3", "targetAt": { "lat": 50.9291, "lng": -1.4122 }, "detail": "high", "time": 41.2,
               "agent": "UAV-1", "kind": "air", "real": false, "lat": 50.9291, "lng": -1.4122, "height": 30, "heading": 271.5 } ] }
```

- `mission` or `targets` changed: read the world again.
- A vehicle that somebody is flying by hand has `"piloted": true`, and its wingmen have `"wingman": true`. A vehicle that the scenario makes a helicopter has `"model": "helicopter"`, flown by hand or not; being piloted never changes what a vehicle is drawn as. The other models are `"jet"` and `"jet-drone"`; a jet that somebody flies also has `"roll"`, degrees with the right wing down. A boat or ground vehicle that somebody drives has `"piloted": true` with its `kind` of `water` or `ground`.
- `kind` is `air`, `ground` or `water`. `heading` is in degrees, clockwise from north.
- A scan is listed until its picture arrives or its 10 seconds are up. Take it from the position in the scan, not from where the drone is by then.
- **401** means that HARIS restarted or another companion took over: connect again.
- `"recorded": true`, in the world too, means that somebody is watching a [recorded flight](recorded-flights.md): the vehicles are that flight's, `time`, `speed` and `running` are the replay's, and there are no scans. A companion needs to do nothing about it. If it likes, the world then has `"paths": [{"agent": "UAV-1", "points": [{"lat", "lng", "height", "t"}]}]`, each vehicle's whole way for a line in the air, thinned to at most about 2,000 points, with `height` in metres as in the update and `t` in seconds of the recording; and the update may have `"follow": "UAV-1"`, the vehicle that the window should stay with unless the person there has taken the view.

### Live views

While somebody [flies a drone by hand](hand-flight.md), an update also lists the view they need:

```json
"cameras": [ { "agent": "UAV-2", "tilt": 25, "width": 960, "height": 540 } ]
```

`tilt` is in degrees below level, and the camera looks the way the drone points. `"light": true` asks for a searchlight under that drone. `pan` is how many degrees the camera is turned to the right of the way the vehicle points, and `zoom` how many times it is zoomed in, from 1 to 8: a frame's `heading`, `tilt` and `fov` must then say where the camera really looked. There can be several at once: the wingmen's views are asked for at half the size when the pilot wants them (the C key). Send frames to `/companion/cameras/<agent>` as fast as they can be made, one at a time, up to about 20 a second. HARIS keeps only the newest. The view stays in the list for 2 seconds after the page last asked, and the page goes back to its own sketch when no frame has come for 2 seconds. An older HARIS sends no `cameras`.

A camera can also have a `mode`, the style of its picture, and a `view`, where it sits. Without them it is the ordinary picture from under the nose. The pilot steps through them with the I and P keys.

| `mode` | |
|---|---|
| `thermal`, `thermal-black` | Infrared, with warm things white or black |
| `night` | Night vision: amplified light, in green |

| `view` | |
|---|---|
| `chase` | From behind and above the vehicle, which is in the picture |
| `cockpit` | From the pilot's seat of a helicopter, a boat or a truck; on a drone, from a first-person camera on its frame, which leans with it. Wider than the nose camera. The page draws a head-up display over it |
| `down` | Straight down. A `tilt` below 25 looks ahead of that, up to 50 degrees at 0 |

With each frame, `lat`, `lng`, `height`, `heading` and `tilt` say where the camera really was, and `fov` how many degrees it sees from side to side when that isn't 70. `roll` is how far the camera leans to the right, in degrees. The page's labels and horizon go by these. In every view but `nose`, a `tilt` of 25 is where the camera looks by itself. In `chase` a `pan` swings the camera round the vehicle; in `cockpit` it turns the pilot's head, by up to 120 degrees.

`detections` are boxes as in View Scans: `{label, score, box: [x, y, w, h]}`, from 0 to 1 with the origin at the top left. `visible` is how much of the target nothing stands in front of, from 0 to 1. `through_fog` is optional, and not used yet: how much of the target's light gets through the fog, from 0 to 1.

`real` and `visible` are the truth. They go to the companion and the log only, and never with a picture to the operator's page.

### Several cameras, frames and feed data

- **Several cameras on one vehicle.** A `cameras` entry can have an `id` beside its `agent`, such as `"UAV-2~second"`: a further camera on that vehicle, for the same view in another style beside the main picture. The companion posts its frames to `/companion/cameras/<id>`. A page asks for one with `"id"` in `POST /companion/look`.
- **Timing.** With each frame the companion can post `"ms"`, the milliseconds from capturing the frame to posting it.
- **Quality.** A `cameras` entry can have `"quality"` from 0 to 1 and `"rate"`, the most pictures a second wanted, when the link from that vehicle is poor: the companion makes the picture coarser and sends fewer. Without them the picture is as good as it can be.
- **Frames for a page.** `GET /companion/frames?have=<id>:<number>,<id>:<number>` answers with every frame newer than those numbers (0 for none yet), waiting up to 0.8 s for one. Each frame is four bytes with the length of a line of JSON, that JSON, and the picture. The JSON has `id`, `seq` (the number to send next time), `type`, `bytes`, `view` and `seen` as the headers of `GET /companion/cameras/<id>` have them, and what is known of the feed: `age` in ms, `made` (the companion's `ms`), `rate` in pictures a second and `kbps` over the last two seconds, `lost`, `quality`, `style` and `camera`. `app/feeds.js` reads it for every page, so that a page holds one connection however many pictures it shows and the browser's few connections stay free for the controls.
- **Poorer feeds far away.** `POST /companion/link {"byDistance": true}` switches on a first, simple rule, to be revised: a vehicle's link is as good as can be within a third of the range from the hub (the scenario's `communicationRange`, and 1200 m at least), falls evenly to a tenth at the range, and is a twentieth beyond. At quality q the feed has at most 2 + 18q pictures a second, loses 0.4(1 - q)² of them and is 500(1 - q) ms late, and the companion is told q. It is off unless a page switches it on; the camera wall has the tick box.

## The camera wall

`cameras.html` shows the companion's view from one to nine vehicles at once, for a second screen. Each picture has its vehicle, camera and style of picture, and the layout is remembered on that computer. It works during a mission and while a [recorded flight](recorded-flights.md) is open. It only looks: nothing on it can move a vehicle. A vehicle that somebody is [flying by hand](hand-flight.md) shows the camera its pilot chose. Each vehicle can be on the wall once. **All**, the usual choice, shows every vehicle. **Feed data** writes pictures a second, age and bit rate on each picture, and **Poorer feeds far away** switches on the rule of distance below. In Eardstapa on a laptop, four pictures arrive five times a second each and nine do too, with the pilot's own camera kept at its full rate.

| Method | Path | Body | Purpose |
|---|---|---|---|
| GET | `/companion/wall` | | `{connected, name, vehicles: [{id, kind}], views, modes}` |
| POST | `/companion/look` | `{agent, view, mode, tilt, pan, zoom, small, light}` | Asks for that vehicle's view, as in [Live views](#live-views). Ask again at least once a second for as long as it is wanted. Answers `{camera: true}` once there is a frame at `/companion/cameras/<agent>`. |

## The hub screen

`hub.html` is what somebody at the hub would have in front of them. The large picture is from a camera on a mast at the hub, which the companion turns to one vehicle after another, nine seconds each; a click on a vehicle's line keeps it there. Beside it are a small map, one or two feeds that go round the drones' own cameras, and a line for every vehicle: what it is doing, how far away, its height, speed and battery, its link by the rule of distance, and its feed while one is shown. It only looks.

- `GET /companion/hub` answers with where the hub is and every vehicle with those figures.
- A page asks for the hub's camera with `POST /companion/look {"agent": "HUB", "aim": "<vehicle>", "zoom": n}`; it is a long lens, zooming up to 30 times where a vehicle's camera stops at 8, and the page asks for the distance in metres divided by 15. Its `cameras` entry has `"agent": "HUB"`, `"at": {lat, lng, height}` (the top of a 6 m mast: a camera that is on no vehicle; the companion may stand it higher, up to 30 m, to look over trees right beside it) and `"aim"`, the vehicle to keep in the middle of the picture. Its frames are posted to `/companion/cameras/HUB`.

## Light and weather

`conditions` in the scenario says what the companion should draw. Every part is optional:

```json
"conditions": { "hour": 17.5, "fog": 0.4, "rain": 0.2, "cloud": 0.8 }
```

`hour` is the time of day from 0 to 24, and the sun stands where it would at that hour. `fog`, `rain` and `cloud` go from 0 (none) to 1 (as heavy as the companion can draw). The companion reads them with the world. They change what its cameras see and nothing else: drones fly as they would in clear weather. Without the key the companion draws a clear day at noon.

A `camera` key says how much like a real camera the companion's pictures should look, each part from 0 (perfect) to 1:

```json
"camera": { "noise": 0.3, "blur": 0.2, "distortion": 0.1, "vignette": 0.2 }
```

Without it, or for a part that is left out, the companion uses its own mild values: in Eardstapa 0.3 for noise, 0.5 for blur, 0.1 for distortion and 0.3 for vignette. Noise and blur grow in the dark. All four at 0 give the clean picture. They change scans and live views, not Eardstapa's own window. Boxes of detections follow the distortion.

## Log

| Code | Meaning |
|---|---|
| `CMPON`, `CMPOFF` | A companion connected or disconnected (name) |
| `CMPSCN` | A picture arrived: id, target, agent, detail, height, time it was taken, visible, number of detections |
| `CMPLNK` | The scenario's poor video link: delay in seconds, most frames a second, share lost. Or the rule for pictures from far away was switched on or off |
| `CMPCAM` | The pilot switched a live view: agent, style of picture, camera |

`TKIMG` still names the scenario's image, which is what the operator sees if no `CMPSCN` came for that target.

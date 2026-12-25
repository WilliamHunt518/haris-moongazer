# Eardstapa

**To start it all, double-click `unreal\start-eardstapa.bat`.** It makes the place and builds Eardstapa and HARIS if needed, starts HARIS on port 44120 in its own window, then Eardstapa, then the browser.
In the browser, load `SwarmPilot_Demo.json` to fly by hand (`SwarmPilot_FogAtDusk.json` for bad weather), or `Eardstapa_Test.json` or `Eardstapa_FogAtDusk.json` for scans.
To watch a flight again in 3D, open `recordings.html` in the browser and choose one: see [Recorded flights](../docs/recorded-flights.md).
For another HARIS, run `start-eardstapa.bat -Haris http://<address>:<port>`: it then starts none, and says so if that one has no companion support.

The name is Old English for "earth-stepper", one who walks the land.

The [3D companion](../docs/companion.md) in Unreal: it builds a real place, shows where every vehicle is, and answers each scan with a picture taken from the drone.

> **It compiles and runs.** First built on 25 December 2026 with Unreal 5.9 and Visual Studio Build Tools 2022 (MSVC 14.44.35230, Windows SDK 10.0.22621), without the Visual Studio editor's C++ parts. On a laptop with an NVIDIA RTX A2000 (8 GB), following a drone across Southampton Common for a minute in a 1600 x 900 window ran at 77 frames a second, with the slowest 1% at 62 and Unreal drawing at 83% of that size. (With plain shapes, before the leafy trees and materials, it was 78 and 56.) A quick scan holds up the picture for about 55 ms and a sharp one for about 85 to 95 ms. With the live camera of one drone on (960 x 540, 20 pictures a second), a typical frame was 68 a second, the average 63 and the slowest 1% 42. The ground, roads and water cast no shadows, which made 8 frames a second of difference and stopped a warning of the engine about them: so a hill by itself doesn't shade the valley behind it. That can't be seen here: a coarse copy of the ground, there only for its shadow, cost about 1 frame a second and changed at most 0.5% of the picture, even at Windermere with the sun 4 degrees up, as the trees and houses on the hills cast nearly the same shadow. A bare hill would be another matter. An earlier version was measured in bad weather: fog, rain and cloud together (`Eardstapa_FogAtDusk.json`) made no difference to it. Windermere ran at 96 frames a second, with the slowest 1% at 76. Sunset, when both sun and moon are lit, hasn't been measured.

## The first day

You need Windows, an NVIDIA or AMD graphics card, and about 100 GB of free disk space.

1. **Install Unreal Engine 5.9** from the Epic Games Launcher. You accept Epic's licence there. In the options, keep *Engine Source* and *Templates & Feature Packs*. If the launcher offers only *Core Components*, update the launcher first.
2. **Install Visual Studio 2026** (or 2022, version 17.14 or newer) with *Desktop development with C++* and *Game development with C++*, including the Unreal Engine installer component.
3. **Make the place.** This downloads about 3 MB:

   ```
   pip install -r tools/world/requirements.txt
   python tools/world/make_world.py server/web/terrain/Common.geojson
   python tools/world/make_world.py server/web/terrain/Windermere.geojson
   ```
4. **Compile.** Change the path if Unreal is somewhere else:

   ```
   "C:\Program Files\Epic Games\UE_5.9\Engine\Build\BatchFiles\Build.bat" EardstapaEditor Win64 Development -Project="%CD%\unreal\Eardstapa\Eardstapa.uproject" -WaitMutex
   ```
5. **Start HARIS** and load `Eardstapa_Test.json` and start it. In your own scenario, set `terrain` to `{"file": "terrain/Common.geojson"}`, or the ground is flat.
6. **Start Eardstapa:**

   ```
   "C:\Program Files\Epic Games\UE_5.9\Engine\Binaries\Win64\UnrealEditor.exe" "%CD%\unreal\Eardstapa\Eardstapa.uproject" -game -windowed -ResX=1600 -ResY=900
   ```

   Add `-Haris=http://<address>:44101` if HARIS runs on another machine, or `-Places=<folder>` if the places are elsewhere. In the window, hold the right mouse button to look around, turn the wheel to zoom, and move with W A S D, E and Q (Shift for faster). Click a vehicle or press Tab to follow it, F to stop, and H for these keys. `-Follow=UAV-1` follows that one from the start, and `-Distance=3` does so from 3 metres instead of 15. `-Film=<folder>` writes the window as numbered pictures, 30 for each second. `-RenderOffscreen` runs it all without a window, for tests.

## Another place

Open **Build a place** on the HARIS launch page, click anywhere on the map, name it and press Build: about half a minute later the place is there, with a scenario to fly it. Eardstapa builds it when that scenario loads, with nothing to restart. [Places](../docs/places.md) has the command behind it and what the data is like outside England.

## What to check, in this order

1. The window says "Connected to http://localhost:44101", then the scenario's name and number of targets.
2. The hills, roads, houses and trees look like the browser's sketch of the same place (`SwarmPilot_Demo.json`, then **Fly**). If the ground can be seen only from below, the triangles face the wrong way: `Mesh.add` in `make_world.py`.
3. Things have colours. If all is grey, the engine's `BasicShapeMaterial` no longer has a setting called `Color`: `Coloured` in `Place.cpp`. If the trees are smooth eggs, `Content/Look` is missing.
4. The drones move where the map says, and point the way they fly.
5. A scan arrives in View Scans, marked "Simulated camera", with the target in the middle. If it is too dark or too light, change the sun's intensity in `ACompanion::MakeLight`.
6. **The number that decides whether to go on:** frames a second (`stat fps` in the console, opened with the key left of 1), and how long a scan holds up the picture.

## What is in it

| File | |
|---|---|
| `Companion.cpp` | Talks to HARIS, moves the vehicles, takes the scans |
| `LiveCamera.cpp` | The view from a drone that is flown by hand, 20 pictures a second |
| `Place.cpp` | Builds the place from `place.bin` |
| `Viewer.cpp` | The mouse and keys of the window, and the help line |
| `Film.cpp` | Writes the window as numbered pictures |
| `Vehicle.cpp` | A quadcopter, truck or boat, put together from plain shapes |
| `Content/Look` | Four trees, and the materials of grass and woodland floor, road, track, water, walls, roofs, leaves and bark, and the clouds and rain |
| `Tools/make_look.py` | Makes `Content/Look`, from nothing but what ships with the engine |

The place is built when the program starts, so there is no map to edit yet. 

![The Common from behind a drone](../docs/images/eardstapa/follow-after.jpg)

What is data and what is only looks:

- **Data:** the ground's height, where the roads, tracks, water and buildings are, and the place, height and crown width of every tree.
- **Looks:** which of the four trees stands where, its shade of green, the mottling of the grass and the ripples. The woodland floor is drawn under the crowns and between those that nearly touch. Nobody recorded the kinds of tree, so they are no particular species.
- How much of a target a scan reports as `visible` is worked out from what is drawn: 225 lines from the camera to the target, each stopped by any leaf, branch, wall or roof in its way. In three scans checked, 0.578, 0.427 and 1 were reported where 0.575, 0.407 and 0.983 of the target's pixels showed. Fog, rain and darkness are not in it: `through_fog` beside it says how much of the target's light gets through the fog, from 0 to 1.

![Houses, and the vehicles](../docs/images/eardstapa/houses-after.jpg)

![A drone, a truck and a boat](../docs/images/eardstapa/vehicles.jpg)

Pictures from before and after are in `docs/images/eardstapa` (`-before` and `-after`).

To change the look, edit `make_look.py` and run it (about a minute and a half); the command is at its top. The editor then adds an `AndroidFileServerEditor` section with a token of its own to `Config/DefaultEngine.ini`: don't commit that. The first start after a change takes longer, as Unreal prepares the materials.

Targets are plain blocks, orange for real ones and grey for false ones. What they should look like is still to be decided.

The buildings are guesses from their outlines, as nobody has recorded more. Their height goes by the size of the outline. Those up to 400 square metres have a pitched roof if the outline nearly fills a rectangle, with the ridge lengthways or, in a terrace, from one neighbour to the other; the rest have flat roofs. Brick, render, tiles and windows are made up, the same each time, and most houses of a terrace are alike.

## Light and weather

![Fog and rain at dusk](../docs/images/eardstapa/weather-dusk-fog.jpg)

A scenario's `conditions` ([the companion's page](../docs/companion.md#light-and-weather)) show in the window, the live cameras and the scans alike. `ACompanion::SetWeather` draws them:

- **`hour`**: the sun stands where it does at the place's latitude on 21 March or 23 September, by the sun's own clock: highest at 12, rising at 6 and setting at 18. British Summer Time and the longitude are left out. After sunset a moon, always in the south, gives just enough light to fly by, and the cameras open up a little. Without an hour, the sun stands a little after noon.
- **`fog`**: with 1, things are lost from sight at some 60 m.
- **`rain`**: streaks before the camera, and darker, shinier ground with puddles on roads and tracks.
- **`cloud`**: covers the sky, and dims and softens the sun.

Try `Eardstapa_FogAtDusk.json`. Pictures of noon, foggy dusk and night from one place are in `docs/images/eardstapa` (`weather-`).

## Thermal camera

`-Thermal` (also of `start-eardstapa.bat`) makes the window, the live cameras and the scans white-hot infrared pictures: warm things are bright. While flying a drone by hand, the I key switches its live camera to thermal and back; the rest stays in colour.

With wingmen, the C key adds small pictures from their cameras (480 x 270, 5 a second each). Each picture is drawn with a frame of its own and the drone that is flown goes first, so its picture keeps its 20 a second. A typical frame was 77 a second with no camera on, 66 with one and 61 with three, measured without a window on the screen (`-RenderOffscreen`).

![The flying page with the cameras of two wingmen](../docs/images/eardstapa/flying-page-wingmen.jpg)

![The flying page with the thermal camera](../docs/images/eardstapa/flying-page-thermal.jpg)

![A thermal picture by day](../docs/images/eardstapa/thermal-day.jpg)

**The temperatures are stand-ins, not physics.** Each kind of thing has one for night and one for a sunny noon, in `HEAT` in `Tools/make_look.py`: targets and vehicles always the warmest, roads and roofs hot by day, and water cooler than the ground by day and warmer by night. Sides towards the sun and dark surfaces are a little warmer by day. Nothing heats up or cools down, shadows are not in it, rain doesn't show, and all targets are equally warm, real or not. Fog hides less than in an ordinary picture, by a guess. `visible` and `through_fog` are worked out as for an ordinary picture.

With one thermal live camera on, a typical frame was 57 a second, the average 50 and the slowest 1% 35. It costs nothing while no thermal camera is on.

## Like a real camera

Scans and live views have some of the faults of a small camera: noise that grows in the dark, blur when the drone moves or turns, dark corners, slightly bent lines, and in live views an exposure that takes a moment to settle. The window has none of them. A scenario sets each from 0 to 1 with its [`camera` block](../docs/companion.md#light-and-weather); `-Noise=`, `-Blur=`, `-Distortion=`, `-Vignette=` and `-Exposure=` (0.5) do the same for a scenario that says nothing.

At night drones show a red light on the left, a green one on the right and a white one behind. The L key on the flying page puts a searchlight under the drone.

![Flying at night with the searchlight on](../docs/images/eardstapa/night-searchlight.jpg)

## Cameras and styles

The flying page can look from four places (P) and in four styles (I). The Eardstapa window has the same places for the vehicle it follows: P steps from circling round it to `chase`, `cockpit`, `nose` and `down`, and `-View=cockpit` starts there.

| | |
|---|---|
| ![](../docs/images/eardstapa/view-chase.jpg) `chase` glides after the vehicle and keeps clear of walls and trees | ![](../docs/images/eardstapa/view-cockpit-wingmen.jpg) `cockpit`, with two wingmen ahead. No real drone of this size has one |
| ![](../docs/images/eardstapa/style-thermal-black.jpg) `thermal-black`: warm things are dark | ![](../docs/images/eardstapa/style-night.jpg) `night`: night vision, here with the searchlight on |

In `chase` and `cockpit` the page puts green brackets round wingmen. On the laptop (RTX A2000) every place and style gives about 20 pictures and 62 to 68 frames a second, with the window at 1600 x 900.

`Seat.cpp` decides where the eye is, for cameras and window alike. `Cockpit.cpp` is the cockpit.

## Labelled pictures for detectors

Eardstapa can make a set of pictures to train or test a detector with, without HARIS and without a window:

```
"C:\Program Files\Epic Games\UE_5.9\Engine\Binaries\Win64\UnrealEditor.exe" "%CD%\unreal\Eardstapa\Eardstapa.uproject" -game -windowed -RenderOffscreen -ResX=320 -ResY=180 -Dataset=500 -DatasetSeed=1
```

Each picture is from a drone at a random spot of the place, 20 to 120 m up, its camera tilted somewhere between 45 degrees and straight down. Up to six orange blocks, 2 m wide, lie on open ground, at the edge of trees or beside buildings; about one picture in ten has none. It has the same camera faults as a scan.

| Option | |
|---|---|
| `-Dataset=500` | How many pictures |
| `-DatasetOut=<folder>` | Where; otherwise `local-data/datasets/<place>-<seed>`, which git leaves out. It never writes over a set |
| `-DatasetSeed=1` | The same seed gives the same spots, targets and labels |
| `-DatasetPlace=Common` | Any place in `local-data/world` |
| `-DatasetWidth=1280 -DatasetHeight=720` | Size in pixels |
| `-Hour=13 -Fog=0 -Rain=0 -Cloud=0` | The conditions of every picture |
| `-DatasetWeather` | Instead, a random hour from 5 to 21, fog, rain and cloud, new for every ten pictures |
| `-Thermal` | Thermal pictures |

`annotations.json` is in COCO's format, with one category, `target`. Beside each picture a JSON file has more: the camera's position, heading, tilt and field of view, the conditions, and for every target in the picture:

- `box`: left, top, width and height in pixels, of the whole block, also where something hides it; `seen_box` only of what is in sight
- `visible`: how much of its top is in sight, from 0 to 1, and `through_fog` as for scans
- `shadow`: how much of it the sun doesn't reach, and `in_shadow` for more than half. Not there when the sun is down; through thick cloud there is hardly a shadow to see
- `distance` in metres, `where` it lies (`open`, `trees` or `building`), `lat` and `lng`

`annotations.json` leaves out targets of which less than a tenth is in sight, or less than 5% gets through the fog. Targets in the dark stay in.

On the laptop, 500 pictures took 10 seconds (49 a second), or 19 seconds with `-DatasetWeather`, after some 20 seconds of starting. In 500 clear pictures, the orange pixels found in each box agreed with `visible` (correlation 0.86). They are drawings: a detector trained on them alone will not do as well on real pictures, and the targets are plain blocks.

| | | |
|---|---|---|
| ![](../docs/images/eardstapa/dataset-clear.jpg) | ![](../docs/images/eardstapa/dataset-rain.jpg) | ![](../docs/images/eardstapa/dataset-fog.jpg) |

## Where a flight model would go

HARIS moves the vehicles, and Eardstapa only shows it. What it adds for the eye, leaning into bends and how fast the rotors turn, is all in `FAttitude` (`Attitude.h`): it takes the speed and turn rate each frame and gives back a lean and a rotor speed. Everything else asks it.

- **In HARIS**, the better place, as the swarm, the page and the scans then agree: replace how `HandFlightController.java` and `AgentVirtual.java` turn sticks and tasks into movement. Send `pitch` and `roll` with each vehicle in `/companion/update`, and have `FAttitude` use them instead of its guess.
- **Here**, only for show: give `FAttitude` a fuller model with the same `Follow`, `Lean` and `Spin`. It must not move the vehicle, or scans would no longer come from where HARIS says.

## Windermere

The second place, for `SeaAirLand/Windermere.json`: the lake at Bowness with Belle Isle, 40 to 179 m above the sea, with 17,143 trees and 639,668 triangles. Lakes are level: the middle of the heights measured within their outline, cut off at the edge of the place.

![The lake and Belle Isle](../docs/images/eardstapa/windermere-lake.jpg)
![Bowness, with the fells to the east](../docs/images/eardstapa/windermere-bowness.jpg)

## For Unreal's own Landscape later

`local-data/world/<name>/landscape/` has the same place for Unreal's own Landscape, which can carry painted layers and real grass. In Landscape mode choose *Import from File*:

- `height.png`: 2017 × 2017, a point a metre. Scale 100, 100, 100. Location -100800, -100800, 0.
- `grass.png`, `wood.png`, `road.png`, `track.png`, `water.png`: one painted layer each.

Unreal's axes: X is east, Y is **south**, Z is up, in centimetres from the centre of the place. A heading, clockwise from north, is a yaw of heading minus 90.

## Credits to show with any picture

- Map data © OpenStreetMap contributors (ODbL).
- Heights: Terrain Tiles on AWS. United Kingdom terrain data © Environment Agency copyright and/or database right 2015, under the Open Government Licence v3.
- Trees: Meta and World Resources Institute, Canopy Height Maps v2, imagery © 2016 Vantor (CC BY 4.0).

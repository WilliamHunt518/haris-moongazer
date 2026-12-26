# Eardstapa

**To start it all, double-click `unreal\start-eardstapa.bat`.** It makes the place and builds Eardstapa and HARIS if needed, starts HARIS on port 44120 in its own window, then Eardstapa, then the browser.
In the browser, load `SwarmPilot_Demo.json` to fly by hand (`SwarmPilot_FogAtDusk.json` for bad weather, `SwarmPilot_Boat.json` to drive a boat or a truck), or `Eardstapa_Test.json` or `Eardstapa_FogAtDusk.json` for scans.
To watch a flight again in 3D, open `recordings.html` in the browser and choose one: see [Recorded flights](../docs/recorded-flights.md).
For another HARIS, run `start-eardstapa.bat -Haris http://<address>:<port>`: it then starts none, and says so if that one has no companion support.

The name is Old English for "earth-stepper", one who walks the land.

The [3D companion](../docs/companion.md) in Unreal: it builds a real place, shows where every vehicle is, and answers each scan with a picture taken from the drone.

It draws the ground, trees, roads, water and buildings of any place on the map, at any hour, in fog, rain and cloud. You can watch from its own window, or fly a drone by hand in the browser through its live camera: from the nose, from behind, through a first-person camera or a cockpit, or straight down, in colour, thermal or night vision. It replays recorded flights, and makes labelled pictures for training detectors.

It needs Unreal 5.9 on the computer: there is no version yet that runs without it.

## Options

After `EardstapaEditor`'s usual `-game -windowed -ResX=1600 -ResY=900` (step 6 below). `start-eardstapa.bat` has some of them with a space: `-Haris <address>`, `-Follow UAV-1`, `-Thermal`, `-Width`, `-Height`, and `-NoBrowser`.

| Option | |
|---|---|
| `-Haris=http://<address>:44101` | The HARIS to connect to, if it isn't `http://localhost:44101` |
| `-Places=<folder>` | Where the places are, if not in `local-data/world` |
| `-Follow=UAV-1` | Follow this vehicle from the start |
| `-Distance=3` | How many metres behind it, instead of 15 |
| `-View=cockpit` | See it from there: `around`, `chase`, `cockpit`, `nose` or `down` |
| `-Thermal` | The window and every picture as from a thermal camera |
| `-MaxFps=60` | The window's frames a second while it is in front; 0 for no cap |
| `-BackFps=30` | And while another program is in front, such as the browser; 0 for as many as in front |
| `-NoView` | No 3D picture in the window, as when it is minimised. The cameras go on |
| `-NormalPriority` | Don't give way to other programs (Eardstapa asks for a little less than its share of the processor and the graphics card) |
| `-Noise= -Blur= -Distortion= -Vignette= -Exposure=` | The faults of the cameras, from 0 to 1, when the scenario doesn't say ([below](#like-a-real-camera)) |
| `-PathsInCameras` | The lines of a recorded flight show in the cameras' pictures too, not only in the window |
| `-Film=<folder>` | Write the window as numbered pictures, 30 for each second |
| `-Dataset=500` | Make labelled pictures and stop, without HARIS ([its options](#labelled-pictures-for-detectors)) |
| `-RenderOffscreen` | Unreal's own: no window, for tests |

## Keys

In the Eardstapa window:

| | |
|---|---|
| H | Show or hide the keys |
| Right mouse button, held | Look around; round the vehicle, when following one |
| Wheel | Move closer or away; zoom, in the views of P |
| W A S D, E Q | Move, up and down; with Shift, faster |
| Click, or Tab | Follow a vehicle, or the next one (Shift+Tab the one before) |
| P | The next view of the followed vehicle: `around`, `chase`, `cockpit`, `nose`, `down` |
| F | Stop following |

On the flying page in the browser, those that need Eardstapa ([the others](../docs/hand-flight.md)):

| | |
|---|---|
| P | The next camera: nose, from behind, cockpit, straight down |
| I | The next style: ordinary, thermal white-hot, thermal black-hot, night vision |
| Drag, wheel, double click | Turn the camera, zoom up to 8 times, look ahead again |
| L | Searchlight |
| C | Small pictures from the wingmen's cameras |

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

   The [options](#options) and [keys](#keys) are above.

## Another place

Open **Build a place** on the HARIS launch page, click anywhere on the map, name it and press Build: about half a minute later the place is there, with a scenario to fly it. Eardstapa builds it when that scenario loads, with nothing to restart. A place can also be 4, 10 or 20 km across at coarser detail, for a fast aircraft. [Places](../docs/places.md) has the command behind it, what a larger place leaves out, and what the data is like outside England.

## If something looks wrong

- The window should say "Connected to http://localhost:44101", then the scenario's name and number of targets. `This scenario has no terrain file` just after a scenario is loaded is harmless, if the place follows.
- The ground can be seen only from below: the triangles face the wrong way, `Mesh.add` in `make_world.py`.
- All is grey: the engine's `BasicShapeMaterial` no longer has a setting called `Color`, `Coloured` in `Place.cpp`. The trees are smooth eggs: `Content/Look` is missing.
- Scans are too dark or too light: the sun's intensity in `ACompanion::SetWeather`.
- For frames a second, type `stat fps` in the console, opened with the key left of 1.

### What the cameras cost

On the laptop (RTX A2000 8 GB), Southampton Common, the window at 1600 x 900, measured on 26 December 2026 as the load of the graphics card. A large camera is 960 x 540 and a small one 480 x 270, 5 pictures a second.

| | As it was, no cap | Window in front (60) | Browser in front (30) | `-NoView` |
|---|---|---|---|---|
| Window alone | 98%, 77 a second | 58% | 38% | |
| + 1 large | 97%, 68 | 70% | 40% | |
| + 1 large, 4 small | 97%, 60 | 83% | 44% | 38% |
| + 1 large, 5 small | | 84% | 47% | |
| + 2 large, 3 small | 97%, 56 | 94% | 54% | |

The percentages are of what the card gives at that moment: it slows its clock when there is little to do. One picture takes about 6 ms of the card for a large camera and 4 to 5 ms for a small one: most of it, the shapes and the shadows, is the same however small the picture. Memory hardly changes (about 2.4 GB in all).

## How fast it is

On a laptop with an NVIDIA RTX A2000 (8 GB), the window at 1600 x 900. The slowest 1% is what a stutter looks like.

| | Frames a second | Slowest 1% |
|---|---|---|
| Following a drone over the Common | 77 | 62 |
| Windermere | 96 | 76 |
| Ambleside, a place built from the map | 88 | 77 |
| With the live camera of one drone, any view or style (960 x 540, 20 pictures a second) | 60 to 68 | 42 to 54 |
| Flying the helicopter, from its cockpit or from behind | 63 | 46 to 48 |
| Driving the boat or the truck on Windermere, from the seat or from behind, tested without a window | 89 to 90 | 59 to 65 |
| [Camera wall](#the-camera-wall) with 4 vehicles | 68 | 51 |
| Camera wall with 9 vehicles | 55 to 57 | 44 to 47 |
| Camera wall with 9 vehicles, one of them flown by hand | 50 to 52 | 42 to 45 |

A quick scan holds up the picture for about 55 ms and a sharp one for 85 to 95 ms. The flying page shows what the camera saw about 0.25 s before. After a drag with the mouse the picture starts to turn in 0.2 s and is there in 0.32 s. On a poor video link it is 0.7 s behind.

## What is in it

| File | |
|---|---|
| `Companion.cpp` | Talks to HARIS, moves the vehicles, takes the scans |
| `Manners.cpp` | Leaves room for the browser: the caps and the priority |
| `LiveCamera.cpp` | The views from the vehicles: 20 pictures a second for one that is flown by hand, 5 for the small ones |
| `Place.cpp` | Builds the place from `place.bin` |
| `Viewer.cpp` | The mouse and keys of the window, and the help line |
| `Film.cpp` | Writes the window as numbered pictures |
| `Helicopter.cpp` | The crewed helicopter, its cockpit and the dials in it |
| `Driven.cpp`, `Wake.cpp` | The boat and the truck that someone drives, inside and out, and the foam behind the boat |
| `Vehicle.cpp`, `Attitude.cpp`, `Parts.cpp` | A quadcopter, truck or boat, put together from plain shapes, and how it leans |
| `Seat.cpp`, `Cockpit.cpp` | Where the eye is in each view, and the cockpit of a vehicle that has one |
| `Optics.cpp` | The faults of a real camera |
| `Trails.cpp` | The ways of a recorded flight as lines in the air |
| `Dataset.cpp` | Labelled pictures for detectors |
| `Content/Look` | Four trees, and the materials of grass and woodland floor, road, track, water, walls, roofs, leaves and bark, and the clouds and rain |
| `Tools/make_look.py` | Makes `Content/Look`, from nothing but what ships with the engine |

The place is built when a scenario with it loads, so there is no map to edit in the Unreal editor.

The ground, roads and water cast no shadows, which would cost 8 frames a second: a bare hill doesn't shade the valley behind it, though the trees and houses on it do.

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

In England the buildings' heights, and whether a roof is flat or has a ridge and which way it runs, are measured from the Environment Agency's laser survey when the place is built ([Places](../docs/places.md#how-good-it-is)). Where the survey has nothing, and for places built before 26 December 2026, they are guesses from the outlines: the height goes by the size of the outline. Those up to 400 square metres have a pitched roof if the outline nearly fills a rectangle, with the ridge lengthways or, in a terrace, from one neighbour to the other; the rest have flat roofs. Brick, render, tiles and windows are made up, the same each time, and most houses of a terrace are alike.

## Light and weather

![Fog and rain at dusk](../docs/images/eardstapa/weather-dusk-fog.jpg)

A scenario's `conditions` ([the companion's page](../docs/companion.md#light-and-weather)) show in the window, the live cameras and the scans alike. `ACompanion::SetWeather` draws them:

- **`hour`**: the sun stands where it does at the place's latitude on 21 March or 23 September, by the sun's own clock: highest at 12, rising at 6 and setting at 18. British Summer Time and the longitude are left out. After sunset a moon, always in the south, gives just enough light to fly by, and the cameras open up a little. Without an hour, the sun stands a little after noon.
- **`fog`**: with 1, things are lost from sight at some 60 m.
- **`rain`**: streaks before the camera, and darker, shinier ground with puddles on roads and tracks.
- **`cloud`**: covers the sky, and dims and softens the sun.

Fog, rain and cloud together made no difference to the speed. Try `Eardstapa_FogAtDusk.json`. Pictures of noon, foggy dusk and night from one place are in `docs/images/eardstapa` (`weather-`).

## Thermal camera

`-Thermal` (also of `start-eardstapa.bat`) makes the window, the live cameras and the scans white-hot infrared pictures: warm things are bright. While flying a drone by hand, the I key switches its live camera to thermal and back; the rest stays in colour.

With wingmen, the C key adds small pictures from their cameras (480 x 270, 5 a second each). Each picture is drawn with a frame of its own and the drone that is flown goes first, so its picture keeps its 20 a second. A typical frame was 77 a second with no camera on, 66 with one and 61 with three, measured without a window on the screen (`-RenderOffscreen`).

![The flying page with the cameras of two wingmen](../docs/images/eardstapa/flying-page-wingmen.jpg)

![The flying page with the thermal camera](../docs/images/eardstapa/flying-page-thermal.jpg)

![A thermal picture by day](../docs/images/eardstapa/thermal-day.jpg)

![Straight down by day: grass, trees and a road](../docs/images/eardstapa/thermal-down.jpg)

**The temperatures are stand-ins, not physics.** Each kind of thing has one for night and one for a sunny noon, in `HEAT` in `Tools/make_look.py`: targets and vehicles always the warmest, roads and roofs warmer than grass by day, tree crowns a little cooler than grass by day, and water the coldest by day. After dark, ground and roofs that face the sky cool more than walls and trees. Sides towards the sun and dark surfaces are a little warmer by day. Nothing heats up or cools down, shadows are not in it, rain doesn't show, and all targets are equally warm, real or not. Fog hides less than in an ordinary picture, by a guess. `visible` and `through_fog` are worked out as for an ordinary picture.

With one thermal live camera on, a typical frame was 57 a second, the average 50 and the slowest 1% 35. It costs nothing while no thermal camera is on.

## Like a real camera

Scans and live views have some of the faults of a small camera: noise that grows in the dark, blur when the drone moves or turns, dark corners, slightly bent lines, and in live views an exposure that takes a moment to settle. The window has none of them. A scenario sets each from 0 to 1 with its [`camera` block](../docs/companion.md#light-and-weather); `-Noise=`, `-Blur=`, `-Distortion=`, `-Vignette=` and `-Exposure=` (0.5) do the same for a scenario that says nothing.

At night drones show a red light on the left, a green one on the right and a white one behind. The L key on the flying page puts a searchlight under the drone.

![Flying at night with the searchlight on](../docs/images/eardstapa/night-searchlight.jpg)

## Cameras and styles

The flying page can look from four places (P) and in four styles (I). The Eardstapa window has the same places for the vehicle it follows: P steps from circling round it to `chase`, `cockpit`, `nose` and `down`, and `-View=cockpit` starts there.

| | |
|---|---|
| ![](../docs/images/eardstapa/view-chase.jpg) `chase` glides after the vehicle and keeps clear of walls and trees | ![](../docs/images/eardstapa/view-cockpit-wingmen.jpg) `cockpit`, as it looked until 26 December: a drone now has a first-person camera there (below) |
| ![](../docs/images/eardstapa/style-thermal-black.jpg) `thermal-black`: warm things are dark | ![](../docs/images/eardstapa/style-night.jpg) `night`: night vision, here with the searchlight on |

![](../docs/images/eardstapa/drone-first-person.jpg)

On a drone `cockpit` is a first-person camera on the front of its frame: there is no cockpit, the picture tips and rolls with the drone, and the blur of the front rotors is in its upper corners. The helicopter, the boat and the truck have a cockpit with frames and dials.

Drag on the page's picture to turn the camera, and turn the wheel to zoom. In the cockpit that turns the pilot's head, up to 120 degrees to either side: the canopy stays where it is, the heading tape still shows which way the drone points, and the horizon goes with the head. From behind, the camera swings round the drone. The one that looks straight down can look up to 50 degrees ahead. Each view keeps the way it was turned.

| | |
|---|---|
| ![](../docs/images/eardstapa/view-cockpit-look-right.jpg) Looking across at a wingman | ![](../docs/images/eardstapa/view-zoom.jpg) Zoomed in 8 times on a drone 211 m away |

In `chase` and `cockpit` the page puts green brackets round wingmen. On the laptop (RTX A2000) every place and style gives about 20 pictures and 62 to 68 frames a second, with the window at 1600 x 900.

`Seat.cpp` decides where the eye is, for cameras and window alike. `Cockpit.cpp` is the cockpit of the helicopter, the boat and the truck.

## The helicopter

With `SwarmPilot_Helicopter.json`, the vehicle that you fly by hand is a crewed light helicopter, 12 m long, and its wingmen are drones. It is a quadcopter again as soon as you hand it back. Any scenario can ask for it (see [Hand flight](../docs/hand-flight.md)).

![The helicopter from behind](../docs/images/eardstapa/helicopter-chase.jpg)

| | |
|---|---|
| ![](../docs/images/eardstapa/helicopter-cockpit.jpg) The pilot sits on the right. Two wingmen are ahead | ![](../docs/images/eardstapa/helicopter-cockpit-night.jpg) At night the dials are dimmed |

The dials work. From the right: speed in m/s (once round is 30), height above the ground in metres (once round is 100), and heading, with a needle that points north. On the left is a map with a green dot for each wingman: ahead is up, the ring is 25 m away, and a wingman further off than about 40 m stays at the edge. Drag down to look at the panel.

Each wingman has a small green light on its back. In thermal pictures the engine, the exhausts and the rotor head are warm. Only the look changes: HARIS moves the helicopter just as it moves a drone. It is not solid either: when a scan works out which targets can be seen, the helicopter is never in the way. Nobody is drawn in the seats.

## Driving a boat or a truck

In `SwarmPilot_Boat.json`, on Windermere, take `BOAT-10` to drive a rescue boat or `UGV-11` to drive a pickup (see [Hand flight](../docs/hand-flight.md#boats-and-ground-vehicles)). Their wingmen are drones, 30 m up. Boats and trucks that nobody drives look as before.

| | |
|---|---|
| ![](../docs/images/eardstapa/boat-cockpit.jpg) At the wheel of the boat | ![](../docs/images/eardstapa/boat-chase.jpg) From behind, looking up at the two drones |
| ![](../docs/images/eardstapa/truck-cockpit.jpg) In the truck, on the right | ![](../docs/images/eardstapa/truck-chase.jpg) The truck from behind |

The panel is the helicopter's without the height: wingmen, heading and speed, where once round is 15 m/s. Drag up to see the drones overhead, through the truck's glass roof, and down for the wheel, which turns as you steer. With `Places: ahead` the drones are easiest to see. In the boat scenario they start some 300 m away and need most of a minute to arrive.

The boat floats at the lake's level and leaves foam behind it. Trucks tilt with the slope, driven or not. When a wall is close behind, the camera that follows climbs over it. At night the truck has headlights, and in thermal pictures the engines are the warmest part. HARIS stops the boat at the shore and the truck at houses and water, but not at trees. Nobody is drawn at the wheel.

## The camera wall

`cameras.html` on HARIS shows up to nine vehicles at once ([more](../docs/companion.md#the-camera-wall)).

![Four vehicles with different views and styles](../docs/images/eardstapa/camera-wall.jpg)

| Pictures | Size | Each arrives |
|---|---|---|
| 1 | 960 x 540 | 20 times a second |
| 4 or 9 | 480 x 270 | 5 times a second |
| 9, one of them flown by hand | 480 x 270, and 960 x 540 for the one that is flown | About 4 times a second; the pilot still gets 20, of which the wall shows about 6 |

Eardstapa draws at most one camera in each frame of its window. So all the cameras together can't have more pictures a second than the window has frames, about 50 on this laptop. The one that is flown goes first, and the others share what is left evenly.

A vehicle has one camera. Two pictures of the same vehicle on the wall show the same view, whatever is chosen for each.

## Recorded flights

[Recorded flights](../docs/recorded-flights.md) play in the window like a mission, with the whole way of each vehicle as a thin line in the air, a colour for each. The window follows the vehicle chosen on that page, until you choose another one, move or press F.

![A recorded flight with the ways of both drones](../docs/images/eardstapa/replay.jpg)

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

![Ambleside, built from a point on the map](../docs/images/eardstapa/ambleside-wide.jpg)

## What is still rough

- **Targets are plain blocks.** What they should look like is not decided.
- **Buildings are guesses** from their outlines: no real heights, fronts or gardens. In a town centre they look alike.
- **The world is empty and always in leaf.** No cars, animals, fences, walls, bridges or power lines, and no winter.
- **A place ends after 1 km** each way from its middle, with nothing beyond.
- **Thermal pictures are stand-ins**, not physics. Night vision is only a look as well.
- **The helicopter, the boat and the truck are made of simple shapes**, and inside they have only what the pilot or driver needs.
- **How the drones lean is for the eye**: HARIS moves them simply.
- **The window's own mouse and keys** have had little testing by a person; the flying page is tested with made-up mouse and keys.
- **No sound.** And sunset, when sun and moon are both lit, hasn't been measured for speed.

## For Unreal's own Landscape later

`local-data/world/<name>/landscape/` has the same place for Unreal's own Landscape, which can carry painted layers and real grass. In Landscape mode choose *Import from File*:

- `height.png`: 2017 × 2017, a point a metre. Scale 100, 100, 100. Location -100800, -100800, 0.
- `grass.png`, `wood.png`, `road.png`, `track.png`, `water.png`: one painted layer each.

Unreal's axes: X is east, Y is **south**, Z is up, in centimetres from the centre of the place. A heading, clockwise from north, is a yaw of heading minus 90.

## Credits to show with any picture

- Map data © OpenStreetMap contributors (ODbL).
- Heights: Terrain Tiles on AWS. United Kingdom terrain data © Environment Agency copyright and/or database right 2015, under the Open Government Licence v3.
- Trees: Meta and World Resources Institute, Canopy Height Maps v2, imagery © 2016 Vantor (CC BY 4.0).
- Building heights, where they were measured: LIDAR Composite First Return DSM 1m © Environment Agency copyright and/or database right 2022, under the Open Government Licence v3.

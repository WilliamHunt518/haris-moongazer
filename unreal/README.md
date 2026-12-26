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
| `-MaxFps=30` | The frames a second of the window and all else; 0 for no cap |
| `-BackFps=` | Another number while another program is in front, such as the browser |
| `-CameraFps=30` | The pictures a second of a large camera |
| `-Without=trees` | Leaves out `ground`, `trees`, `buildings` or `roads`, to see what each costs |
| `-NoPrediction` | When flying from the window, wait for HARIS instead of [showing the pilot's own movement at once](#from-a-key-to-the-picture) |
| `-Free` | Start with the free view instead of [the cameras](#the-window) |
| `-Shots=<folder>` | A picture of the window every 3 seconds, whatever it shows |
| `-Minimised` | Start with the window minimised |
| `-NoView` | No 3D picture in the window even when it can be seen. The cameras go on |
| `-NormalPriority` | Don't give way to other programs (Eardstapa asks for a little less than its share of the processor and the graphics card) |
| `-Noise= -Blur= -Distortion= -Vignette= -Exposure=` | The faults of the cameras, from 0 to 1, when the scenario doesn't say ([below](#like-a-real-camera)) |
| `-PathsInCameras` | The lines of a recorded flight show in the cameras' pictures too, not only in the window |
| `-Film=<folder>` | Write the window as numbered pictures, 30 for each second. Shows the free view, or with `-Panels` the cameras |
| `-Dataset=500` | Make labelled pictures and stop, without HARIS ([its options](#labelled-pictures-for-detectors)) |
| `-RenderOffscreen` | Unreal's own: no window, for tests |

## The window

While a page of HARIS shows live cameras, the window shows the same pictures, straight from the graphics card: one large, the others beside and below it, a map, and the figures of the vehicle in the large one. That is the pilot's camera while somebody flies; click another to make it the large one. V switches to the free view, a scene of its own to look around in, and back. While no camera is wanted, the free view is there anyway.

![The window with the cameras](../docs/images/eardstapa/window-panels.jpg)

They come before the noise and the compression, so they are a little cleaner than on the pages.

### Flying from the window

Click a vehicle on the map, or make its camera the large one, and press F or Enter. In the free view: click the vehicle or Tab to it, then Enter. The pilot's camera becomes the large picture, with "You are flying UAV-3" above it, and with heading, horizon, speed and height over the nose and cockpit views (the jet's cockpit has its own). No browser is needed for it.

![Flying from the window](../docs/images/eardstapa/window-flying.jpg)

| | |
|---|---|
| W A S D, or arrows | Move (a jet: W S throttle, A D bank; a boat or truck: W S drive) |
| Q E | Turn, bank or steer |
| R F, or Page Up and Down | Climb and descend |
| T G; drag, wheel, double click on the large picture | Tilt; turn the camera, zoom, look ahead again |
| P, I, M | The next camera; the next style; the same camera in a second style |
| L | Searchlight |
| 0 to 3, B, C | Wingmen; the next places for them (V on the page); their cameras |
| Click on another vehicle, Enter | Hand this one back and take that one |
| V | The free view. The vehicle stops and hovers meanwhile |
| Esc | Hand back |

A gamepad works like a drone's remote: left stick climbs and turns, right stick moves. A, B, X and Y are P, I, M and L. The shoulder buttons tilt, the cross up and down changes the number of wingmen and right their places, Menu takes and View hands back.

It asks HARIS for the same as the flying page does ([how](../docs/hand-flight.md)), so the same rules hold: one flight at a time, and when somebody else has it, the window says what HARIS answers.

#### From a key to the picture

HARIS moves the vehicles, and its news takes about 0.3 s to come back. So the window works out from the keys, by HARIS's own rules, where the vehicle will be, and shows that at once. It compares each news from HARIS with what it showed for that moment and eases the difference away, so the two never drift apart. HARIS stays the truth.

| Turn key to a picture that turns, middle of 14 tries (least to most) | At once | `-NoPrediction` |
|---|---|---|
| Drone | 68 ms (67 to 68) | 351 ms (268 to 468) |
| Jet, from its cockpit, which tilts first | 102 ms (101 to 155) | 319 ms (268 to 435) |
| Jet, from its nose, which has to turn | 301 ms (268 to 335) | 501 ms (434 to 562) |

- **How far off it is:** a turning drone up to 6° for a moment, a jet at 90 m/s up to 1.3 m. Neither jumped.
- **At a shore** only HARIS knows that a boat can't go on. The boat goes 2 to 3 m too far, once, and eases back. The height limits are known beforehand, and nothing shows there.
- **Wingmen** are drawn as far ahead as the pilot, or the formation would look wrong. For a drone at 10 m/s that is about 3 m.
- **Scans** and what they report come from where HARIS has everybody. A live picture reports where it was drawn from, so that the names on the flying page stay on the vehicles.
- **Flying from the page** is as before: about 0.3 s.

This has been tested only with simulated input, inside Eardstapa: `-Fingers=14:Tab:0.1,15:Enter:0.1,18:W:9` presses each key after so many seconds and for so long. `Panels.h` says how to move the mouse and the sticks.

## Keys

In the Eardstapa window while nobody flies from it, those from the right mouse button on in the free view only:

| | |
|---|---|
| H | Show or hide the keys, also while flying |
| F or Enter | Fly the vehicle of the large camera, or the one clicked on the map |
| Click on a small camera | Make it the large one |
| V | The cameras, or the free view |
| Right mouse button, held | Look around; round the vehicle, when following one |
| Wheel | Move closer or away; zoom, in the views of P |
| W A S D, E Q | Move, up and down; with Shift, faster |
| Click, or Tab | Follow a vehicle, or the next one (Shift+Tab the one before) |
| P | The next view of the followed vehicle: `around`, `chase`, `cockpit` (for a drone the help line says first person), `nose`, `down` |
| F | Stop following |
| Enter | Fly the followed vehicle |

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

On the laptop (RTX A2000 8 GB), Southampton Common, the window at 1600 x 900, measured on 26 December 2026 as the load of the graphics card. A large camera is 960 x 540 with 30 pictures a second, a small one 480 x 270 with 6 to 10. All at 30 frames a second, except the first column.

| | As it was, no cap | Window in front | Behind another window | Minimised | `-NoView` |
|---|---|---|---|---|---|
| Window alone | 98%, 77 a second | 39% | 18% | 10% | 7% |
| + 1 large | 97%, 68 | 45% | | | 38% |
| + 1 large, 4 small | 97%, 60 | 53 to 59% | 39% | 36% | 42% |
| + 1 large, 5 small | | 58% | | | |
| + 2 large, 3 small | 97%, 56 | 78% | | | |

The percentages are of what the card gives at that moment: it slows its clock when there is little to do, so small ones look larger than they are. The window isn't drawn while nobody can see it, because it is minimised or lies wholly behind others. Any part of it that shows is enough to have it drawn.

Those were measured with the free view in the window. [The cameras in the window](#the-window) take less, as no scene is drawn for the window itself:

| | Free view | The cameras |
|---|---|---|
| 1 large | 45% | 39% |
| 1 large, 4 small | 55% | 44% |
| 2 large, 3 small | 75% | 50% |

A second and a third style of the same camera, such as a small thermal picture beside the main one, come from the same drawing: they made no difference to the graphics card that could be measured (45% with none, 47 to 48% with one, two or three). Another view, or another vehicle, is a drawing of its own.

The processor makes the pictures: 14 to 16 ms of one core for a large one and 4 ms for a small one. A large camera takes a little under half a core, and each small one about a thirtieth. Memory of the card hardly changes (about 2.4 GB in all).

## How fast it is

On a laptop with an NVIDIA RTX A2000 (8 GB), the window at 1600 x 900, with no cap (`-MaxFps=0`). Measured before 26 December, when a large camera had 20 pictures a second. The slowest 1% is what a stutter looks like.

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

A quick scan holds up the picture for about 55 ms and a sharp one for 85 to 95 ms. A picture leaves for HARIS about 0.05 s after it was drawn. Measured with the earlier cameras, which took 0.05 to 0.1 s longer: the flying page showed what the camera saw about 0.25 s before. After a drag with the mouse the picture starts to turn in 0.2 s and is there in 0.32 s. On a poor video link it is 0.7 s behind.

## What is in it

| File | |
|---|---|
| `Companion.cpp` | Talks to HARIS, moves the vehicles, takes the scans |
| `Manners.cpp` | Leaves room for the browser: the caps and the priority |
| `LiveCamera.cpp` | The views from the vehicles: 30 pictures a second for a large one, 5 to 10 for the small ones |
| `Develop.cpp` | Makes the pictures of a camera: style, noise, compression, and what a weak link does to them |
| `Mast.cpp` | The camera on a mast at the hub |
| `Place.cpp` | Builds the place from `place.bin` |
| `Panels.cpp` | The window while cameras are on: their pictures, a map and figures |
| `Flying.cpp` | Flying from the window: keys, mouse and gamepad, and what is asked of HARIS |
| `Foresight.cpp` | Shows the pilot's own movement at once and keeps it with HARIS |
| `Handling.cpp` | How a flown vehicle answers the sticks: HARIS's rules again |
| `Viewer.cpp` | The free view of the window: its mouse and keys, and the help line |
| `Film.cpp` | Writes the window as numbered pictures |
| `Jet.cpp` | The crewed jet, its cockpit and head-up display, and its uncrewed wingman |
| `Clock.cpp` | Which moment is shown, so that vehicles move evenly between the news from HARIS |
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

With wingmen, the C key adds small pictures from their cameras (480 x 270, 5 to 10 a second each).

![The flying page with the cameras of two wingmen](../docs/images/eardstapa/flying-page-wingmen.jpg)

![The flying page with the thermal camera](../docs/images/eardstapa/flying-page-thermal.jpg)

![A thermal picture by day](../docs/images/eardstapa/thermal-day.jpg)

![Straight down by day: grass, trees and a road](../docs/images/eardstapa/thermal-down.jpg)

**The temperatures are stand-ins, not physics.** Each kind of thing has one for night and one for a sunny noon, in `HEAT` in `Tools/make_look.py`: targets and vehicles always the warmest, roads and roofs warmer than grass by day, tree crowns a little cooler than grass by day, and water the coldest by day. After dark, ground and roofs that face the sky cool more than walls and trees. Sides towards the sun and dark surfaces are a little warmer by day. Nothing heats up or cools down, shadows are not in it, rain doesn't show, and all targets are equally warm, real or not. The sky goes from grey at the horizon to nearly black overhead (the other way round when black is hot); clouds don't show in it. Fog hides less than in an ordinary picture, by a guess. `visible` and `through_fog` are worked out as for an ordinary picture.

## Like a real camera

Scans and live views have some of the faults of a small camera: noise that grows in the dark, blur when the drone moves or turns, dark corners, slightly bent lines, and in live views an exposure that takes a moment to settle. The window has none of them. A scenario sets each from 0 to 1 with its [`camera` block](../docs/companion.md#light-and-weather); `-Noise=`, `-Blur=`, `-Distortion=`, `-Vignette=` and `-Exposure=` (0.5) do the same for a scenario that says nothing.

Live views are made like a video feed, not like a game:

- **A shutter.** Each picture is blurred only by what moved while its shutter was open: 1/100 s by day and up to 1/30 s at dusk, with `Blur` at 0.5. Nothing of an earlier picture is mixed in, so there are no trails, and nothing is smoothed between pictures.
- **A steady clock.** 30 pictures a second, 32 to 34 ms apart.
- **A rolling shutter.** The rows are read out one after another in 1/50 s, so in a fast turn upright things lean.
- **Noise** that is finer by day and coarser and stronger in the dark.
- **Compression.** Blocks that hardly changed are kept from the picture before, and a picture that moves a lot is compressed harder, so it gets softer and blockier.

| | |
|---|---|
| ![](../docs/images/eardstapa/feed-yaw.jpg) A fast turn by day | ![](../docs/images/eardstapa/feed-dusk-yaw.jpg) The same at dusk |

![Hovering, by day and at dusk](../docs/images/eardstapa/feed-hover.jpg)

HARIS can ask for a poorer picture, as over a weak video link ([more](../docs/companion.md)). It then has less detail, more blocks and fewer pictures a second, and at the lowest levels pieces go missing or it stands still for a moment. Measured while hovering, 960 x 540:

| Quality | Bytes a picture | Pictures a second, as asked in the test |
|---|---|---|
| 1 | 48,000 | 30 |
| 0.6 | 18,000 | 13 |
| 0.3 | 10,000 | 7 |
| 0.1 | 5,000 | 4 |

![Quality 1, 0.6, 0.3 and 0.1, hovering and in a turn](../docs/images/eardstapa/feed-quality.jpg)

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

In `chase` and `cockpit` the page puts green brackets round wingmen. 
`Seat.cpp` decides where the eye is, for cameras and window alike. `Cockpit.cpp` is the cockpit of the helicopter, the jet, the boat and the truck.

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

## The jet

`SwarmPilot_Jet.json` has a crewed jet, 12 m long, and three uncrewed ones of 8 m as its wingmen (`"model"` `jet` and `jet-drone`), over the Lake District. [Build that place once](../docs/hand-flight.md#a-jet); without it the ground is flat and empty.

| | |
|---|---|
| ![](../docs/images/eardstapa/jet-cockpit.jpg) From the cockpit, in a bend. Two wingmen are ahead on the right, small at over 130 m | ![](../docs/images/eardstapa/jet-chase.jpg) From behind |

- **Cockpit**: the picture banks and pitches all the way with the jet. The glass over the panel shows speed (m/s), height (m above the ground) and heading, and lines at every 5 degrees that lie on the world outside: the long one is the horizon. The small ring is where the jet goes. In the panel, once round is 180 m/s and 1000 m, and the edge of the map is 200 m away.
- **From behind**: further back than for the others, and it leans a little into a bend.
- **Bank**: `roll` when HARIS sends it, for the jet that somebody flies. The others bank as far as their bend asks for.
- **Heat**: the end of the engine is the hottest thing there is, with a trail of warm air behind it that only thermal pictures show.
- **Height**: HARIS counts it from the ground right below. A jet would jump over every bump, so it is drawn at that height above the average of the 480 m around it, and never lower than 25 m above the ground.
- **Movement**: at 160 m/s the pictures are 4.9 m apart. In 1080 of them, each step was between 4.1 and 5.5 m. Seen from the jet, its wingmen shook by less than 0.02 degrees from picture to picture, on average (root mean square).

Beyond the edge of the place the ground goes on to the horizon as a plain in the place's average colour, for everything that flies.

### Over a large place

Places larger than 2 km have fewer posts and trees. Eardstapa then draws each stand-in for a piece of wood as eight trees, and the air is clearer, so that one can see across.

| | |
|---|---|
| ![](../docs/images/eardstapa/lakes-jet-low.jpg) 40 m above the Lake District, 20 km across | ![](../docs/images/eardstapa/lakes-jet-high.jpg) 1000 m above it |

Measured in the free view from behind the jet, at 1600 x 900 and 160 m/s, without the cap of 30 frames a second:

| | 40 m up | 1000 m up |
|---|---|---|
| Everything | 115 frames a second, 8.1 ms | 86 frames a second, 11.0 ms |
| The ground's share | 2.5 ms | 1.7 ms |
| The trees' share | 1.5 ms | 4.3 ms |
| The buildings' share | 0.8 ms | 0.2 ms |
| The roads' share | too little to measure | too little to measure |

The times are the graphics card's for one frame; a share is what is saved without that part (`-Without=ground`, `trees`, `buildings` or `roads`).

## The camera wall

`cameras.html` on HARIS shows up to nine vehicles at once ([more](../docs/companion.md#the-camera-wall)).

![Four vehicles with different views and styles](../docs/images/eardstapa/camera-wall.jpg)

One picture is 960 x 540 and comes 30 times a second. Several are 480 x 270, and share about 24 pictures a second: 6 each for four. The one that is flown by hand stays large, at 30. When there is more to draw than time for it, all of them get slower alike.

A vehicle can have several cameras at once, each with a view and a style of its own. Those that look the same way share one drawing ([what it costs](#what-the-cameras-cost)).

## The hub's camera

`hub.html` on HARIS ([more](../docs/companion.md#the-hub-screen)) shows what a camera on a mast at the hub sees. `Mast.cpp` turns it to one vehicle after another, at most 60 degrees a second, and keeps each in the middle: after half a turn it is there within 3 s, and doesn't swing past. HARIS asks for a mast of 6 m. Among trees that would show leaves, so there it is pulled out until it looks over those within 25 m, to 30 m at most: 17 m on Southampton Common. Trees and buildings further off can still hide a drone. Its lens zooms up to 30 times, and zooms out while the camera turns, so that one sees where it is going. A drone 420 to 470 m away, flown sideways, in circles and away by hand, stayed within 20 pixels of the middle at 30 times.

![The hub screen](../docs/images/eardstapa/hub-screen.jpg)

With two small feeds beside it the window keeps its 30 frames a second.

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

HARIS moves the vehicles, and Eardstapa only shows it. `Handling.cpp` has the same rules once more, to show [the pilot's own movement at once](#from-a-key-to-the-picture). What it adds for the eye, leaning into bends and how fast the rotors turn, is all in `FAttitude` (`Attitude.h`): it takes the speed and turn rate each frame and gives back a lean and a rotor speed. Everything else asks it.

- **In HARIS**, the better place, as the swarm, the page and the scans then agree: replace how `HandFlightController.java` and `AgentVirtual.java` turn sticks and tasks into movement. Send `pitch` and `roll` with each vehicle in `/companion/update`, and have `FAttitude` use them instead of its guess. Then put the same model into `Handling::Step`; until that is done, `FForesight` pulls what is shown back to HARIS, or use `-NoPrediction`.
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
- **The window's own mouse and keys** have had little testing by a person, and flying from it none; the flying page is tested with made-up mouse and keys.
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

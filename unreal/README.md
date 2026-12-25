# Eardstapa

The name is Old English for "earth-stepper", one who walks the land.

The [3D companion](../docs/companion.md) in Unreal: it builds a real place, shows where every vehicle is, and answers each scan with a picture taken from the drone.

> **It compiles and runs.** First built on 25 December 2026 with Unreal 5.9 and Visual Studio Build Tools 2022 (MSVC 14.44.35230, Windows SDK 10.0.22621), without the Visual Studio editor's C++ parts. On a laptop with an NVIDIA RTX A2000 (8 GB), Southampton Common ran at 67 frames a second from the starting view in a 1600 x 900 window, with Unreal drawing at 83% of that size. Following a drone across it for a minute gave 78, and 70 at 1920 x 1080. A quick scan held up the picture for about 60 ms and a sharp one for about 80 to 110 ms. With the live camera of one drone on (960 x 540, 20 pictures a second), a typical frame took as long as without it, but the average fell from 68 to 62 frames a second and the slowest 1% from 61 to 44. Other places haven't been measured.

## The first day

You need Windows, an NVIDIA or AMD graphics card, and about 100 GB of free disk space.

1. **Install Unreal Engine 5.9** from the Epic Games Launcher. You accept Epic's licence there. In the options, keep *Engine Source* and *Templates & Feature Packs*. If the launcher offers only *Core Components*, update the launcher first.
2. **Install Visual Studio 2026** (or 2022, version 17.14 or newer) with *Desktop development with C++* and *Game development with C++*, including the Unreal Engine installer component.
3. **Make the place.** This downloads about 3 MB:

   ```
   pip install -r tools/world/requirements.txt
   python tools/world/make_world.py server/web/terrain/Common.geojson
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

   Add `-Haris=http://<address>:44101` if HARIS runs on another machine, or `-Places=<folder>` if the places are elsewhere. Fly around with W A S D, E and Q, and the mouse, or add `-Follow=UAV-1` to look at that vehicle from behind.

## What to check, in this order

1. The window says "Connected to http://localhost:44101", then the scenario's name and number of targets.
2. The hills, roads, houses and trees look like the browser's sketch of the same place (`SwarmPilot_Demo.json`, then **Fly**). If the ground can be seen only from below, the triangles face the wrong way: `Mesh.add` in `make_world.py`.
3. Things have colours. If all is grey, the engine's `BasicShapeMaterial` no longer has a setting called `Color`: `Coloured` in `Place.cpp`.
4. The drones move where the map says, and point the way they fly.
5. A scan arrives in View Scans, marked "Simulated camera", with the target in the middle. If it is too dark or too light, change the sun's intensity in `ACompanion::MakeLight`.
6. **The number that decides whether to go on:** frames a second (`stat fps` in the console, opened with the key left of 1), and how long a scan holds up the picture.

## What is in it

| File | |
|---|---|
| `Companion.cpp` | Talks to HARIS, moves the vehicles, takes the scans |
| `LiveCamera.cpp` | The view from a drone that is flown by hand, 20 pictures a second |
| `Place.cpp` | Builds the place from `place.bin` |
| `Vehicle.cpp` | A drone, truck or boat from plain shapes |

The place is built when the program starts, so there is no map to edit yet. It is coloured shapes, not grass and brick.

Targets are plain blocks, orange for real ones and grey for false ones. What they should look like is still to be decided.

Not there yet: weather, time of day, and real materials.

## For real grass and tarmac later

`local-data/world/<name>/landscape/` has the same place for Unreal's own Landscape, which can carry real materials. In Landscape mode choose *Import from File*:

- `height.png`: 2017 × 2017, a point a metre. Scale 100, 100, 100. Location -100800, -100800, 0.
- `grass.png`, `wood.png`, `road.png`, `track.png`, `water.png`: one painted layer each.

Unreal's axes: X is east, Y is **south**, Z is up, in centimetres from the centre of the place. A heading, clockwise from north, is a yaw of heading minus 90.

## Credits to show with any picture

- Map data © OpenStreetMap contributors (ODbL).
- Heights: Terrain Tiles on AWS. United Kingdom terrain data © Environment Agency copyright and/or database right 2015, under the Open Government Licence v3.
- Trees: Meta and World Resources Institute, Canopy Height Maps v2, imagery © 2016 Vantor (CC BY 4.0).

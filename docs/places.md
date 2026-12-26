# Places

A place is a square of the real world, 2 km across unless you ask for more, for [Eardstapa, the 3D companion](companion.md): its hills, trees, roads, buildings and water, built from open data. Southampton Common and Windermere come with the scenarios that use them. Any other can be built from a point on the map, in about half a minute.

## From the map

On the computer that HARIS runs on, open **Build a place** on the launch page (`places.html`).

1. Click the map where the middle should be, or drag the square. **Find** takes a town or landmark, or a latitude and longitude.
2. Choose how far across: 2 km at full detail, or 4, 10 or 20 km at coarser detail (see [Larger places](#larger-places)).
3. Name it: letters, digits, `-` and `_`, starting with a letter.
4. Press **Build this place**. The bar shows the four steps.

When it is built the page shows the place from above, to check it by, and **Fly here** opens a scenario there: five drones at a hub near the middle and eight targets on open ground. Eardstapa builds the place as that scenario loads, with nothing to restart. Without Eardstapa, [flying by hand](hand-flight.md) shows the same hills, trees and buildings as a sketch.

Places built on this computer are listed on the page and drawn on its map. Building under the same name again replaces the place and its scenario, so copy the scenario under another name before changing it by hand.

HARIS needs Python 3 for this, with the modules of `tools/world/requirements.txt`:

```
pip install -r tools/world/requirements.txt
```

It uses the first of `python3`, `python` and `py` that answers, or the one named in the environment variable `HARIS_PYTHON`. If a module is missing, the page says which command to run. It also needs the internet while building, and nothing afterwards.

## From a command or a program

```
python3 tools/world/make_place.py Keswick --at 54.599,-3.139
```

does the same, and is what HARIS runs. `--across 20` makes it 20 km across (2, 4, 10 or 20). `--no-scenario` leaves the scenario out, for a place that another scenario will use: set that scenario's `terrain` to `{"file": "terrain/places/Keswick.geojson"}`.

A program on the same computer can ask HARIS instead:

| Method | Path | Body | Purpose |
|---|---|---|---|
| POST | `/places` | `{name, lat, lng, across}` | Start building. Needs the header `X-HARIS-Places: 1`, which web pages on other sites can't send. `across` is 2, 4, 10 or 20 km, and 2 when left out. Answers **202** at once, **409** while another place is being built, **400** with the reason for a bad name or point. |
| GET | `/places` | | `available` (and `why` not), `places` built so far, and `build`: the newest build's `name`, `state` (`running`, `done` or `failed`), `step` of `steps`, `text`, and then `error` or `result`. |

Both answer only to the computer that HARIS runs on, and not at all in the online demo.

## What is written

| File | For |
|---|---|
| `local-data/world/<name>/place.bin`, `place.json`, `landscape/` | Eardstapa ([its page](../unreal/README.md)) |
| `server/web/terrain/places/<name>.geojson` | Roads and water for [ground vehicles and boats](terrain.md); the scenario's `terrain` |
| `server/web/terrain/places/<name>.heights.json` | Hills and trees for the browser's sketch |
| `server/web/terrain/places/<name>.png` | The picture from above |
| `server/web/terrain/places/<name>.about.json` | What the page lists: the centre, the counts, the credits |
| `server/web/scenarios/Place_<name>.json` | The scenario |

None of them are kept in the repository (`.gitignore`). A place for Eardstapa is about 30 MB at 2 km and about 100 MB at any larger size.

## How good it is

Check a place before relying on it: the picture from above shows quickly whether a river, a wood or a housing estate is missing.

- **Ground.** In England the heights are the Environment Agency's laser survey, a point every 2 m or better. Elsewhere they are whatever the Terrain Tiles on AWS hold: about 10 m in the United States and parts of Europe, 30 m for most of the rest of the world, so hills are right but banks and ditches are smoothed away.
- **Trees.** Heights worldwide, estimated from satellite pictures at about 1 m. Single trees are found where the canopy has a top, so a dense wood has about the right cover, not the right number of trunks. Nothing says what kind of tree.
- **Roads, buildings, water.** As mapped in OpenStreetMap, which varies: British towns are nearly complete, and in some countries only main roads are drawn.
- **Buildings' heights and roofs.** In England each building is measured, when the place is built, from the Environment Agency's laser survey of the surface (the highest thing in every square metre, flown between 2016 and 2022): how high its eaves are, whether the roof is flat or has a ridge, how far the ridge rises and which way it runs. The survey and the map lie a metre or two apart, the same way over a whole place, so the survey is first moved to where the most height stands inside the outlines. A roof is flat only if the survey saw it level. A house's roof with hips, wings or more than one ridge comes out as a single ridge between the heights that were seen; a building over 400 square metres that no single ridge fits comes out flat at its height. A building that isn't in the survey, because it is newer or nothing was measured there, is as high as OpenStreetMap says where it gives a height or a number of floors, which is rare, and otherwise guessed from the size of its outline, as all buildings are outside England. The page says how many were measured, and why if none were: the survey's service refuses whoever asks too much, and some networks always. `--no-survey` leaves the survey out, and `--surface FILE` measures from a surface model that you downloaded yourself, as a GeoTIFF. Walls, windows and tiles are made up everywhere.
- **Size.** 2, 4, 10 or 20 km across, between latitudes 80° south and north.
- **OpenStreetMap's servers** are busy at times. Five are tried in turn; if none answers, try again in a minute.

## Larger places

A fast aircraft crosses 2 km in seconds, so a place can be 4, 10 or 20 km across. Every size has the same number of squares, so a larger place is coarser by as much as it is wider: a square of ground is 1 m at 2 km and 10 m at 20 km. The files have the same layout, and Eardstapa reads them as it reads any place. A 20 km place takes a minute or two to build.

What changes in a larger place:

- **Ground.** Hills, valleys and lake shores are right. Banks, walls and anything narrower than a square are gone.
- **Trees.** No single trees. Each patch of woodland, four squares across, gets one large stand-in tree as high as the wood, so from the air a wood is a dark, bumpy area in the right place.
- **Roads.** Only roads a car would take between villages, drawn wider than they are so that they show. No tracks or footpaths.
- **Buildings.** Flat-topped blocks, without the laser survey. If there are more than 40,000 the smallest are left out.
- **The scenario.** Its drones and targets are spread over the middle of the place, and ground vehicles plan on squares five times the place's own.

It is meant for flying over at 40 m and more. Close to the ground it looks plain.

## Credits to show with any picture

As for [Eardstapa](../unreal/README.md#credits-to-show-with-any-picture): OpenStreetMap contributors (ODbL), Terrain Tiles on AWS with the Environment Agency's data (OGL v3) in England, and Meta and the World Resources Institute's Canopy Height Maps v2 (CC BY 4.0). The search box on the page asks OpenStreetMap's Nominatim.

## Checks

`python3 tools/world/check_place.py` builds a made-up place without downloading anything. The server's side is in `PlaceBuilderTest`.

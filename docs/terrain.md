# Ground vehicles and boats

In the hurricane response use case, rescue trucks drive along roads, slow down on tracks and paths, and crawl over open ground; rescue boats stay on rivers, lakes and the sea. Drones still fly straight. So a scenario can have air, land and water assets working together.

Ready-made demos (launch page tile "Sea, air and land", files in `server/web/scenarios/SeaAirLand/`):

| File | Area | What it shows |
|---|---|---|
| `Itchen.json` | River Itchen and Ocean Village, Southampton | River, estuary, marina and town: trucks cross the Itchen Bridge, boats work the river |
| `BeachyHead.json` | Beachy Head, East Sussex | Chalk cliffs and open sea: boats reach casualties on the shore and in the sea; a clifftop truck cannot go down the cliffs |
| `Windermere.json` | Bowness-on-Windermere | A lake with an island (Belle Isle) and two shores; the far shore has no road link, so only boats reach it quickly |
| `Common.json` | Southampton Common | The original use case (`usecase.json`, which is unchanged) with trucks on roads and tracks |

`Demos/DigitalTwinRoads.json` is the digital twin chapter's hurricane response (`Demos/DigitalTwin.json`, which is unchanged) on the same area: the same drones, casualties and map overlays, with the two trucks starting on the paths at the hub. The trucks keep to the lines Google draws on the map: it uses `terrain/CommonVisible.geojson`, which is `Common.geojson` with each road or path marked `road` if Google's map draws it at zoom 16 and `track` if not (`"onGoogleMap"` records the check). The scenario sets tracks to the same speed as open ground, so the trucks only use the paths a viewer can see. Its clip (`paper-digital-twin-roads` in `tools/video/studies.js`) are in the Moongazer look and appear on that study's demo page as a second section once recorded.

All of this comes from a terrain file made **before** the study or demo, so nothing is downloaded while the simulator runs and it works offline and on the hosted demo.

## 1. Make the terrain file (prep time)

```
python3 tools/terrain/make_terrain.py server/web/scenarios/SeaAirLand/Common.json
```

This asks OpenStreetMap (through a public Overpass server) for the roads, tracks and paths, buildings, and water in a box around the scenario's points, plus 400 m (`--margin`), and writes `server/web/terrain/Common.geojson`. It needs Python 3 and nothing else. `--help` lists the options, including `--bbox` for a hand-picked area and `--raw`/`--from` to keep the download and re-run offline.

No internet access where you work? The **Generate terrain** GitHub Actions workflow runs the same script and commits the file to the branch: run it from the Actions tab with a scenario path, or list the scenario in `tools/terrain/scenarios.txt` and push (it only generates files that don't exist yet, so hand edits are kept).

## 2. Check it

OpenStreetMap is good but not perfect: a track may be missing, a footpath may cross a wall, a river may be mapped only as a line. Before relying on the file:

- open it in [geojson.io](https://geojson.io) or QGIS, or
- start the scenario and tick **Roads and water** on the map: roads are orange, tracks brown, buildings grey, water blue, and each truck's or boat's planned route is drawn in purple (trucks) or pink (boats).

Fix anything wrong by editing the file. Each feature has a `class` property: `road`, `track`, `building`, `water` (an area), `waterway` (a line, with `width` in metres), or `cliff` (a line along the top edge, which trucks cannot cross). Draw, move or delete features as needed. Re-running the script overwrites hand edits, so keep a copy.

## 3. Use it in the scenario

```json
"terrain": { "file": "terrain/Common.geojson", "speeds": { "road": 10, "track": 4, "open": 1.5, "water": 6 } },
"agents": [
  { "lat": 50.9288, "lng": -1.410, "programmed": true, "policy": "UseCasePolicy", "movement": "ground" },
  { "lat": 50.8962, "lng": -1.386, "programmed": true, "policy": "UseCasePolicy", "movement": "water" }
]
```

Field details are in the [scenario reference](scenarios.md#terrain). Put boats on the water; they come back to where they started, not to the hub.

Programmed vehicles only hear about tasks within their radio range of the hub (250 m by default). When boats or trucks work far from the hub, set a larger top-level `communicationRange`; the demos use 2500 m.

## How it works

- The server reads the file once when the scenario loads and paints it onto a grid of 5 m cells: open ground everywhere, then buildings, water and cliff edges (blocked for trucks), then tracks, then roads. Roads painted last make bridges passable. Boats may only use water cells, so they pass under bridges.
- When a truck or boat is given a casualty, it plans the quickest route with A* over the grid, then straightens it wherever a straight line is no slower. Its speed at each moment is the speed of the cell it is on.
- Trucks finish on the casualty's exact spot (the last few metres on foot if it is inside a building footprint) but stop at the water's edge. Boats stop at the nearest shore. A casualty further than `reach` from anywhere the vehicle can go is left for others.
- With `UseCasePolicy`, each vehicle takes the highest-priority casualty it can reach soonest (by planned travel time, not straight-line distance).
- Code: `server/src/server/model/terrain/` (`TerrainMap`, `Movement`), used by `AgentProgrammed` and `ProgrammerHandler`; the map layer is `server/web/app/views/map/MapTerrainController.js`.

## Hills and trees

```
pip install -r tools/world/requirements.txt
python3 tools/world/make_world.py server/web/terrain/Common.geojson
```

This adds real ground heights and trees for the 2 km square in the middle of the terrain file. It writes `Common.heights.json` beside it, for the camera sketch in [Flying one drone by hand](hand-flight.md#the-camera), and the same place for [HARIS World](../unreal/README.md) in `local-data/world/`. Run it again after `make_terrain.py`, which removes the link to the heights.

The ground comes from the Environment Agency's laser survey, with a point every 2 m, and the trees from Meta and the World Resources Institute's map of tree heights, made from satellite pictures. Every tree top in that map becomes a tree, so single trees are approximate. Vehicles and routes take no notice of hills or trees.

## Limits

- Only programmed agents (the drone programmer's policies) follow terrain; agents run by the central planner still fly.
- The sea comes from OpenStreetMap's coastline. The generator closes it along the edge of the box, which works for a simple shore; check it on complex coasts.
- No slopes, traffic, one-way streets or flooding. Flooded roads can be drawn in by hand as `water` areas.

Map data © OpenStreetMap contributors, under the [Open Database Licence](https://www.openstreetmap.org/copyright). The map shows this attribution whenever the terrain layer is on.

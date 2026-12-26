# REST API

The browser client talks to the server only through these endpoints, and they are also handy for scripting: the CI smoke test, `tools/record_replay.py` and study set-up all use them.

- The server listens on port **44101** by default.
- POST parameters are form-encoded (`application/x-www-form-urlencoded`), as `curl -d` and jQuery's `$.post` send them.
- A missing required parameter returns **400**. An unknown id returns **404**. Success is **200** unless noted.
- `<id>` stands for an object id, such as `UAV-3` or `Task-12`. `[param]` is optional.

For example:

```bash
curl -X POST -d 'file-name=AllUITest.json' http://localhost:44101/mode/scenario
curl -X POST http://localhost:44101/mode/scenario/start
curl http://localhost:44101/state.json
```

The handlers are in `server/src/server/controller/handler/`, one per URL prefix.

## State

| Method | Path | Params | Description |
|---|---|---|---|
| GET | `/state.json` | | The whole simulation state as JSON. The client polls this. |
| GET | `/visualizer` | | Agents and tasks only, as two JSON lines. |
| POST | `/reset` | | Reset the server to an empty state. |

## Mode and scenarios (`/mode`)

| Method | Path | Params | Description |
|---|---|---|---|
| GET | `/mode/scenario-list` | | Scenarios at the top level of `web/scenarios/`, as a JSON array of `{fileName, gameId}`. |
| GET | `/mode/in-progress` | | Whether a mission is running. |
| GET | `/mode/page` | | The page the launcher should open for the loaded scenario, as `{"page": "..."}` (its `page` key, or `sandbox.html`). |
| POST | `/mode/sandbox` | | Start the sandbox. |
| POST | `/mode/scenario` | `file-name` | Load a scenario. The path is relative to `web/scenarios/` and may include a subfolder. **400** if it can't be loaded. |
| POST | `/mode/scenario/start` | | Start the loaded scenario's clock. |
| POST | `/mode/scenario/registerUser` | `userName` | Register a participant. Their actions are logged to `log/<userName>-<gameId>.log` (not in [hosted mode](getting-started.md#hosted-mode-online-demo)). |
| POST | `/mode/timing` | `[speed]`, `[tickRate]` | Change simulation speed (0.25 to 8) and tick rate (2 to 30 Hz). At least one is required. Returns the values now in effect as JSON, `{"speed": 1.0, "tickRate": 10.0}`. |
| POST, GET | `/preset/scenario` | `file-name` | Load a scenario and redirect the browser to the operator interface. For participant links. |

## Agents (`/agents`)

| Method | Path | Params | Description |
|---|---|---|---|
| POST | `/agents` | `lat`, `lng`, `heading` | Add a virtual agent (sandbox). **201**. |
| POST | `/agents/<id>` | `[speed]`, `[altitude]` | Change an agent's speed or altitude. |
| POST | `/agents/time-out/<id>` | `timedOut` | Simulate a communication loss (`true`) or its end (`false`). Virtual agents only. |
| POST | `/agents/route/add/<id>` | `index`, `lat`, `lng` | Insert a point into an agent's route. |
| POST | `/agents/route/edit/<id>` | `index`, `lat`, `lng` | Move a point in an agent's route. |
| DELETE | `/agents/route/<id>` | `index` | Remove a point from an agent's route. |
| DELETE | `/agents/<id>` | | Remove a virtual agent. |
| POST | `/agents/hubspawn` | | Launch one more agent from the hub (the PFM Add button). **201**. |
| POST | `/agents/hubdespawn` | | Schedule an agent's return and removal (the PFM Remove button). **201**. |

## Tasks (`/tasks`)

| Method | Path | Params | Description |
|---|---|---|---|
| POST | `/tasks` | `type`, `lat`, `lng` | Create a point task. Types: `0` waypoint, `1` monitor, `4` deep scan, `5` shallow scan, `6` visit. **201**. |
| POST | `/tasks/patrol` | `path` | Create a patrol task from a comma-separated list of coordinates. **201**. |
| POST | `/tasks/patrol/update/<id>` | `path` | Replace a patrol task's path. |
| POST | `/tasks/region` | `corners` | Create a region task from its corners. **201**. |
| POST | `/tasks/region/update/<id>` | `corners` | Replace a region task's corners. |
| POST | `/tasks/<id>` | `[lat]`, `[lng]`, `[group]`, `[priority]` | Move a task or change its group or priority. |
| DELETE | `/tasks/<id>` | | Delete a task. |

## Allocation (`/allocation`)

These change the temporary allocation, except `confirm`, which makes it the main allocation. See [Allocation](architecture.md#allocation).

| Method | Path | Params | Description |
|---|---|---|---|
| POST | `/allocation/auto-allocate` | | Run the scenario's planner and put its result in the temporary allocation. |
| POST | `/allocation/allocate` | `agentId`, `taskId` | Assign one agent to one task. |
| POST | `/allocation/groupAllocate` | `agentIds`, and `taskIds` or `taskGroupIndex` | Assign a group of agents to a group of tasks (comma-separated ids), or to every task in a spawn batch, and confirm. Used by the `dynamic` and `teams` heatmaps. |
| POST | `/allocation/teamAllocate` | `agentIds`, and `taskGroup` or `taskIds` | Allocation lens: send a team to a mission and confirm at once (see `heatmapUI` in the scenario reference). With neither, the team is released. Logged as `TMAL`. |
| POST | `/allocation/restore` | | Allocation lens: undo the latest `teamAllocate`, putting those drones back on their previous tasks and queues. Logged as `TMUN`. |
| POST | `/allocation/confirm` | | Make the temporary allocation the main allocation. Agents set off. |
| POST | `/allocation/undo` | | Undo the last change to the temporary allocation. |
| POST | `/allocation/redo` | | Redo it. |
| POST | `/allocation/reset` | | Throw away the temporary allocation and start again from the main one. |
| DELETE | `/allocation/<id>` | | Remove an agent's allocation. |

## Targets, scans and review

| Method | Path | Params | Description |
|---|---|---|---|
| POST | `/targets` | `lat`, `lng`, `type` | Add a target (`0` human, `1` adjustable). **201**. |
| POST | `/targets/reveal/<id>` | | Make a hidden target visible. |
| POST | `/targets/requestImage/<id>` | | Ask for a scan image of a target. |
| DELETE | `/targets/<id>` | | Delete a target. |
| POST | `/review/classify` | `ref`, and `priority` or `status` | Record the operator's review of a scan: a triage priority, or whether it is a true find. |
| POST | `/review/report/workload` | `level` | Record the workload slider level (1 to 5). |

## Interface

| Method | Path | Params | Description |
|---|---|---|---|
| POST | `/ui/toggle` | `name`, `status` | Turn a [UI option](scenarios.md#interface-options) on or off. **400** if the scenario doesn't declare it. |
| POST | `/changeview` | `edit` | Switch mode: `1` monitor, `2` edit. |

## Camera feeds (`/feeds`)

| Method | Path | Body | Purpose |
|---|---|---|---|
| GET | `/feeds` | | Current camera feeds (also `cameraFeeds` in the state) |
| POST | `/feeds` | JSON feed `{id, agent, label, kind, src, detections, simulated}` | Add a feed or replace one with the same id (refused in the online demo) |
| DELETE | `/feeds/<id>` | | Remove a feed (refused in the online demo) |
| POST | `/feeds/log` | JSON `{event, feed, snapshot, decision, videoTime}` | Log a snapshot or a decision on one (`FEEDEV`) |

Details in [Camera and video feeds](video-feeds.md).

## 3D companion (`/companion`)

For the program that draws the mission in 3D and takes the scan pictures; refused in the online demo. Every endpoint is in [3D companion](companion.md#protocol).

## Handover (`/handover`)

For scenarios with a `handover` block. See [Handover](handover.md#requests).

## Flying by hand (`/flight`)

For scenarios with a `handFlight` block. See [Flying one drone by hand](hand-flight.md#requests).

## Strategic/tactical study (`/strattac`)

Available when the loaded scenario has a `strattac` block. See [HARIS Studio](studio.md).

| Method | Path | Params | Description |
|---|---|---|---|
| GET | `/strattac/config` | | The scenario's `strattac` and `interface` blocks, the game `rules` (task values and compositions, penalty rates), plus `enabled`. |
| GET | `/strattac/state` | | Snapshot of the study engine. **404** if no study is loaded. |
| POST | `/strattac/action` | JSON body with `type` | One operator action. Returns `{"ok": true}` or `{"ok": false, "error": ...}`. |
| GET | `/strattac/results` | | The participant file so far, as a download named `study_<participant>_<condition>_<seed>.json`. **404** if no study is loaded. |
| GET | `/strattac/snapshot` | | A mid-session snapshot (live state plus every event so far), as a download. **404** if no study is loaded. |

## Real vehicles (`/vehicles`)

The vehicle gateway for real drones; refused in the online demo. Full protocol in [Real vehicles](real-vehicles.md).

| Method | Path | Body | Description |
|---|---|---|---|
| GET | `/vehicles` | | `{protocol, enabled, limits, vehicles}`: the mission's limits and every connected vehicle |
| POST | `/vehicles` | JSON `{protocol, platform, model, name, position, key, video, board, handovers}` | Register a vehicle. Returns `{id, token, telemetryHz, limits}`. A drone that registers again (the same `board`, or the same name and platform once the old one has gone quiet) keeps its id and flying height and gets a new token. If it says HARIS has control on coming back, HARIS only holds it (`needsHandover` in `GET /vehicles`) until a report says the pilot has it, or the adapter's `handovers` count has gone up. **403** if the mission has no `realVehicles` |
| POST | `/vehicles/<id>/telemetry` | JSON `{position, heading, battery, control, flightState, command, message}`, header `X-Vehicle-Token` | Report state; the answer carries the latest command. **404**: register again |
| GET | `/vehicles/<id>` | | One vehicle in detail, for the drone screen (telemetry, feed, track, events, teleop state) |
| POST | `/vehicles/<id>/command` | JSON `{type: hold \| rth \| teleop \| resume}` | Operator command from the map popup or drone screen |
| POST | `/vehicles/<id>/teleop` | JSON `{vn, ve, vu, yawRate}` | Manual control velocity, repeated while a control is held. **409** unless in teleop with HARIS in control |
| DELETE | `/vehicles/<id>` | | Remove a vehicle |

## A mission from where you are (`/mission`)

A mission built on the spot, with no scenario file ([real vehicles](real-vehicles.md#a-mission-from-where-you-are)). The POSTs take a JSON body, need the header `X-HARIS-Mission`, and only work from the computer that runs HARIS, never in the online demo. A refusal is `{error}`.

| Method | Path | Params | Description |
|---|---|---|---|
| GET | `/mission` | | `{active, hub, limits, airborne, saved}`. `airborne` names a vehicle in the air; `saved` says what the saved mission holds, when there is one to offer |
| POST | `/mission/start` | | An empty sandbox in real time. Real vehicles are refused until the limits are set. **409** while a vehicle is in the air |
| POST | `/mission/hub` | JSON `{lat, lng}` | Place or move the hub |
| POST | `/mission/limits` | JSON `{geofence, maxAltitude, cruiseAltitude, maxSpeed, keepOut, layerSpacing}` | The fence, heights, speed and no-fly areas. All four of the first are required. `layerSpacing` (0, or 2 to 20 m) gives each drone its own flying height, that far above the last, from `cruiseAltitude` up to `maxAltitude`; `GET /vehicles` and `GET /mission` then give each drone's `flyingHeight`. Vehicles register again afterwards. **409** while a vehicle is in the air |
| POST | `/mission/mapped` | JSON `{centre, reach}` | What OpenStreetMap has mapped in the grid squares round the point (`{elements, reach, tooMany}`), asked by the server from the public Overpass servers. `reach` is cut to 500 m. **502** with what each server answered |
| POST | `/mission/pack` | JSON `{name, flightSeconds, landsAt, newPack}` | How long the drone of that name flies on a full pack (20 to 3600 s; 0 forgets it) and the charge in percent at which it lands itself; `newPack: true` says a fresh pack is fitted (**409** in the air). `GET /vehicles` then gives each vehicle `battery`: `{charge, flown, left, needs, task, fits, low, note}` |
| POST | `/mission/give` | JSON `{task, vehicle}` | That drone has that task from now on, without a proposal to confirm; it holds still with it (`awaitingGo` in `GET /vehicles`) until `POST /vehicles/{id}/command` `{type: resume}`, also after a hand-over. Without `vehicle` the task is taken off its drone. `GET /mission` lists `tasks`: `[{id, kind, drones, setAside}]`, paths apart (`pathTasks`). **409** for a drone that is lost or down on low battery |
| POST | `/mission/putback` | JSON `{tasks}` (optional list of task ids) | Puts back tasks that were set aside after a drone's pack change, all of them without `tasks`. `GET /mission` lists them as `setAside`: `[{id, drone}]`, and tasks that no drone has as `openTasks` |
| POST | `/mission/path` | JSON `{do, vehicle, path, speed}` | A path flown with the remote, for HARIS to fly again. `do` is `record`, `stopRecording`, `fly` (once, from its start; **409** with the reason if it can't start), `plot` (`{points: [[lat, lng], ...]}`: a path clicked on the map, kept at the flying height; **409** with the reason if part of it is outside the fence), `delete`, `task` (make `path` a task, or one to be recorded from `lat`, `lng`), `findSwitch`, `checkSwitch` (`{position, right}`: the person confirms or rejects the position that `guided.check` names; the switch is kept after `FLY`, `RECORD` and `MIDDLE`), `guide` (a flight worked from the remote, with the `task` or `path` named, the task the drone has been given, or a new recording, which `record: true` asks for) or `stopGuide`. A plotted path has `plotted: true` and a `check` (round trip in metres and seconds per drone, against its pack), and is flown from where the drone is, round its corners and back. `GET /mission` gives `pathTasks`, `switches` and `guided`: `{vehicle, step, position, prompt, detail, lines}`, where `lines` are the last things said to the pilot. `GET /mission` lists them as `paths`, and `GET /vehicles` gives each vehicle's `path`: `{recording, recordedMetres, gaps, flying, earlier, toStart, reached, of, note, noteAt}` (`earlier`: recorded on another flight; `toStart`: on its way to the start; `note`: how the last one ended or why it didn't start; `flown`: the points passed so far, kept with `last` and `finished` once it has ended) |
| POST | `/mission/simulated` | none | Adds a simulated drone beside the hub (`{ok, id}`). **409** before the hub and the fence are set, or with eight already |
| POST | `/mission/guess` | JSON `{centre, reach, above}` | Trees at least `above` metres tall within `reach` metres, from the public canopy height map, as suggested no-fly areas `{areas: [{label, height, source, centre, radius} or {.., polygon}]}`. Nothing is put in force. **502** if the map can't be read |
| POST | `/mission/restore` | | Load the mission saved on this computer. Returns `{tasksLeftOut}` |

While such a mission runs, `POST /tasks`, `/tasks/patrol` and `/tasks/region` answer **409** with the reason for a task that is outside the fence, or in or across a no-fly area.

## Places (`/places`)

Building a 2 km square for the 3D companion from a point on the map: see [Places](places.md). `GET /places` lists them and says how the newest build is doing; `POST /places` `{name, lat, lng}` with the header `X-HARIS-Places: 1` starts one. Only for the computer that HARIS runs on, and off in the online demo.

## Weather (`/weather`)

Weather at the hub of a mission built on the spot ([real vehicles](real-vehicles.md#weather)). Only from the computer that runs HARIS, never in the online demo.

| Method | Path | Params | Description |
|---|---|---|---|
| GET | `/weather` | | `{active: false}` without a hub. Otherwise `{level, missing, warnings, limits, forecast, radar}`, at once, from what was last fetched; asking starts a fetch when one is due. `level` is `good`, `careful`, `warn` or `unknown` (something is missing or old: never treat it as good). Each warning is `{kind, level, text, say}` |
| GET | `/weather/radar/<time>/<z>/<x>/<y>.png` | | A 512 px radar tile for one of `radar.frames`, zoom 0 to 7. **404** when there is none |
| POST | `/weather/limits` | JSON `{gustGood, gustMax}` | Gust limits in miles an hour. Needs the header `X-HARIS-Mission` |

## Legacy

These remain from HutSim. They are kept but are not used by the Moongazer interface. See [real drones and manual control](legacy/real-drones.md).

| Method | Path | Params | Description |
|---|---|---|---|
| POST | `/register` | | Old real-drone registration. Now answers **410**: use `POST /vehicles`. |
| POST | `/teleop` | `linear`, `angular`, `id` | Drive an agent directly. |
| POST | `/ardrone_pos` | `id`, `x`, `y`, `a` | Set an AR.Drone's position. |
| POST | `/configjson` | `agent` | Save agents as a starting configuration. |
| POST | `/provdoc` | `id` | Set the ProvStore document id. ProvStore upload is disabled. |
| POST | `/logger` | | Not implemented. |

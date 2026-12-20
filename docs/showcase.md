# Showcase and demo

HARIS has two front doors: the **launch page** of a running server, with a tile for each showcased feature, and the **website** on GitHub Pages, with an online demo that replays recorded runs in the real interface. This page describes both, the research behind each tile, and how to change them.

- [The showcase tiles](#the-showcase-tiles)
- [Published work](#published-work)
- [Adding or changing a tile](#adding-or-changing-a-tile)
- [The website and online demo](#the-website-and-online-demo)

## The showcase tiles

### Predictive formal modelling

*Runtime formal modelling with PRISM.* A delivery mission with live estimates of when it will finish. While the mission runs, HARIS builds models of the current state and checks them with the PRISM probabilistic model checker, in parallel for the swarm as it is, one drone fewer and one drone more. The estimate is coloured against the deadline, and the Add and Remove buttons show how finish time and mission cost would change before you press them.

| Condition | File | What differs |
|---|---|---|
| Live PRISM | `PFM_SFV.json` | Real estimates, re-run every 30 s |
| Placebo predictor | `PFM_SDV.json` | Plausible but uninformative estimates, no PRISM |
| No prediction | `PFM_SNV.json` | No estimate panel |
| Tutorial | `PFM_Tutorial.json` | Practice mission |

The three study conditions differ only in their prediction settings. Live estimates need PRISM 4.8 ([setup](getting-started.md#prism-for-predictive-formal-modelling)). From: Abioye, Hunt, Gu et al., ACM THRI 2025; Abioye et al., HRI Companion 2024; building on Gu, Hunt et al., RO-MAN 2023.

### Operator lenses

*Switchable situational-awareness overlays.* Turn map lenses on and off: position uncertainty, communication range, path prediction, and the explored and hazard heatmaps. Each scenario declares every lens with a default and whether the operator may toggle it, so one file can lock a lens on for one condition and off for another. File: `AllUITest.json`. From: Soorati, Naiseh, Hunt et al., 2024.

### Scan review and triage

*Human triage directing ground vehicles.* Drones scan the area and their images arrive for review. The operator triages each find as high, medium or low priority, and a team of programmed ground vehicles then serves the triaged targets in priority order with no further input. File: `usecase.json`. From: Soorati, Naiseh, Hunt et al., 2024.

### Sea, air and land

*Drones, rescue trucks and rescue boats on real terrain.* The triage use case with ground and water assets. Trucks drive fast on roads, slower on tracks and paths, and crawl over open ground; boats keep to rivers, lakes and the sea; drones fly straight. Each area's roads, tracks, buildings, cliffs and water come from an OpenStreetMap file made before the mission ([how](terrain.md)). Tick "Roads and water" to see it and the vehicles' planned routes. Files: `SeaAirLand/Itchen.json` (river, estuary and town), `SeaAirLand/BeachyHead.json` (chalk cliffs and sea), `SeaAirLand/Windermere.json` (lake with an island), `SeaAirLand/Common.json` (the original use case, with roads). New in Moongazer.

### Progressive-resolution scouting

*Human-swarm teaming against the clock.* Five drones fly to twelve reported casualties. Click a target's marker and its image opens in a popup on the map, sharpening live as a drone closes in. Choose Casualty or No Casualty as soon as you are sure and that drone moves on to the next one; leave it and the drone classifies it on arrival, correctly 80% of the time. Free drones are re-allocated continuously and double up once every target is taken. You have 90 seconds, scored on correct finds per minute times accuracy. File: `ScoutingDemo.json` ([settings](scenarios.md#progressive-resolution-scouting)). From: Hunt et al., AAMAS 2023 (best demo).

### Resolution study

*Compressed scans and high-resolution revisits.* The operator sends five drones to search areas of Southampton Common (draw regions or waypoints in Task Edit and allocate). Each target a drone finds sends a compressed image to the scans window, where the operator marks it Casualty Present or No Casualty. In the "revisits allowed" conditions they can instead request an uncompressed image: a drone goes back to the target and a high-resolution scan replaces the compressed one. Eight minutes per condition. Files: `ResolutionStudy_ComplexHigh.json`, `_ComplexLow`, `_SimpleHigh`, `_SimpleLow` (complex or simple scenes, revisits allowed or not; study codes TRRV, LKXR, QERI and WSGA) and `ResolutionStudy_Tutorial.json`. From: Will Hunt's 2022 resolution study (`exp_resolutionStudy`).

### Strategic and tactical assistants

*Trust in a two-tier team of assistants.* Search-and-rescue missions arrive one after another, and the operator commits Fast, Lifter and Camera drones from a shared reserve. At the strategic level, the Strategic Assistant offers an Aggressive and a Conservative strategy for how many drones of each type to send. At the tactical level, in a second window, the operator plans which drone does which task, and the Tactical Assistant can fill in that plan. Drones fail mid-mission and the operator re-plans the recovery. Each assistant's accuracy can be set separately. The tile opens the strategic view. Its start screen runs the participant study (a background questionnaire, two eight-minute sessions, and surveys after each), single sessions for testing, or the 48-step guided tutorial with free practice. File: `StratTac_Study.json`. It is a port of Will Hunt's separate strategic/tactical study (React, `study-v1.13`) and gives the same results for the same seed ([details](studio.md#the-study-engine)). It is not in the online demo.

### Drone programmer

*Programmed agents under communication limits.* Each agent runs its own policy with only local knowledge, messaging and movement. With limited communication, the operator sees last known positions and the targets relayed back to the hub. Files: `ProggedNoCom.json` (limited comms), `ProggedWithCom.json` (full comms). From: Soorati, Naiseh, Hunt et al., 2024. See [the drone programmer](architecture.md#the-drone-programmer) to write your own policy.

### Adaptive abstraction

*Heatmaps that reduce operator workload.* A high-workload mission where agents and tasks are drawn as cluster heatmaps instead of individual markers. Drag a cluster of agents onto a cluster of tasks and HARIS turns that into individual assignments. In the full study a five-level slider moved between individual and abstract views, and workload was measured with fNIRS. The tile has three variants: the allocation lens (`Heatmap/AllocationLens.json`), where each team has a colour and each mission shows which of its tasks are covered; the 2024 fixed-team version (`Heatmap/FixedTeams.json`); and the original study file (`CurrentNonFixed/DynamicTaskingShiftHeatmap.json`). From: Abioye, Landowska, Hunt et al., 2024.

### Sandbox

An empty map with no objective. Add agents and tasks by hand to try features without writing a scenario.

## Published work

| Year | Work | Venue | HARIS features |
|---|---|---|---|
| 2025 | A User Study Evaluation of Predictive Formal Modelling at Runtime in Human-Swarm Interaction. Abioye, Hunt, Gu et al. | ACM Transactions on Human-Robot Interaction | Predictive what-if, cost panel, placebo predictor |
| 2024 | [Adaptive Human-Swarm Interaction based on Workload Measurement using fNIRS](https://arxiv.org/abs/2405.07834). Abioye, Landowska, Hunt et al. | arXiv | Heatmap abstraction, slider, cluster assignment |
| 2024 | The effect of predictive formal modelling at runtime on performance in human-swarm interaction. Abioye et al. | HRI Companion | Predictive what-if |
| 2024 | Enabling trustworthiness in human-swarm systems through a digital twin. Soorati, Naiseh, Hunt et al. | Putting AI in the Critical Loop (book chapter) | Lenses, scan review, triage to ground vehicles, drone programmer |
| 2023 | [Demonstrating Performance Benefits of Human-Swarm Teaming](https://arxiv.org/abs/2303.12390). Hunt et al. | AAMAS (best demo) | Progressive-resolution scouting, continuous re-allocation, score |
| 2023 | Successful swarms: Operator situational awareness with modelling and verification at runtime. Gu, Hunt et al. | RO-MAN | Runtime PRISM models, delivery and battery |
| 2023 | [The Effect of Data Visualisation Quality and Task Density on Human-Swarm Interaction](https://arxiv.org/abs/2307.08590). Abioye, Naiseh, Hunt et al. | RO-MAN | On-demand high-resolution revisit |

HARIS builds on HutSim, the simulator behind Ramchurn et al., IJCAI 2015.

## Adding or changing a tile

The tiles come from one file, `server/web/showcase/showcase.json`, so adding a showcase needs no code.

```json
{
  "id": "lenses",
  "title": "Operator lenses",
  "showcasing": "Switchable situational-awareness overlays",
  "description": "Turn map lenses on and off: ...",
  "image": "showcase/img/overview.webp",
  "file": "AllUITest.json",
  "variants": [
    { "label": "Condition A", "file": "ConditionA.json" },
    { "label": "Condition B", "file": "ConditionB.json" }
  ],
  "papers": [
    { "cite": "Soorati, Naiseh, Hunt et al.", "venue": "Putting AI in the Critical Loop (book chapter)", "year": 2024 }
  ],
  "note": "Optional line shown under the tile, e.g. a requirement."
}
```

| Field | Meaning |
|---|---|
| `id` | A short unique name. |
| `title`, `showcasing`, `description` | The tile's heading, subheading and text. |
| `image` | A 16:10 image, relative to `server/web/`. Put new images in `server/web/showcase/img/`. WebP keeps them small. |
| `file` | The scenario the tile launches, relative to `server/web/scenarios/`. |
| `variants` | Optional. One chip per study condition; the chosen chip's file replaces `file`. A variant with `"needs": "<path under web/>"` is hidden unless that file exists (for data kept out of the repository, such as the SARD demo's images). |
| `papers` | Optional. Shown on the tile as citations. |
| `note` | Optional. A short requirement or caveat. |

CI checks every tile: each image must be served and each scenario file (including every variant) must load. Run the server and open the launch page to see the result.

## The website and online demo

The website is published at <https://williamhunt518.github.io/haris-moongazer/>. It has two parts:

- **The showcase site** at the root, from `site/` (a single `index.html`, screenshots in `site/img/` and looping clips in `site/media/`).
- **The online demo** under `app/`, which is the real browser client from `server/web/` running in replay mode. Instead of talking to a server, it plays back a recorded run, so it works on static hosting. Visitors can watch, pan, zoom and toggle lenses, but cannot steer the mission.

### Replay mode

`sandbox.html?replay=<id>` loads `replays/<id>.json.gz` and answers the interface's requests from the recording: `state.json` returns the recorded state at the current playback time (agent positions are interpolated between frames), and everything else is accepted and ignored. Replay mode also works against a live server, which is handy for checking a recording.

Recordings live in `server/web/replays/`, with an `index.json` listing them.

### Re-recording the demo

With a server running (and PRISM set up, for the live PFM condition):

```bash
cd server && PRISM_HOME=/path/to/prism-4.8 ./gradlew run     # in one terminal
tools/record_showcase.sh                                     # in another, from the repository root
```

`tools/record_showcase.sh` records every showcase scenario listed inside it and rewrites `index.json`. Each line there gives the scenario file, the replay id, how many simulated seconds to record, the operator, and the recording speed.

To record a single run, use `tools/record_replay.py` directly:

```bash
python3 tools/record_replay.py --file AllUITest.json --id lenses --seconds 120 \
    --operator targets --speed 4 --out server/web/replays
```

`--operator targets` adds a scripted operator: two seconds in, it places a waypoint on every target (or a ring of waypoints when there are no targets), runs auto-allocation and confirms it, and repeats the allocation every `--allocate-every` seconds. PFM missions allocate themselves, so they use `--operator none`. `--operator triage` (for `usecase.json`) also does what the browser and the operator do in a live run: it reveals a target once a drone is within 50 m, and triages each scan a few seconds after it arrives, cycling high, medium and low priority, so the ground vehicles respond. `--operator teams` drives the team heatmaps. The recording stores the full state in the first frame and only the changed top-level keys after that, sampled at `--hz` frames per simulated second.

### Videos and site clips

`tools/video/make.sh` turns the recordings into video: a 25-second overview for presentations, a 1½-minute feature tour with captions, and the looping clips, poster frames and launch-page screenshot used by the site (written to `site/media/` and `site/img/launch.webp`). It drives the real interface in headless Chromium (Playwright) with a frozen browser clock, so every frame is captured at exactly 30 fps, and needs a running server for the launch page plus `ffmpeg`.

```bash
cd server && ./gradlew run          # in one terminal
tools/video/make.sh                 # in another; videos land in tools/video/out/
```

Without a Maps key that allows localhost, run the **Record videos** workflow (Actions tab, `.github/workflows/record-tour.yml`) on a branch instead. It records against the Pages demo, whose key already allows that site, and commits the new `site/media/` and `site/img/` files back to the branch. Pick `make.sh` for the Moongazer look or `make_tour_classic.sh` for the feature tour in the classic look.

Every page draws a plain grid in place of Google's map when the server has no Maps key (`server/web/theme/basemap.js`), so the live sim, the Pages demo and the recordings look the same; with a key they all show Google's map. `FORCE_GRID=1 tools/video/make.sh` keeps the grid even with a key. Scenes, captions and timings are in `tools/video/short.js` and `tools/video/long.js`.

### Study demo pages and clips

`site/demos/<paper-id>/` holds one page per study, with its clips, a short description and a link back to the paper's page; `tools/build_demo_pages.py` writes them from the list at its top. The clips are recorded live rather than replayed, because each one shows the operator's own actions (answering a review, adding a drone, requesting a high-resolution scan): `tools/video/studies.js` loads the study's scenario, drives the real interface in headless Chromium and keeps each frame's wall-clock time, so the video plays at true speed, or 2 to 4 times faster where a stretch is sped up. `tools/video/finish_studies.py` then cuts a poster and an optional loop from each 1080p master and writes smaller copies to `site/demos/media/`.

```bash
cd server && PRISM_HOME=/path/to/prism ./gradlew run   # PRISM is needed for the predictive-model clips
tools/video/make_studies.sh /path/to/deliverables      # every clip, about 40 minutes
tools/video/make_studies.sh /path/to/deliverables paper-aamas-demo-overview   # one clip
```

### Relay Rescue demo video

`tools/video/make_relay.sh` records a two-minute demo of the two-player game: the lobby, the practice round, then one game played on both screens with "Both roles on this computer", cutting between the strategic and tactical player. `tools/video/relay.js` plays the on-screen moves through the real interface (choosing a team, dragging drones onto tasks, asking for and sending a drone, sending one home, quick messages, the end questions) and records only the screen in view; `tools/video/relay_bot.js` plays everything off screen through the same `/strattac/action` endpoint, so the game keeps moving. A run takes about nine minutes, because the game itself lasts six. The results screen compares the team with earlier games on the same server (`log/duo/results.jsonl`).

```bash
cd server && ./gradlew run                       # in one terminal
HARIS_VIDEO_OUT=/tmp/relay tools/video/make_relay.sh   # relay-rescue-demo.mp4 and its poster
```

### Publishing

`.github/workflows/pages.yml` runs `tools/build_pages.sh` on every push to `moongazer` and deploys the result. The script copies `site/` to the root of `_site/` and `server/web/` to `_site/app/`, switches the launch page into demo mode, and fills in the Maps key.

One-time setup in the repository settings:

1. **Settings → Pages → Source: GitHub Actions.**
2. **Settings → Secrets and variables → Actions:** add `HARIS_MAPS_KEY_PAGES`, a Maps key restricted by HTTP referrer to `https://<owner>.github.io/*`. Without it the site still builds, but the demo map shows Google's error instead of tiles.

To preview locally, run `tools/build_pages.sh` and serve `_site/` with any static server, for example `python3 -m http.server -d _site`.

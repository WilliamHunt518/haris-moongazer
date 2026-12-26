# HARIS Moongazer documentation

| Page | What it covers |
|---|---|
| [Getting started](getting-started.md) | Requirements, running with Gradle or Docker, the Maps key, PRISM, using the interface, running a user study, logs, troubleshooting |
| [Scenario reference](scenarios.md) | Every field a scenario file can set |
| [Showcase and demo](showcase.md) | The launch page tiles and the papers behind them, adding a tile, the website and recorded replays |
| [Architecture](architecture.md) | Server, simulation loop, allocation, agents, the drone programmer, predictive formal modelling, browser client |
| [Ground vehicles and boats](terrain.md) | Making a scenario's road and water map at prep time, checking it, and how trucks and boats route over it |
| [HARIS Studio](studio.md) | Building study interfaces from the scenario file: views, panels, world maps, drone types |
| [REST API](api.md) | Every HTTP endpoint |
| [Online demo hosting](hosting.md) | The Fly.io demo: the gateway, settings, deployment, cost |
| [Testing](testing.md) | What is checked automatically and when, running the checks yourself, and what only a real drone can show |
| [Contributing](../CONTRIBUTING.md) | Branches, CI, and the rules for changes |
| [Camera and video feeds](video-feeds.md) | Recorded and live drone camera feeds in View Scans, snapshots, and the MediaMTX relay |
| [3D companion](companion.md) | The program that draws the mission in 3D and takes the scans, its protocol, and flying heights |
| [Places](places.md) | Building any 2 km square for the 3D companion from a point on the map: the page, the command, the data and its limits |
| [Flying one drone by hand](hand-flight.md) | Taking a simulated drone out of the swarm, flying it with wingmen, handing it back, and what is logged |
| [Handover](handover.md) | One operator over a mountain search that agents run seat by seat: taking a seat, changing its plan and handing it back |
| [Recorded flights](recorded-flights.md) | Watching a mission or a real flight again, on a page and in 3D; what is kept and where |
| [SARD detector demo](sard-demo.md) | View Scans with real drone images and a trained person detector; model and images downloaded separately |
| [Real vehicles](real-vehicles.md) | Real drones in a mission: the vehicle gateway, safety limits, the fake drone and the DJI app |
| [Several drones over mLRS](mlrs-fleet.md) | A sketch for later: radios, addresses and limits for more than one real drone |
| [Old real-drone link and manual control](legacy/real-drones.md) | The HutSim-era Android app and manual-control code, kept for reference |
| [Archived branches](legacy/branches.md) | The older research branches, kept as `archive/*` tags, and what each holds |

Back to the [project README](../README.md).

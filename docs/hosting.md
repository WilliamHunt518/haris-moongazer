# Online demo hosting

The online demo lets people play the studies in their browser. It runs on one small [Fly.io](https://fly.io) machine that sleeps when nobody is playing and wakes when someone opens it, so it costs very little when it is quiet.

## How it works

The HARIS server holds one mission at a time, so two visitors on one server would overwrite each other's game. The demo therefore runs a small **gateway** (`server/src/gateway/`) in front of a few private simulators, called slots:

- A visitor who opens a page gets a free slot and a cookie that keeps them on it. Every request is passed through to their own simulator.
- `/play?scenario=<file>` starts a session with that scenario (a path under `web/scenarios/`) already loaded, and opens its page. Add `&look=classic` to open it in the interface the studies ran on (`modern` for the Moongazer look; with neither, the visitor gets the look they last used, modern by default). The demo pages and the personal site's paper pages link here with `look=classic`.
- `/play?scenario=Demos/TryScanTriage.json` is the "try controlling a swarm" link: scan review and triage with a six-step guide at the bottom of the map (`web/app/tutorial.js`, switched on by the scenario's `"page": "sandbox.html?tutorial=scan-triage"`). Pressing Play again in the same session resets the visitor's simulator first.
- A session ends after 5 minutes without activity, after 30 minutes in any case, or after 90 seconds if the page never started polling the game (a crawler or a closed tab). The slot's simulator is then restarted clean for the next visitor.
- When every slot is taken, the visitor sees a short "busy" page with a link to the videos.
- Each simulator runs in [hosted mode](getting-started.md#hosted-mode-online-demo): no real-drone or file-writing endpoints, speed capped at ×4, and no participant or study logs.
- Pages get a small strip at the bottom: "Online demo: nothing personal is recorded", with the time left.
- Text responses are gzipped by the gateway, which cuts the state polls from about 30 KB to 4 KB.
- `GET /gateway/status` returns `{"slots", "free", "sessionsSinceStart", "twoPlayer", "twoPlayerVisitsSinceStart"}`.

### The two-player game (Relay Rescue)

Relay Rescue has to put two strangers in the same game, which private slots cannot do. So the gateway also starts **one shared simulator** (`HARIS_DUO_SCENARIO`, on `HARIS_DUO_PORT`) with `RelayRescue.json` loaded and running; it holds many games (rooms) at once.

- `/play?scenario=RelayRescue.json`, or the Relay Rescue tile on the launch page, moves the visitor to the shared simulator: they get a `haris_duo` cookie, and any private slot they held is given back straight away (usage reason `switched`).
- For such a visitor, the game's page (`studio.html`), static files and only `/strattac/config|room|match|state|action`, `/mode/in-progress` and `/mode/page` go to the shared simulator. Nothing that loads, starts or resets a mission reaches it. Opening any other page drops the cookie and the visitor is back on the normal slots.
- It needs no slot, so the busy page offers it when every slot is taken. There is no 30-minute limit: the game itself ends rooms, and hands a quiet player's seat to the AI.
- Its results (`HARIS_DUO_RESULTS`, `/data/relay-results.jsonl` on the volume) keep each game's team name, score and the three end answers, with the date only, so the percentile and top 10 survive the machine sleeping. Private slots never get this variable, so a Relay Rescue loaded in a slot some other way keeps nothing.
- If the shared simulator stops, the reaper restarts it within 5 seconds; games in progress are lost, the results file is not.
- The usage file gets one line per visit, with reason `shared` and length 0.

The data kept is an anonymous usage count per session, in `/data/usage.csv` on the machine's volume: the hour (UTC), the scenario, the length in seconds, and how it ended; plus Relay Rescue's anonymous results (below). No IP addresses or names are stored.

## Settings

Environment variables of the gateway, set in `server/fly.toml`:

| Variable | Default | Meaning |
|---|---|---|
| `PORT` | 8080 | Port the gateway listens on |
| `HARIS_SLOTS` | 2 | Players at once. Each slot needs about 300 MB, more while PRISM runs. |
| `HARIS_IDLE_SECONDS` | 300 | Session ends after this long without a request |
| `HARIS_MAX_SECONDS` | 1800 | Longest session |
| `HARIS_CLAIM_SECONDS` | 90 | A slot that never polled the game is freed after this |
| `HARIS_SLOT_BASE_PORT` | 45001 | Slot *n* listens on this port + *n*, on localhost only |
| `HARIS_SLOT_CMD` | `/opt/haris/bin/haris-moongazer` | How to start a simulator (the port is appended) |
| `HARIS_SLOT_JAVA_OPTS` | `-Xmx256m` | Added to each simulator's `JAVA_OPTS` |
| `HARIS_USAGE_FILE` | `log/usage.csv` | Where the anonymous usage counts go |
| `HARIS_DUO_SCENARIO` | (off) | The two-player scenario run in the shared simulator; empty or `off` turns it off |
| `HARIS_DUO_PORT` | 45000 | The shared simulator's port, on localhost only |
| `HARIS_DUO_RESULTS` | | Relay Rescue's results file; passed only to the shared simulator |
| `ANTHROPIC_API_KEY` | | Turns on Relay Rescue's chatting AI partner. A Fly secret copied by the deploy workflow from the repository secret of the same name; given only to the shared Relay Rescue simulator. |
| `HARIS_LLM_MODEL`, `HARIS_LLM_GAME_LIMIT`, `HARIS_LLM_DAILY_LIMIT` | `claude-opus-5-5`, 20, 400 | The chatting partner's model and message limits (see docs/studio.md) |
| `HARIS_MAPS_KEY` | | The Google Maps key, passed through to the simulators. A Fly secret, never a file. |

The Docker image bundles PRISM 4.8.1 so the PFM estimates work, with `JAVA_OPTS=-Dprism.home=/opt/prism`.

To try the gateway locally, from `server/` after `./gradlew installDist`:

```bash
HARIS_SLOT_CMD="$PWD/build/install/haris-moongazer/bin/haris-moongazer" \
  java -cp 'build/install/haris-moongazer/lib/*' gateway.Gateway
```

then open <http://localhost:8080>. Use two browsers (or a private window) to get two slots. Add `HARIS_DUO_SCENARIO=RelayRescue.json` to try pairing two browsers in Relay Rescue.

## Deployment

`.github/workflows/deploy.yml` deploys the app on each merge to `moongazer` that touches `server/`, and can be run by hand from the Actions tab. It creates the Fly app and its 1 GB data volume the first time, copies the Maps key from the `HARIS_MAPS_KEY_PAGES` repository secret into a Fly secret, and runs `flyctl deploy`. It does nothing until `FLY_API_TOKEN` is set.

### One-time setup

1. Create a Fly.io account at <https://fly.io/app/sign-up> and add a payment card (Fly has no free tier; see cost below).
2. Create an organization token: in the Fly dashboard, open your organization's **Tokens** page (or run `fly tokens create org` if you have `flyctl`). Copy it. An org token is needed because the first deploy also creates the app.
3. In GitHub, open the repository's **Settings → Secrets and variables → Actions** and add a secret `FLY_API_TOKEN` with that token.
4. Optional: add a repository **variable** `FLY_APP` if the name `haris-moongazer` is taken on Fly (app names are global), and `FLY_REGION` for a region other than London (`lhr`).
5. Run the **Deploy online demo** workflow from the Actions tab, or merge a change.

The demo is then at `https://<app>.fly.dev/`. Add that address to the Maps key's website restrictions in the Google Cloud console, so the map loads there.

## Cost

The machine is a `shared-cpu-2x` with 2 GB, billed per second only while awake (about $13 a month if it never slept, at [Fly.io prices](https://fly.io/docs/about/pricing/) on 2 December 2026). At a few hours of play a week that is well under $1, plus about $0.15 a month for the volume and $0.02 per GB of traffic. A visitor after a quiet spell waits a few seconds while the machine wakes.

## Scaling up

- **More players on one machine:** raise `HARIS_SLOTS` and the `[[vm]]` memory in `fly.toml` together. 8 GB holds about 20 slots. The shared Relay Rescue simulator is one more process of about 300 MB, whatever the number of games.
- **More machines:** Fly can run several copies, but a visitor must stay on the machine holding their game. That needs a small gateway change to pin sessions with Fly's `fly-replay` header, and the usage counts moved off the single volume.

## Operations

- `flyctl logs --app <app>` shows the gateway's log, including one `USAGE` line per finished session.
- `flyctl ssh console --app <app>` then `cat /data/usage.csv` reads the usage counts, and `cat /data/relay-results.jsonl` the Relay Rescue results.
- A simulator that stops unexpectedly is restarted within 5 seconds; only that visitor's session is lost.

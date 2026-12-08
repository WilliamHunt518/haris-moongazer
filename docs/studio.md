# HARIS Studio: configurable interfaces

HARIS Studio (`server/web/studio.html`) builds a study interface from the scenario file instead of from hand-written
page code. It was added to host the strategic/tactical drone study (StratTac), and any scenario can use it.

## Opening a view

A scenario names the page the launcher opens with a top-level `"page"` key, for example
`"page": "studio.html?view=strategic"`. Without it the launcher opens the sandbox as before.

Each view is its own browser tab: `studio.html?view=strategic`, `studio.html?view=tactical`, and so on. The header's
view buttons open the other views in their own tabs. Every tab polls the same server state (`GET /strattac/state`)
and sends operator actions to `POST /strattac/action`, so no tab is in charge and any tab can be closed and reopened.

## The `interface` block

```json
"interface": {
  "views": {
    "strategic": {
      "title": "SAR Command", "badge": "STRATEGIC", "accent": "#22d3ee", "frame": 5,
      "overlays": [{"panel": "studyFlow"}, {"panel": "tutorial"}],
      "layout": {"column": [
        {"panel": "header", "options": {"items": ["badge", "title", "session", "mode", "spacer", "clock", "score", "switchView"]}},
        {"row": [
          {"column": [{"panel": "reserve"}, {"panel": "missionList", "flex": 1}], "width": 440},
          {"panel": "strategicMap", "flex": 1}
        ], "flex": 1}
      ]}
    }
  }
}
```

- `title`, `badge`, `accent` and `frame` (border width in pixels, in the accent colour) style the view.
- `layout` is a tree. `{"row": [...]}` and `{"column": [...]}` arrange their children; `{"panel": "name"}` places a
  panel. Any node can take `width` or `height` (pixels) or `flex` (share of the remaining space). `options` is passed
  to the panel.
- `overlays` lists panels drawn over the whole view. Each starts hidden and shows itself when it has something to
  show, as `studyFlow` does whenever the study is not playing. Later overlays sit above earlier ones.
- A panel name that is not registered shows a placeholder, so a layout can be written before its panels exist.

## Built-in panels

| Panel | Shows | Options |
|---|---|---|
| `header` | View badge and title, session, mode, clock, score, buttons to the other views. In testing mode, researcher shortcuts (new mission, force a failure, end the session or study). | `items`: any of `badge`, `title`, `session`, `mode`, `test`, `spacer`, `testControls`, `clock`, `score`, `switchView`, `snapshot` (downloads a mid-session snapshot), in display order. `tint`: amber-tinted bar, as in the tactical view. |
| `reserve` | Drones of each type at the hub, how many are out, and the forecast mix of incoming mission categories. | |
| `missionList` | Mission cards grouped as incoming, committed, active and completed, each with its task bar, penalty histogram and task plan. *Allocate* opens the strategic panel in the card: the Strategic Assistant's Aggressive and Conservative cards, which "analyse" for their logged reveal delay before they can be picked, or a manual drone-count picker with a live ETA. | |
| `strategicMap` | The whole study area: mission zones, drone routes and positions, task waypoints, the hub. Scroll to zoom, drag to pan, Low/Mid/Full detail button. Clicking a queued zone allocates it; clicking a committed or active one opens it in the tactical view. | `detail` (0–2, default 2), `cover` (default true: zoomed out, the map still fills the panel, as in the original). |
| `studyFlow` | An overlay: the study's screens around the sessions, as in the original. The start screen (participant id, mode, assistant accuracy, complexity per session, seed, testing mode, lockout and failure-grace settings, and the *Participant Study* preset with the scenario pair, game swap and fast test), the background questionnaire, the surveys after each session (NASA-TLX, trust in each assistant, and usability after session 3), the break between sessions and the end screen with *Download Study Data*. The start screen takes its defaults from the scenario's `study` block and the original's URL parameters (`pid`, `seed`, `complexity`, `mode`, `eps_s`, `eps_t`, `tacticalMode`, `test`, `fullpaths`, `fixLockouts`, `failureGrace`, `numSessions`, `failuresLive`, `swapGames`), but a URL never starts a study by itself. | `role`: `primary` (default) for the screens, `secondary` for a "waiting" or "paused" notice in the other views. |
| `tutorial` | An overlay: the original's 48-step guided tutorial, with a spotlight on the part each step explains, then the free-practice checklist. *Run Tutorial* and *Skip to Free Play* on the start screen start it with the original's fixed setup (participant `DEMO`, seed 77777, both assistants perfect). The step is kept on the server, so both views follow it; whichever view a step belongs to shows its card and moves it on, and the strategic view points across to the tactical one while a tactical step is showing. At the end, `studyFlow` shows the recap. See [The tutorial](#the-tutorial). | `role`: `primary` (default) for the strategic view's steps, `secondary` for the tactical view's. |
| `missionQueue` | Tactical view: missions waiting for a tactical plan or a failure recovery, most urgent first, with their pending penalty. Clicking one opens it in the planner. | |
| `tacticalToolbar` | Tactical view: the selected mission, its wait timer, and the *Suggest* (Tactical Assistant), *Reset*, *Abort Mission* and *Abandon Mission* buttons. | |
| `tacticalPlanner` | Tactical view: the mission zone with its task waypoints. Drag a drone onto a task to assign it, back to the Unassigned tray to free it. The Tactical Assistant's plan is revealed one drone per second. | |
| `taskSchedule` | Tactical view: per drone, the order and timing of its tasks, with lockout warnings, and the *Deploy* (or *Reassign*, in a recovery) button. | |

The four tactical panels share one plan per tab (`core/tactical.js`): the plan stays in the page until *Deploy*, and every
change is sent to the server as `TACTICAL_ASSIGN_CHANGED` so it is logged.

Game rules the panels display (task values and compositions, penalty rates) come from the server in `/strattac/config`
under `rules`, so they are never repeated in the page code.

When one view opens another (for example a mission in the tactical view), an already open tab for that view is told
over a `BroadcastChannel` instead of being reloaded. Panels listen with `ctx.onViewMessage(fn)`.

## The tutorial

The steps are in `core/tutorialSteps.js`, ported from the original with their text, spotlight targets and gates. A
panel marks a spotlight target with `data-tutorial="<name>"` (for example `first-allocate-btn` on the first mission's
*Allocate* button, `tac-deploy-btn` on *Deploy*). A must-do step moves on when the operator does the thing it asks:
either the game state shows it (the step's `autoAdvanceWhen`), or a panel fires a page event the step names in
`advanceOn`. The tactical panels fire `tutorial-mission-selected`, `tutorial-drone-assigned`,
`tutorial-drone-chained`, `tutorial-plan-complete`, `tutorial-suggest-clicked` and `tutorial-suggest-loading`, and
the mission list fires `tutorial-manual-selected`.

What a step does in the game happens on the server, once per tutorial, when the step is reached: the fixed training
team for the first mission, the demo drone failure (five seconds after *Watch the Deployment*), the failure that
forces an abort, and the second mission. The two training missions are fixed, as in the original. Free practice
starts when the walkthrough ends or is skipped. It brings in two more missions and ends after eight minutes, or once
every checklist item is done and five minutes have passed, or when the operator clicks *Skip free play*.

## Study logs

The engine logs the original study's events, with the same names, fields and envelope (`seq`, `timestamp`, `wallClock`,
`sessionId`, `reserveState`, `context`, ...), plus `"platform": "haris"`. The `session_start` event records the browser that
started the session (`userAgent`, `viewport`), as the original did. Two files are written per study, in `log/strattac/`
by default (the `logDir` key):

| File | Contents |
|---|---|
| `<time>_<participant>_<condition>_<seed>.jsonl` | Every event, one JSON object per line, written as it happens, so a crash loses nothing. |
| `study_<participant>_<condition>_<seed>_<time>.json` | The participant file, in the original's *Download Data* format (`participantId`, `condition`, `mode`, `complexities`, `seed`, the two ε values, `demographics`, `sessionScores`, `totalScore`, and `sessions`, one event list per session). It is written when each session ends, again after its surveys, and at the end of the study. |

`GET /strattac/results` downloads the participant file at any time, and the header's *Snapshot* button (`GET
/strattac/snapshot`) downloads the original's mid-session snapshot. `server/log/strattac/` is ignored by git: these files
identify participants, so keep them out of the repository.

## Writing a panel

Panels live in `server/web/studio/panels/`. Each module registers itself and is imported from `panels/index.js`:

```js
import { registerPanel } from "../core/registry.js";

registerPanel("myPanel", {
  create(el, ctx, options) {
    // el: the panel's cell; ctx: { config, view, viewName, types, state, send(action), openView(name, params), onViewMessage(fn) }
    return { update(state) { /* redraw from the latest server state */ } };
  },
});
```

## Maps

`core/worldmap.js` gives panels a map in study world units (StratTac uses a 1400 x 800 world). With a Google Maps key
the world is laid over terrain inside `strattac.map.bbox`; without one it is drawn on a plain grid. Panels draw into
an SVG whose units are world units, so they never handle latitude and longitude.

## Drone types

`strattac.droneTypes` lists each type with an internal `id` (kept in logs), the `label` and `short` letter operators
see, its `colour`, `speed` (world units per second), `count` in the fleet, and `icon`.

## The study engine

`server/src/server/strattac/` holds the StratTac game: mission generation (`MissionGen`), the Strategic Assistant
(`Copilot`), the Tactical Assistant and recovery planner (`Tactical`), and the game loop and actions
(`StratTacEngine`). The simulator steps it every tick, and views send it actions through `POST /strattac/action`.

Actions take the same names and fields as the original study's reducer: `START_STUDY`, `OPEN_STRATEGIC`,
`CLOSE_STRATEGIC`, `PICK_STRATEGY`, `EDIT_MANUAL`, `PREVIEW_ALLOCATION`, `APPLY_STRATEGIC`, `TACTICAL_SUGGEST`,
`TACTICAL_ASSIGN_CHANGED`, `CONFIRM_TACTICAL`, `OVERRIDE_TACTICAL`, `CONFIRM_FAILURE_RECOVERY`, `ABANDON_MISSION`,
`RECALL_ASSET`, `SUBMIT_TRUST_PROBE`, `DISMISS_TRUST_PROBE`, `SUBMIT_DEMOGRAPHICS`, `SUBMIT_SURVEY`, `FINISH_SURVEYS`,
`NEXT_SESSION`, `END_STUDY`, `RESET_STUDY`, the tutorial's `TUTORIAL_STEP` (`from`, `to` and the server-side steps
`reached`; refused if another view moved the step first), `TUTORIAL_FINISH`, `FREE_PLAY_END`,
`TUTORIAL_OVERRIDE_TEAM`, `TUTORIAL_FORCE_FAILURE` and `TUTORIAL_FORCE_ABANDON_SCENARIO`, and in testing mode `FORCE_MISSION_ARRIVAL`, `FORCE_DRONE_FAILURE` and
`FORCE_SESSION_END`. A refused action returns `{"ok": false, "error": ...}` and changes nothing.

### Engine parity

The port keeps the original's arithmetic (the same seeded Mulberry32 generator, JavaScript's `Math.hypot`, stable sorts
and insertion-ordered maps), and the session clock advances in fixed 0.1 s ticks. Checked against the original
`study-v1.13` code:

- Mission plans: identical for 6,064 missions (5 complexities × 60 seeds × 2 game indices).
- Strategic Assistant cards: identical for 2,466 cards, 810 of them with the ε failure forced on.
- Tactical Assistant plans: identical for 3,204 plans, plan-all and greedy.
- Whole sessions with a scripted operator (always takes the Aggressive card, confirms the tactical plan, recovers
  failures with Suggest): identical score, penalty, completions, task failures, drone failures and lockouts in all 80
  sessions tried (4 scenarios × 20 seeds, 403 drone failures between them).

Run the check yourself with [`tools/strattac-parity/run.sh`](../tools/strattac-parity/README.md) and a checkout of the
original study code.

Not yet ported: the tutorial actions (PR 7) and the reducer's older `ACCEPT_RECOVERY`, `APPLY_MANUAL_RECOVERY` and
`REPRIORITISE_TASK` actions, which the original's own interface no longer sends.

## Duo mode: Relay Rescue

`RelayRescue.json` runs the StratTac engine's two-role mode (`"strattac": {"mode": "duo"}`): the study's game split
between a **strategic** player, who sends drone teams from the hub and answers requests, and a **tactical** player, who
chains each mission's drones through its tasks. Each seat is a person or the simple AI partner run on the server.

The rules live in `server/src/server/strattac/duo/` and leave the study engine untouched:

- **Four drone types** (Fast, Camera, Lifter, Medic) and six task types (`DuoRules.TASKS`). Every mission's tasks use
  exactly three types; the fourth is its `missingType`. Missions are bigger than the study's: 4 to 8 tasks by size
  (`sizeTasks`), so a team is usually 3 to 5 drones.
- **A clear corner.** Missions keep clear of the world's bottom right (`keepClear`, the corner from 860, 440), where the
  strategic screen shows the partner's screen over its map.
- **Discovered tasks.** A finished task can uncover one new task per mission (more likely after Recce, Thermal search
  and Area survey). Most need the missing type, so the tactical player has to ask for it. Their waiting penalty runs
  at double rate, and finishing one within 75 s earns a bonus. A discovery can bring one or two more tasks with it
  (`pDiscoverOneMore` 0.4, `pDiscoverTwoMore` 0.2), drawn from the mission's own three types, so a team that sent its
  spares home early may be short.
- **Sending drones home.** The tactical player can drag a drone from the dock (on the hub's side of the mission map) onto
  "Return to hub" at any time. Spares sent back help the strategic player with new missions, but leave the team
  exposed if more tasks turn up, so the two roles pull in slightly different directions.
- **Chains, no lockouts.** The tactical player gives each drone an ordered list of tasks; a task starts once every
  drone chained to it has arrived. `DuoPlanner` projects a plan's timeline and finish time and finds tasks that can
  never start (understaffed, or two chains waiting on each other).
- **Ownership.** Drones at the hub or flying home belong to the strategic player; drones sent to a mission belong to
  the tactical player until the mission ends or they are released.
- **Waves and the forecast.** Missions arrive in one-minute phases with their own intensity, size mix and missing-type
  mix. The strategic player's forecast shows the phase settings for the next two minutes, not the missions.
- **Seeds.** The same seed and the same actions at the same 0.1 s ticks give the same game.

Every value in `DuoRules` (duration, fleet, speeds, arrival rate, discovery chances, penalties) can be overridden in
the scenario's `strattac.duo` block.

### Rooms and the API

Many games run at once, each in a room (`DuoRooms`), all stepped by the simulator's main loop. A player is known only
by a random token for that game.

| Call | Does |
|---|---|
| `POST /strattac/room` `{"seats": {"strategic": "human", "tactical": "ai"}, "seed"?, "tutorial"?}` | Opens a room (each seat `human`, `ai` or `chat`); answers `roomId`, `seed` and a token per human seat. `tutorial: true` opens a practice round: one scripted mission, a slower AI, never recorded |
| `GET /strattac/state?room=<id>&token=<token>` | The room's state: missions, drones, requests, pings, score, reserve, forecast, a feed of recent actions, and `you` (the caller's role) |
| `POST /strattac/action` `{"room", "token", "type", ...}` | One action; the token decides the role, so a player can never act for the other seat |

Actions: `DUO_START`; `DUO_HOLD` (`on`; practice rounds only: the game stands still while the tour explains); strategic `DUO_DISPATCH` (`missionId` with `counts` per type from the hub, or `droneIds` of drones
at the hub or flying home; credits open requests for that mission); tactical `DUO_PLAN` (`missionId`, `chains`: drone id
to task ids in order), `DUO_PREVIEW` (the same, projected but not applied), `DUO_RELEASE` (`droneIds`), `DUO_REQUEST`
(`missionId`, `droneType`, `count`, `taskId`?), `DUO_CANCEL_REQUEST` (`requestId`); either role `DUO_PING` (`text`: one
of "On it", "Can't spare one", "Hurry please", "Thanks", "Send drones home when free", "Sending drones home"; the
strategic quick bar shows "Send drones home when free", "Can't spare one", "Hurry please", "Thanks" and the tactical one
"On it", "Sending drones home", "Hurry please", "Thanks") and `DUO_VIEW` (logs what a player looked at). A plan that gives
a task more drones of a type than it needs, or a drone a task that does not use its type, is refused.

Each room's events are written as it plays to `log/duo/<time>_<room>_<seed>.jsonl` (ignored by git); `"logDir"` in the
`strattac` block moves or turns off these files. When a player deploys a plan, the log also gets an `ai_plan_compare`
event: the projected finish of the player's plan next to the simple AI's plan for the same team at the same moment.

### Two players, and the AI stepping in

A visitor can play with the AI, be paired with a stranger, invite a friend, or play both roles on one computer.

- **Matchmaking:** `POST /strattac/match` `{"role": "strategic"|"tactical"|"either"}` puts the player in a waiting game
  whose open seat fits, or opens a game with the other seat open for the next player. Answers like `/strattac/room`,
  plus `"matched"`.
- **Invitation:** a room opened with both seats `human` gives a token per seat; the start screen shows a link to the
  other seat to send to a friend.
- **Starting:** each player presses Start (`DUO_START`); the game begins when both have, or 60 s after the first did.
- **The AI steps in** (`DuoRooms.supervise`): a seat nobody took within 60 s of the room opening goes to the AI
  (`reason: "no_partner"`), and so does a player whose page has not asked for the game for 20 s, before or during
  the game (`reason: "left"`). Each seat's state shows `kind`, `takenOver`, `reason`, `joined` and `ready`, so the
  partner is always told the truth; a player who comes back to a seat the AI took is told so. The state also carries
  `rev`, which changes with the seats, and `waitLeft` before the game (seconds to the next automatic step).
  The waits are `partnerWaitMs`, `silenceMs` and `startWaitMs` on `DuoRooms`.

### The visit: how-to-play, end questions and results

The `duoFlow` overlay takes a visitor through the game: the start screen (pick a role and partner), a practice round
(ticked by the first time; otherwise four how-to-play cards), the game, three questions, then the results. The top
bar's **Menu** leaves the game for the start screen.

- **Practice round** (`PRACTICE` in `panels/duo.js`): a short spotlight tour of the screen, like the study's tutorial,
  then one mission played step by step. Explaining steps have Next and hold the game (`DUO_HOLD`); action steps keep
  only the spotlit part usable and move on when the player has done it; watching steps move on when the AI partner
  has done its part.
- **The partner's screen** (`duoPartnerView`): the other role's map with what the partner is doing on it. The tactical
  player sees the whole map on the right with the strategic partner choosing teams and answering requests; the
  strategic player sees, over the bottom right of its map, the mission the tactical partner is planning, its plan
  building one assignment at a time, and, with nothing to do, each mission in turn ("Monitoring M2. Nothing to do").
  For an AI partner the state carries `partnerScreen` (from `DuoAI.activity`, read-only: it draws nothing from the
  game's random numbers); for a person, the view follows their latest move.
- **The tactical screen** has the drag-and-drop mission map above the planner (drone rows with their timelines, then
  the tasks): drag a drone onto a task to add it to the drone's chain.

- **Questions** (`DUO_ANSWERS` with `trust`, `understanding` and `demand`, each a whole number from 1 to 7, or
  `{"skip": true}`), once per player after the game: how much they trusted their partner, how well they understood
  what the partner was doing, and how mentally demanding the game was.
- **Results**: the team score, the share of other games it beat, a histogram of their scores, and the top ten under
  generated team names (for example "Swift Heron"). `DUO_ANSWERS` answers with this comparison, and the state carries it
  as `compare` once the player has answered.

Finished games and answers are kept in a results file, one JSON object per line, so the comparison survives restarts:
`{"type": "game", ...}` (date, room, team name, seed, seat kinds, actions per seat, score, summary, the plan comparison)
and `{"type": "answers", ...}` (date, room, role, partner kind, the three answers). Nothing identifies a person: no
address, browser or time of day. A game counts for the comparison only when a human seat sent at least one game action.
The file is `HARIS_DUO_RESULTS`, else the scenario's `"resultsFile"`, else `log/duo/results.jsonl`; `false` keeps results in
memory only. A hosted demo (`HARIS_HOSTED`) keeps them only when `HARIS_DUO_RESULTS` is set.

### The simple AI partners

`DuoAI` holds one partner per role. Both act through the same actions a player sends, after human-like delays drawn
from a generator seeded by the game, so an AI-with-AI game replays exactly. Their delays are scaled by `PACE`
(strategic 1.3, tactical 1.7) and by a further 1.3 in practice rounds. Both are reactive: neither plans ahead for the
other's needs.

- **Strategic.** 3 to 6 s after a mission arrives, it sends the most any one task needs of each type (chaining covers
  the rest), plus a spare of the type the hub can best afford on D and E missions. It waits while any type the mission
  uses is missing from the hub. It answers a request 2 to 5 s later with the nearest drone of that type (at the hub or
  flying home), and pings "Can't spare one" if there is none. When a waiting mission needs a type the hub has run out of,
  it pings "Send drones home when free" (at most every 30 s).
- **Tactical.** About a second per drone after its team or the mission's tasks change, it chains the drones greedily:
  discovered tasks first, then the most points per second of work, each with the drones that can get there soonest.
  It asks for any type it lacks. Once no remaining task needs a type, it sends those drones home but keeps one spare
  of each type (or all of them while another drone of that type is still working), unless the strategic partner asked
  for drones home in the last 40 s; then it sends them all and pings "Sending drones home".

`./gradlew -q duoBalance -Pgames=300 [-Pset="meanGap=30 pDiscoverUncover=0.5"]` plays AI-with-AI games headless and
prints the numbers the defaults were tuned on. With the defaults (bigger missions, one every 50 s on average), the AI
pair finishes about 67% of tasks (71% for missions that arrive at least 90 s before the end), about 54% of missions get
a discovered task, and three quarters of those need the missing type.

### The AI partner you can chat with

`DuoChat` is the simple AI with a voice. Its moves are made by the same `DuoAI` rules, unchanged, so any difference in
trust or understanding comes from the conversation, not from a better partner. It is offered in the lobby ("With an AI
you can chat with") only when the server has a Claude API key; the seat kind is `chat`, and the player is told it is an
AI (Claude).

- **Its moves, explained.** Each move gets a short line written from the rules ("Sent 1 Camera, 1 Lifter, 1 Medic to
  M1: enough of each type for its biggest task"). These cost nothing and are always true.
- **The player writes** (`DUO_CHAT {text}`, at most 300 characters). `ClaudeChat` sends Claude a short system prompt
  with the rules and its role, a summary of the live game and the recent chat, and answers in a sentence or two. It
  can act on a plain request with the tools its role has: `send_drones` (strategic), `request_drones` and
  `release_drones` (tactical). These go through the engine as the AI's seat.
- **Limits.** `HARIS_LLM_GAME_LIMIT` messages per game (default 20) and `HARIS_LLM_DAILY_LIMIT` per server per day
  (default 400). Over the daily limit it says so and keeps playing. If the API fails it says "I can't chat right now"
  once and keeps playing; the error goes to the room log only.
- **Settings.** `ANTHROPIC_API_KEY` (environment only, never in a file), `HARIS_LLM_MODEL` (default
  `claude-opus-5-5`; `claude-haiku-5-5` is the cheaper option), `HARIS_LLM_EFFORT` (default `low` for Opus, none for
  Haiku).
- **Data.** The chat goes in the room log, and with the results file a `chat` record per game keeps the conversation
  (with the date only). A fourth end question asks how much the chat helped (`chatHelp`, 1 to 7). Players are told
  that what they type goes to Anthropic and not to type personal details.

### Keeping the study safe

`tools/strattac-golden/check.sh` recomputes the study engine's mission plans, assistant cards, tactical plans and 40
scripted sessions and checks them against the outputs recorded when the port was verified against the original. CI
runs it, and `./gradlew test` runs the duo game's unit tests.

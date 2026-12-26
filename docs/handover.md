# Handover

One operator is responsible for a search that agents run. Each part of the work is a **seat**: two sectors, an image analyst and a pilot. The operator watches, answers a few questions that only they may answer, and can take any seat. While they have it, its agent writes down what they are doing. When they hand it back, the agent carries **their** plan on, and calls when it can't.

Open the scenario **Handover: mountain rescue on Striding Edge** from the launcher. Two walkers are missing on Helvellyn. Striding Edge runs between the two sectors, and the base can't see over it: on the south side a drone needs another one on the ridge to pass its link on. The walkers, the sheep and everything else that is warm are made up, and so are the thermal pictures. No Google Maps key is needed.

This is a first version. The agents go by simple rules that can be read in the code, not by a trained model, and nothing is learned about the operator from one plan to the next.

## Using it

1. **Brief me** on a seat asks its agent what is going on: how things stand, what changed since you last looked, what it would do next, and what to look out for. The map plays the last minute or so again in seven seconds. The agent goes on running the seat meanwhile.
2. **I have the seat** makes it yours. You can have one seat at a time.
   - In a sector, choose a drone and click an area to send it there, now or after its last order. **Place as relay** puts a drone where it passes the link on.
   - As the image analyst, say what each picture shows, or ask for a closer look.
   - As the pilot, fly the drone with the keys, as in [Flying one drone by hand](hand-flight.md).
3. **Your plan, as the agent has it** is what the agent has written down, while you make it: your orders, what they need, what you asked for, and the pattern it sees in the areas you pick.
4. **Hand back to the agent** gives the seat back. You can say which pattern it should go on with, or tell it to go its own way.

If you change nothing in a seat for 45 seconds, its agent offers to take it back. If the page closes while you fly, the agent takes the drone back.

### What the agent does with your plan

- **Orders** are carried out first.
- **The pattern** is how you choose areas: the likeliest first, along the foot of the ridge, from the low ground up, from the tops down, outwards from the last clue, or each next to the last. After every order the agent works out how well each pattern explains what you picked among the areas that were still open (Bayes' rule, in `Intent.java`). It carries a pattern on when you told it, or when you gave two orders or more and it is at least 50% sure. Otherwise it asks.
- **What the plan needs** is watched. When the relay has to leave to charge, the agent says so while there is still time, and offers ways to go on. If nobody answers, the drones that need the link hold where they are.
- **Flying** is read from the last 90 seconds. Going back and forth over a small place is a close search, which it finishes at your height. Following the ridge is carried on for up to 400 m. If it can't tell, it says so and the drone goes back to what it was doing.

Two settings, under **Agents and speed**, change this:

| Setting | Values |
|---|---|
| After a handback (`keepUp`) | `resume`: the agent goes back to its own way and drops your orders. `orders`: it carries your orders out and nothing more. `infer`: it carries your pattern on too |
| It calls about your plan (`calling`) | `never`: it settles things itself. `failed`: when something the plan needs fails, or it can't tell how to go on. `always`: also before every step of its own |

Whatever they are, only the operator sends the helicopter.

## The camera

The pictures are the browser's own sketch of the hills. If a [3D companion](companion.md) is connected, its pictures take the sketch's place. For Eardstapa, build the place first:

```
python3 tools/world/make_world.py server/web/terrain/Helvellyn.geojson
```

The terrain file has the real hills, and Red Tarn's outline from where they are flat. It has no paths or buildings, because it was made without OpenStreetMap.

## The scenario's `handover` block

Positions are in metres east and north of the middle of the place.

| Field | Meaning |
|---|---|
| `keepUp`, `calling` | The settings above. Default `infer` and `failed` |
| `height` | Search height in metres. Default 40 |
| `base`, `clue` | `[x, y]` of the base and of the last clue at the start |
| `ridge` | The line of the ridge, as points |
| `sectors` | Each with `id`, `name`, `areas`, and `relay` (`[x, y]`) if its agent should keep a relay there. An area has `id`, `name`, `box` (`[west, south, east, north]`) and `likely`, how likely the walkers are to be there |
| `drones` | One for each drone in the scenario's `agents`, in the same order: its `sector`, and its `battery` at the start (default 1) |
| `hidden` | What is on the ground: `kind` (`walker`, `sheep`, `rock` or `rucksack`), `at`, `score` (how sure the detector is from search height that it is a walker) and `close` (from near) |

An agent with `"model": "helicopter"` is the helicopter.

## Comparing the ways to carry on

```
cd server
./gradlew -q handoverRuns -Pruns=60
```

This plays whole missions without a server or a person. A scripted operator takes a sector, orders four searches by one of the patterns, with some strays, and hands back. The scores are defined in `HandoverRuns.java`. The planted patterns are ones that the agent knows of, so this shows that the machinery works. It says nothing about how well it reads people.

## Requests

`GET /handover/state` is everything the page shows. The others are `POST` with a JSON object. A refusal answers 409 with `{"error": "..."}`.

| Path | Body |
|---|---|
| `/handover/brief` | `seat`, and for the pilot `drone` |
| `/handover/leave` | nothing: ends the briefing |
| `/handover/take` | `seat`, `drone`. For the pilot it answers a `token` for [`/flight/stick`](hand-flight.md#requests) |
| `/handover/back` | `seat`, and if you like `pattern` (`likely`, `edge`, `low`, `high`, `clue`, `neighbour` or `own`) and `note` |
| `/handover/search` | `drone`, `area`, `after` (true to put it behind the other orders) |
| `/handover/relay` | `drone`, `x`, `y` |
| `/handover/judge` | `picture`, `verdict` (`walker`, `look`, `clue` or `nothing`) |
| `/handover/answer` | `call`, `option` (from 0) |
| `/handover/settings` | `keepUp`, `calling` |

## Logs

| Code | Meaning |
|---|---|
| `HOBRIEF`, `HOTAKE`, `HOBACK` | A briefing, a seat taken, a seat handed back (with how long it was held, the pattern told and the pattern read) |
| `HOORDER`, `HORELAY` | An order of the operator's, with the pattern read after it |
| `HOAGENT`, `HODONE`, `HOPLANEND` | The agent picks an area, an order is carried out, the operator's plan is finished |
| `HOREAD` | What the agent made of the flying |
| `HOPIC`, `HOJUDGE` | Something warm in a picture, and how it was judged |
| `HOCALL`, `HOANSWER` | The operator is asked, and answers (with how long it waited) |
| `HOREACH`, `HOSET` | The helicopter is there, the settings change |

## In the code

`server.handover.HandoverEngine` is the mission and knows nothing of the rest of HARIS. `HandoverController` puts HARIS's drones where the engine says, so the 3D companion and the recorder see them, and tells the engine where a drone flown by hand is. The page is `handover.html` with `app/handover/`.

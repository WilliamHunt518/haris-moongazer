# Several drones over mLRS (sketch)

A plan for later, not something we have built or flown. HARIS's side is ready: the [Drones page](real-vehicles.md#the-drones-page) takes one radio link per drone and lets each drone that has been set up join by itself. The radios are what is left to buy, configure and test.

The facts about mLRS come from its own [documentation](https://github.com/olliw42/mLRS-docu), read on 21 December 2026.

## One radio pair per drone

mLRS is a one-to-one link. Binding creates a key for [that particular pair of devices](https://github.com/olliw42/mLRS-docu/blob/master/docs/PRIVACY.md). A transmitter module can remember [ten receivers](https://github.com/olliw42/mLRS-docu/blob/master/docs/CONFIGID.md), but talks to one at a time. So each drone that is in the air needs its own module on the ground.

```
 Drone 1 ─ receiver )))   ((( module 1, in the remote ── Bluetooth or USB ──┐
 Drone 2 ─ receiver )))   ((( module 2, on the ground ── USB or WiFi/UDP ───┤ laptop: fleet.py ─ one adapter per link ─▶ HARIS
 Drone 3 ─ receiver )))   ((( module 3, on the ground ── USB or WiFi/UDP ───┘
```

| | Drone 1 | Drone 2 | Drone 3 |
|---|---|---|---|
| Number (`MAV_SYSID`), set on the Drones page | 1 | 2 | 3 |
| mLRS bind phrase | its own | its own | its own |
| Link on the Drones page, by USB | `COM5` | `COM6` | `COM7` |
| Link on the Drones page, by WiFi | `udpin:0.0.0.0:14551` | `udpin:0.0.0.0:14552` | `udpin:0.0.0.0:14553` |

- **Bind phrases.** Every pair starts with the same default phrase, `mlrs.0`, so new pairs can connect to each other's drones. Give each pair its own. Keep the phrases out of this repository.
- **USB or WiFi.** USB is the simplest: one cable per ground module, through a hub. Modules with a [wireless bridge](https://github.com/olliw42/mLRS-docu/blob/master/docs/WIRELESS_BRIDGE.md) can use WiFi instead. By default each makes its own network, and a laptop can join only one, so several modules should join one shared network and each send to its own UDP port. In that mode the default WiFi password contains the bind phrase, so change it.
- **Data rate.** The slowest mode (19 Hz) carries about [1,500 bytes a second down and 1,200 up](https://github.com/olliw42/mLRS#readme). The adapter asks for roughly 300 bytes a second, so flying fits. Reading a drone's 1,300 or so settings would take at least half a minute, which is one reason to set drones up by cable.

## What limits the number

1. **Sharing the air.** Different bind phrases make pairs hop between different frequencies, which reduces interference but doesn't rule it out. mLRS can guarantee separate frequencies for up to three systems ("[ortho](https://github.com/olliw42/mLRS-docu/blob/master/docs/FHSS_SHAPING.md)"), but only on wide bands such as 2.4 GHz, not on the 868 MHz our Matek modules use. How many pairs work side by side at 868 MHz has to be measured.
2. **Pilots.** Only a module in a remote carries sticks and a mode switch. HARIS never takes off or lands, and relies on a pilot who can take over, so as things stand every drone needs its own remote and pilot. Flying more drones than pilots needs a different safety plan, and the flying rules checked, before any more code.

For a dozen drones, one mesh radio or WiFi network for telemetry is likely to suit better than twelve mLRS pairs. HARIS wouldn't change: each drone would still be one link.

## Steps, when we want them

1. One drone: get module 1 talking to the laptop from inside the remote (Bluetooth or USB), and add it on the Drones page.
2. Give drone 2 its own bind phrase and ground module. Both on, props off: check that each joins as itself and that neither remote reaches the other drone.
3. Leave both on for ten minutes and compare lost packets with one on its own.
4. Only then two drones in the air, with a pilot each.

The Drones page already tells an mLRS module that is on, but has no drone yet, from a link where nothing is heard at all.

# HARIS for DJI (Mobile SDK v5)

An Android app that connects a DJI drone to HARIS through the [vehicle gateway](../docs/real-vehicles.md). It runs on the phone or tablet plugged into the DJI remote controller (or on a DJI RC Pro / RC Plus screen controller), reports the drone's position to HARIS 4 times a second, and flies the missions HARIS allocates using DJI's Virtual Stick, inside the mission's geofence and limits.

**Use:** civil research and search-and-rescue only (see [Rules and licences](../docs/real-vehicles.md#rules-and-licences)).

**Status:** written against DJI's MSDK v5 sample (5.21.0), not yet built or flown. Expect a few compile fixes the first time; follow the steps below in the simulator before any real flight.

This replaces the 2016 app in `../controller/` (DJI SDK v4, RabbitMQ), which is kept for reference only.

## Which drones

MSDK v5 supports, among others: Mini 3, Mini 3 Pro, Mini 4 Pro, Mavic 3 Enterprise / Thermal / Multispectral, Matrice 30 / 30T, Matrice 300 / 350 RTK, Matrice 4 series. Check DJI's current list at developer.dji.com before buying; consumer models such as the Air 3, Avata and Mavic 3 (non-Enterprise) are **not** supported.

Obstacle avoidance is **off** during Virtual Stick flight on most models (DJI only keeps it on the M30, M300/M350 and Mavic 3E/3M). Fly in open space, above obstacles, with a pilot watching.

## Build

1. Install Android Studio (Ladybug or newer).
2. Get a DJI app key: sign in at developer.dji.com, *Apps → Create App*, type **Mobile SDK**, package name **`org.haris.dji`**.
3. Put the key in your **home** Gradle properties, never in the repository:
   - Windows: `C:\Users\<you>\.gradle\gradle.properties`
   - macOS/Linux: `~/.gradle/gradle.properties`
   ```
   HARIS_DJI_APP_KEY=your-key-here
   ```
4. Open `controller-msdk5/` in Android Studio, let it sync (it downloads the DJI SDK from Maven Central), and run it on the phone (USB debugging on). Only 64-bit ARM devices are built for.

If DJI has released a newer SDK, change `djiSdk` in `app/build.gradle`; the SDK version should be recent enough for the drone's firmware.

## First run: in the DJI simulator only

The app won't hand control to HARIS until it has been **calibrated**, and calibration only runs in DJI's built-in simulator. Do this once per phone and drone model, with the **propellers off**.

1. Start HARIS on your PC and load a mission with real vehicles, e.g. **RealVehicles_Test**. Note your PC's address on the network (e.g. `192.168.1.20`); the phone must reach `http://192.168.1.20:44101`.
2. Power on the remote controller and drone, plug in the phone, open **HARIS for DJI**. Wait until it shows the product name and "DJI app key accepted".
3. Fill in **HARIS server** (`http://192.168.1.20:44101`) and a **Name**.
4. Press **Start simulator at the mission area**. The drone now thinks it is at the mission's centre.
5. Take off with the remote controller (simulated) and climb to about 15 m.
6. Press **Calibrate stick axes**. The drone moves briefly on each axis; the app works out which way is north and saves it.
7. Press **Connect to HARIS**. The drone appears on the HARIS map.
8. Press **Give HARIS control**, then auto-allocate in HARIS. The drone should fly to its task, hold when done, and follow the Hold / Return home / Resume buttons in its map popup.
9. Try taking over: move a stick. The app should say "Pilot has control" and HARIS should show "pilot". Press **Give HARIS control** to hand back.
10. Try link loss: stop the HARIS server. Within a few seconds the drone should hold (or return home, if the mission says `"linkLossAction": "rth"`).
11. Land with the remote controller, **Stop simulator**.

## Real flights

Checklist, every time:

- [ ] The calibration and steps 7 to 10 above worked in the simulator with this phone, drone and app version.
- [ ] The mission's `realVehicles.geofence` covers only the area you may fly in, and `maxAltitude` is within your permission (UK: 120 m maximum, less near people and buildings).
- [ ] You hold a Flyer ID and the Operator ID is on the drone (UK CAA), and the flight fits your category (open category: visual line of sight, distance from people). Automated flight may need an operational authorisation.
- [ ] Set the drone's own Return-to-Home altitude above the tallest obstacle, and its own altitude and distance limits, in DJI Fly / Pilot before starting.
- [ ] A pilot holds the remote controller for the whole flight, ready to take over (move a stick, or press Pause).
- [ ] HARIS and the phone are on a reliable network; the drone holds if HARIS goes quiet.

Then: take off by hand, climb to a safe height inside the geofence, **Connect to HARIS**, **Give HARIS control**. HARIS never takes off or lands.

## Video

To show the drone's camera in HARIS (View Scans), run the MediaMTX relay on the PC (`docker compose --profile feeds up`, or see [video-feeds](../docs/video-feeds.md)), fill in **Video relay** with `rtmp://192.168.1.20/drone1`, and press **Start video**. The app announces the feed to HARIS as `http://<pc>:8889/drone1/whep` (WebRTC, about half a second of delay). Some models only stream at 720p.

## How it works

| File | What it does |
|---|---|
| `HarisDjiApp.kt` | Starts the DJI SDK and registers the app key. |
| `Drone.kt` | The DJI side: position, altitude, heading, battery and flight state through `KeyManager`; Virtual Stick (`VirtualStickManager`, ground frame, velocity on the horizontal axes, position for altitude, angle for yaw); return to home; simulator; RTMP live stream. |
| `Adapter.kt` | The HARIS side: registers, sends telemetry at 4 Hz, flies the latest command at 10 Hz (fly towards the next waypoint at up to the mission speed, slow down near it, hold altitude), link-loss hold or RTH, stick calibration. |
| `Limits.kt`, `Geo.kt` | The mission's limits, checked again on the phone; distance and bearing helpers. |
| `Gateway.kt` | HTTP+JSON client for the gateway. |
| `MainActivity.kt`, `Prefs.kt` | The screen and saved settings. |

Manual control from the HARIS drone screen arrives as `velocity` commands; the app flies them with Virtual Stick for at most 1 s after it last heard one, clamped to the limits, and stops 2 s short of the fence. During manual control it talks to HARIS 10 times a second instead of 4.

Who is in control: the app flies for HARIS only between **Give HARIS control** and the pilot taking over. If the drone leaves the geofence while HARIS is flying, the app hands control back to the pilot. Commands are re-checked against the limits on the phone, and speed is capped at 10 m/s whatever the mission says.

Why calibration: DJI's documentation doesn't say clearly which Virtual Stick axis is north in the ground frame, and getting it wrong would fly the drone the wrong way. The app measures it in the simulator instead of guessing.

## Licence

The app's code is MIT, like the rest of HARIS. The DJI Mobile SDK it downloads is DJI's, under DJI's developer terms.

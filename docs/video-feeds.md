# Camera and video feeds

Drones can carry a camera feed that the operator watches in **View Scans** (Modern look), next to the scans. A feed can be a recorded video or a live stream. While watching, the operator can **take a snapshot**: the frame becomes a scan in "To review", with any detection boxes showing at that moment, and can be classified like a scan.

The HARIS server never handles video. It keeps a list of feeds (where each one plays from, and which drone carries it) and logs what the operator does with them. Live video goes straight from a stream relay to the browser.

```
recorded:  browser  ◀──  server/web/videos/...mp4  (+ .detections.json track)
live:      drone / phone / simulator ──RTSP, RTMP, SRT──▶ MediaMTX ──WebRTC (WHEP), HLS──▶ browser
           HARIS server: only the feed list (scenario "cameraFeeds" or POST /feeds) and the logs
```

Try it: launch page, **Resolution study**, variant **With camera feeds** (`VideoFeeds_Demo.json`). Three drones carry recorded feeds. These are **illustrative**: each is a slow virtual camera pass over one of the staged scan images, made by `tools/feeds/make_feed_clips.py`, and the viewer says so.

## In the viewer

- **Camera feeds** are listed above the scans. Recorded feeds have Play/Pause; live ones show a red Live chip. Details shows the drone and its current position.
- **Take snapshot** (or `S`) adds the shown frame to "To review" as `S1`, `S2`, ... with the camera, drone, mission time and video time. Snapshots stay in that browser; decisions on them are logged (below).
- **Detection boxes** on a recorded feed follow the video's clock, from a track file (below). `B` toggles them.
- A live feed that drops reconnects by itself every 2 seconds.

## Scenario key `cameraFeeds`

```json
"cameraFeeds": [
  { "id": "cam1", "agent": "UAV-1", "label": "Drone 1 camera", "kind": "file",
    "src": "videos/feeds/feed-1.mp4", "detections": "videos/feeds/feed-1.detections.json", "simulated": true },
  { "id": "live1", "agent": "UAV-2", "kind": "whep", "src": "http://${host}:8889/live1/whep" }
]
```

| Field | Meaning |
|---|---|
| `id` | Unique name. Made up (`feed-1`, ...) when missing. |
| `agent` | The drone carrying the camera, e.g. `UAV-1` (drones are numbered in the order the scenario lists them). Optional. |
| `label` | Name in the viewer. Defaults to "`<agent>` camera". |
| `kind` | `file` (an MP4 or WebM by URL), `whep` (WebRTC, under a second of delay), `hls` (plays in browsers with native HLS, such as Safari, or when hls.js is loaded), or `mjpeg` (for example ROS `web_video_server`). Guessed from `src` when missing. |
| `src` | A path under `server/web/`, or an `http(s)` URL. `${host}` is replaced by the host name the browser loaded HARIS from, so one scenario works on any machine. |
| `detections` | Optional time-synced boxes for a `file` feed (below). |
| `simulated` | `true` shows the "Illustrative" note on the feed and its snapshots. |
| `loop` | `false` stops a recorded feed at its end. Default: loops. |

The list resets when a scenario loads.

## Detection tracks

A track is a JSON file next to the video:

```json
{ "fps": 5, "frames": [ { "t": 0.0, "detections": [ { "label": "person", "score": 0.93, "box": [0.54, 0.41, 0.08, 0.14] } ] }, ... ] }
```

`t` is seconds into the video, and boxes use the viewer's format (`[x, y, w, h]` as fractions of the frame). The viewer shows the latest frame at or before the current time, for up to 1.5 frame intervals. A detector run over a video can write this file offline, as `tools/detect/detect_scans.py` does for scans.

## Live streams with MediaMTX

[MediaMTX](https://github.com/bluenviron/mediamtx) (MIT licence, one binary) takes streams in over RTSP, RTMP, SRT or WebRTC and serves them to browsers over WebRTC and HLS. Settings for HARIS are in `tools/feeds/mediamtx.yml`.

1. Start it, either `docker compose --profile feeds up mediamtx` (from `server/`), or download the binary for your system from the MediaMTX releases and run `mediamtx tools/feeds/mediamtx.yml`.
2. Start HARIS and load a mission.
3. Publish a stream and add it to the mission. For a test without a drone:
   ```
   tools/feeds/push_test_stream.sh            # loops feed-1.mp4 to rtsp://localhost:8554/live1 and adds it for UAV-4
   ```
   From a real source, publish to `rtsp://<pc>:8554/<name>` or `rtmp://<pc>/<name>` (DJI's live-stream option uses RTMP), then add the feed:
   ```
   curl -X POST http://localhost:44101/feeds -H 'Content-Type: application/json' \
        -d '{"id":"live1","agent":"UAV-2","kind":"whep","src":"http://${host}:8889/live1/whep"}'
   ```
4. Open View Scans; the feed is listed with a Live chip.

Viewing from another machine needs TCP 8889 and UDP 8189 open on the MediaMTX machine. If the video doesn't connect, add that machine's address to `webrtcAdditionalHosts` in the settings file. WebRTC needs H.264 without B-frames (or VP8/VP9/AV1); `push_test_stream.sh` shows the ffmpeg settings.

Snapshots work for recorded feeds served by HARIS and for WebRTC feeds. An MJPEG feed from another server cannot be captured unless that server allows it (CORS).

## REST

| Method and path | Body | Purpose |
|---|---|---|
| `GET /feeds` | | The current feeds (also in `state.json` as `cameraFeeds`). |
| `POST /feeds` | a feed, as in the table above | Add a feed, or replace the one with the same `id`. Off in the online demo. |
| `DELETE /feeds/<id>` | | Remove a feed. Off in the online demo. |
| `POST /feeds/log` | `{event, feed, snapshot, decision, videoTime}` | Log a snapshot or a decision on one. The viewer calls this. |

## Logs

| Code | When | Fields |
|---|---|---|
| `FEEDADD`, `FEEDDEL` | A feed is added or removed at run time | id, agent, kind |
| `FEEDEV` | A snapshot is taken, or a snapshot is classified | event (`snapshot` or `decision`), feed, snapshot id, decision, video time, drone, drone position |

## Making the demo clips again

```
python3 tools/feeds/make_feed_clips.py
```

Needs Pillow and ffmpeg. It writes `server/web/videos/feeds/feed-<n>.mp4` (H.264, 1280×720, 15 fps, 20 s, under 1 MB each) and the matching tracks, using the boxes in `server/web/images/detections.json`. The file names are neutral on purpose, because scan file names give away the ground truth.

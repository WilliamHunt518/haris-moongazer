#!/usr/bin/env bash
# Publishes a looping test camera stream to MediaMTX and adds it to the running HARIS mission as a live feed.
# Use it to check the live-feed path end to end without a drone.
#
#   tools/feeds/push_test_stream.sh [path] [video] [agent]
#     path   MediaMTX path, default live1
#     video  file to loop, default server/web/videos/feeds/feed-1.mp4
#     agent  drone id to attach the feed to, default UAV-4
#
# Needs ffmpeg, MediaMTX running (docker compose up mediamtx, or the binary with tools/feeds/mediamtx.yml), and the
# HARIS server with a mission loaded (the feed list is reset when a scenario loads). HARIS_URL and MEDIAMTX_HOST
# change the addresses (defaults http://localhost:44101 and localhost).
set -euo pipefail
cd "$(dirname "$0")/../.."
P=${1:-live1}
VIDEO=${2:-server/web/videos/feeds/feed-1.mp4}
AGENT=${3:-UAV-4}
HARIS_URL=${HARIS_URL:-http://localhost:44101}
MTX=${MEDIAMTX_HOST:-localhost}

# Tell HARIS about the feed. "${host}" is filled in by each browser with the host it loaded HARIS from.
curl -sf -X POST "$HARIS_URL/feeds" -H 'Content-Type: application/json' \
  -d "{\"id\":\"$P\",\"agent\":\"$AGENT\",\"label\":\"$AGENT live camera\",\"kind\":\"whep\",\"src\":\"http://\${host}:8889/$P/whep\"}" >/dev/null \
  && echo "Added feed $P to HARIS ($HARIS_URL)" || echo "Could not add the feed to HARIS at $HARIS_URL (is a mission loaded?)" >&2

# WebRTC needs H.264 without B-frames, so re-encode rather than copy
echo "Publishing $VIDEO to rtsp://$MTX:8554/$P (Ctrl+C to stop)"
exec ffmpeg -hide_banner -loglevel warning -re -stream_loop -1 -i "$VIDEO" -an \
  -c:v libx264 -preset veryfast -tune zerolatency -bf 0 -g 30 -pix_fmt yuv420p \
  -f rtsp -rtsp_transport tcp "rtsp://$MTX:8554/$P"

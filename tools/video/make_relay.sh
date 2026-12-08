#!/bin/bash
# Record the Relay Rescue demo video (about 2 minutes): both players' screens of one two-player game, cut together.
# Needs a running server (cd server && ./gradlew run), Node with Playwright, ffmpeg. The map is Google's terrain when the
# server has a Maps key (HARIS_MAPS_KEY) and a plain grid otherwise; each run loads the map a handful of times.
# The results screen compares the team with earlier games on the same server (log/duo/results.jsonl); on a fresh
# server it says "the first team on the board".
# Output: $HARIS_VIDEO_OUT/relay-rescue-demo.mp4 and relay-rescue-demo-poster.png
set -euo pipefail
cd "$(dirname "$0")"
OUT=${HARIS_VIDEO_OUT:-$PWD/out}; export HARIS_VIDEO_OUT=$OUT; mkdir -p "$OUT"
node card.js '[{"name":"relay_title","q":{"k":"Two-player game","t":"<b>Relay Rescue</b>: drone search and rescue for two"}},{"name":"relay_end","q":{"k":"Relay Rescue","t":"Play online, with the AI or a friend","u":"haris-moongazer.fly.dev<small>github.com/WilliamHunt518/haris-moongazer</small>"}}]'
node relay.js
python3 assemble.py "$OUT/relay-rescue-demo.mp4" "$OUT/relay_title.png:2.5" "$OUT/relay_raw.mp4" "$OUT/relay_end.png:3.5"
# Poster: the tactical player's plan, from the moment relay.js marked
T=$(python3 -c "import json;print(json.load(open('$OUT/relay_raw.marks.json'))['marks'].get('poster',30)+2.1)")
ffmpeg -loglevel error -y -ss "$T" -i "$OUT/relay-rescue-demo.mp4" -frames:v 1 "$OUT/relay-rescue-demo-poster.png"
echo "Video: $OUT/relay-rescue-demo.mp4"

#!/bin/bash
# Record the Variable Information Quality clip for the site (site/media/resolution.mp4 and its poster): a scan arrives,
# the operator opens it, requests a high-resolution image, opens that and classifies it. It is recorded live, so it
# needs a server: by default the hosted demo, through its gateway (one player seat for about a minute), whose map has a
# key. HARIS_LIVE_URL points it at another gateway, for example a local one on http://localhost:8080.
set -euo pipefail
cd "$(dirname "$0")"
export HARIS_URL=${HARIS_LIVE_URL:-https://haris-moongazer.fly.dev} HARIS_GATEWAY=1 HARIS_MAX_SPEED=${HARIS_MAX_SPEED:-2}
export HARIS_STUDY_LOOK=modern
OUT=${HARIS_VIDEO_OUT:-$PWD/out}; export HARIS_STUDY_OUT=$OUT/studies
N=paper-visualisation-quality-high-res-request
node studies.js $N
M=../../site/media; mkdir -p $M
ffmpeg -loglevel error -y -i "$HARIS_STUDY_OUT/$N.mp4" -vf scale=1280:-2 -an -c:v libx264 -preset slow -crf 28 -pix_fmt yuv420p -movflags +faststart $M/resolution.mp4
T=$(python3 -c "import json,sys;print(json.load(open(sys.argv[1]))['marks'].get('highres',1))" "$HARIS_STUDY_OUT/$N.marks.json")
ffmpeg -loglevel error -y -ss "$T" -i $M/resolution.mp4 -frames:v 1 -c:v libwebp -quality 78 $M/resolution.webp

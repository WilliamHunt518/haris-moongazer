#!/bin/bash
# Record the Moongazer site's operator-at-work clips live, in the Moongazer look with a visible cursor:
#   site/media/scout_live.mp4  scouting: the operator opens possible casualties while the image is still blurry and decides
#   site/media/prog_live.mp4   drone programmer: zoomed in on the swarm, the operator adds waypoints as it runs
#   site/media/resolution.mp4  image scans: a find, its compressed image, a high-resolution request, then classifying
# Each has a .webp poster. Recorded on the hosted demo through its gateway (its map has a key), one player seat for a
# few minutes; HARIS_LIVE_URL points it at another gateway. Runs at no more than 2x.
set -euo pipefail
cd "$(dirname "$0")"
export HARIS_URL=${HARIS_LIVE_URL:-https://haris-moongazer.fly.dev} HARIS_GATEWAY=1 HARIS_MAX_SPEED=${HARIS_MAX_SPEED:-2} HARIS_STUDY_LOOK=modern
OUT=${HARIS_VIDEO_OUT:-$PWD/out}; export HARIS_STUDY_OUT=$OUT/studies
M=../../site/media; mkdir -p $M
web(){ [[ -f "$HARIS_STUDY_OUT/$1.mp4" ]] || { echo "no $1"; return 0; }
  ffmpeg -loglevel error -y -i "$HARIS_STUDY_OUT/$1.mp4" -vf scale=1280:-2 -an -c:v libx264 -preset slow -crf 28 -pix_fmt yuv420p -movflags +faststart $M/$2.mp4
  ffmpeg -loglevel error -y -ss "$3" -i $M/$2.mp4 -frames:v 1 -c:v libwebp -quality 78 $M/$2.webp; }
mark(){ [[ -f "$HARIS_STUDY_OUT/$1.marks.json" ]] || { echo 1; return; }; python3 -c "import json,sys;print(json.load(open(sys.argv[1]))['marks'].get(sys.argv[2],1))" "$HARIS_STUDY_OUT/$1.marks.json" "$2"; }
for c in feature-scout-user feature-programmer-tasks paper-visualisation-quality-high-res-request; do
  for try in 1 2; do node studies.js $c && break; echo "retry $c"; sleep 20; done || true
done
web feature-scout-user scout_live "$(mark feature-scout-user open1)"
web feature-programmer-tasks prog_live "$(mark feature-programmer-tasks second)"
web paper-visualisation-quality-high-res-request resolution "$(mark paper-visualisation-quality-high-res-request highres)"

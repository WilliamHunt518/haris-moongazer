#!/bin/bash
# Record the Moongazer site's operator-at-work clips live, in the Moongazer look with a visible cursor:
#   site/media/scout_live.mp4  scouting: the operator opens possible casualties while the image is still blurry and decides
#   site/media/prog_live.mp4   drone programmer: zoomed in on the swarm, the operator adds waypoints as it runs
#   site/media/resolution.mp4  variable information quality: an excerpt of the scouting clip, where the operator opens a
#                              blurry image, watches it sharpen and decides early
# Each has a .webp poster. Recorded on the hosted demo through its gateway (its map has a key), one player seat for a
# few minutes; HARIS_LIVE_URL points it at another gateway. Runs at no more than 2x.
set -euo pipefail
cd "$(dirname "$0")"
export HARIS_URL=${HARIS_LIVE_URL:-https://haris-moongazer.fly.dev} HARIS_GATEWAY=1 HARIS_MAX_SPEED=${HARIS_MAX_SPEED:-2} HARIS_STUDY_LOOK=modern HARIS_REAL_TIME=1
OUT=${HARIS_VIDEO_OUT:-$PWD/out}; export HARIS_STUDY_OUT=$OUT/studies
M=../../site/media; mkdir -p $M
web(){ [[ -f "$HARIS_STUDY_OUT/$1.mp4" ]] || { echo "no $1"; return 0; }
  ffmpeg -loglevel error -y -i "$HARIS_STUDY_OUT/$1.mp4" -vf scale=1280:-2 -an -c:v libx264 -preset slow -crf 28 -pix_fmt yuv420p -movflags +faststart $M/$2.mp4
  ffmpeg -loglevel error -y -ss "$3" -i $M/$2.mp4 -frames:v 1 -c:v libwebp -quality 78 $M/$2.webp; }
mark(){ [[ -f "$HARIS_STUDY_OUT/$1.marks.json" ]] || { echo 1; return; }; python3 -c "import json,sys;print(json.load(open(sys.argv[1]))['marks'].get(sys.argv[2],1))" "$HARIS_STUDY_OUT/$1.marks.json" "$2"; }
# Arguments name the clips to record (default: both); the others keep their current files
CLIPS=("$@"); [ ${#CLIPS[@]} -eq 0 ] && CLIPS=(feature-scout-user feature-programmer-tasks)
for c in "${CLIPS[@]}"; do
  for try in 1 2; do node studies.js $c && break; echo "retry $c"; sleep 20; done || true
done
web feature-scout-user scout_live "$(mark feature-scout-user open1)"
web feature-programmer-tasks prog_live "$(mark feature-programmer-tasks second)"
# The excerpt: from just before the first image is opened to just after the decision
if [[ -f "$HARIS_STUDY_OUT/feature-scout-user.mp4" ]]; then  # only when the scouting clip was just recorded
  T=$(python3 -c "import sys;print(max(0,float(sys.argv[1])-1.8))" "$(mark feature-scout-user open1)")
  ffmpeg -loglevel error -y -ss "$T" -i $M/scout_live.mp4 -t 9 -an -c:v libx264 -preset slow -crf 28 -pix_fmt yuv420p -movflags +faststart $M/resolution.mp4
  ffmpeg -loglevel error -y -ss 3.5 -i $M/resolution.mp4 -frames:v 1 -c:v libwebp -quality 78 $M/resolution.webp
fi

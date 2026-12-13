#!/bin/bash
# Record the Moongazer site's "Sea, air and land" clips live, in the Moongazer look with a visible pointer:
#   site/media/sal_village.mp4 Lyndhurst (road map): a village, drones and trucks only
#   site/media/sal_cliffs.mp4  Beachy Head (satellite): clifftop truck; the operator draws patrols for the boats
#   site/media/sal_lake.mp4    Windermere (satellite): boats reach reports on the lake, a truck one in the village
# In each the operator turns on Roads and water, pans, draws a search area over each report and allocates them; the drones fly out
# (4x, labelled), the operator triages the first scans and the trucks and boats plan routes over the terrain (4x).
# Each has a .webp poster. Recorded on the hosted demo through its gateway (its map has a key), one player seat for
# about 6 minutes; HARIS_LIVE_URL points it at another gateway. Arguments name the clips (default: all three).
set -euo pipefail
cd "$(dirname "$0")"
export HARIS_URL=${HARIS_LIVE_URL:-https://haris-moongazer.fly.dev} HARIS_GATEWAY=1 HARIS_MAX_SPEED=${HARIS_MAX_SPEED:-4} HARIS_STUDY_LOOK=modern HARIS_REAL_TIME=1
OUT=${HARIS_VIDEO_OUT:-$PWD/out}; export HARIS_STUDY_OUT=$OUT/studies
M=../../site/media; mkdir -p $M
CLIPS=("$@"); [ ${#CLIPS[@]} -eq 0 ] && CLIPS=(feature-sal-village feature-sal-cliffs feature-sal-lake)
for c in "${CLIPS[@]}"; do
  for try in 1 2; do node studies.js $c && break; echo "retry $c"; sleep 20; done || true
  f=$HARIS_STUDY_OUT/$c.mp4; [[ -f $f ]] || { echo "no $c"; continue; }
  n=sal_${c#feature-sal-}
  ffmpeg -loglevel error -y -i "$f" -vf scale=1280:-2 -an -c:v libx264 -preset slow -crf 28 -pix_fmt yuv420p -movflags +faststart $M/$n.mp4
  # poster: the moment the routes are being followed
  T=$(python3 -c "import json,sys;m=json.load(open(sys.argv[1]));print(max(0,m['duration']-2))" "$HARIS_STUDY_OUT/$c.marks.json")
  ffmpeg -loglevel error -y -ss "$T" -i $M/$n.mp4 -frames:v 1 -c:v libwebp -quality 78 $M/$n.webp
done

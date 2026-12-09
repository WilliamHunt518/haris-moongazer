#!/bin/bash
# Record the LinkedIn banner shot (banner.js): stills and a 12 s clip in the Moongazer look, on satellite imagery and on
# the road map, with the Explored and Hazard overlays on. Writes them to stills/banner/ at the top of the repository,
# outside the published site. HARIS_URL can point at the Pages demo so the map has a key; it loads the map once.
set -euo pipefail
cd "$(dirname "$0")"
OUT=${HARIS_VIDEO_OUT:-$PWD/out}; export HARIS_VIDEO_OUT=$OUT; mkdir -p "$OUT"
node banner.js
S=../../stills/banner; mkdir -p $S
cp "$OUT"/banner/banner_*.png $S/
for t in satellite roadmap; do
  ffmpeg -loglevel error -y -i "$OUT/banner/banner_$t.mp4" -an -c:v libx264 -preset slow -crf 20 -pix_fmt yuv420p -movflags +faststart $S/banner_$t.mp4
done
ls -la $S

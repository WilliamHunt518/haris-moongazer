#!/bin/bash
# Record the operator-lens loops for the site: site/media/lensloop_<setting>.mp4 and .webp for none, uncertainty,
# commsrange, prediction, explored and hazard. Each is the same 24 s of the same recorded run at the same zoom with
# only that lens on, so a page can switch between them seamlessly. HARIS_URL can point at the Pages demo so the map
# has a key; each loop loads the map once.
set -euo pipefail
cd "$(dirname "$0")"
OUT=${HARIS_VIDEO_OUT:-$PWD/out}; export HARIS_VIDEO_OUT=$OUT; mkdir -p "$OUT"
SET=("$@"); [ ${#SET[@]} -eq 0 ] && SET=(none uncertainty commsrange prediction explored hazard)  # or just the settings named
# One at a time: parallel page loads have made Google Maps fail to load
node clips.js "${SET[@]/#/lensloop_}"
M=../../site/media; mkdir -p $M
for n in "${SET[@]}"; do
  ffmpeg -loglevel error -y -i "$OUT/site/lensloop_${n}_raw.mp4" -vf scale=1280:-2 -an -c:v libx264 -preset slow -crf 28 -pix_fmt yuv420p -movflags +faststart $M/lensloop_$n.mp4
  ffmpeg -loglevel error -y -ss 0.5 -i $M/lensloop_$n.mp4 -frames:v 1 -c:v libwebp -quality 78 $M/lensloop_$n.webp
done

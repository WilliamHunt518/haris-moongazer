#!/bin/bash
# Record only the operator-lens clips for the site (site/media/lenses.mp4 and lens_*.mp4, with posters).
# Needs what make.sh needs; HARIS_URL can point at the Pages demo so the map has a key.
set -euo pipefail
cd "$(dirname "$0")"
OUT=${HARIS_VIDEO_OUT:-$PWD/out}; export HARIS_VIDEO_OUT=$OUT; mkdir -p "$OUT"
# One at a time: parallel page loads have made Google Maps fail to load
node clips.js lenses lens_uncertainty lens_explored lens_hazard
M=../../site/media; mkdir -p $M
for n in lenses lens_uncertainty lens_explored lens_hazard; do
  ffmpeg -loglevel error -y -i "$OUT/site/${n}_raw.mp4" -vf scale=1280:-2 -an -c:v libx264 -preset slow -crf 28 -pix_fmt yuv420p -movflags +faststart $M/$n.mp4
  ffmpeg -loglevel error -y -ss 0.5 -i $M/$n.mp4 -frames:v 1 -c:v libwebp -quality 78 $M/$n.webp
done

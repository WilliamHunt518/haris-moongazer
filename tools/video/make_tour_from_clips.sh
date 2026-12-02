#!/bin/bash
# Build the site's feature tour (site/media/tour.mp4) from the feature clips already in site/media, cross-dissolved,
# straight into the features with no launch page. No recording, so it needs only ffmpeg. Re-run after the clips change.
set -euo pipefail
cd "$(dirname "$0")"
OUT=${HARIS_VIDEO_OUT:-$PWD/out}; mkdir -p "$OUT"
M=../../site/media
CLIPS=(${HARIS_TOUR_CLIPS:-pfm_live tri scout heat_lens prog_c heat_teams})
python3 assemble.py "$OUT/tour_from_clips.mp4" $(for n in "${CLIPS[@]}"; do echo "$M/$n.mp4"; done)
ffmpeg -loglevel error -y -i "$OUT/tour_from_clips.mp4" -vf scale=1600:-2 -an -c:v libx264 -preset slow -crf 26 -pix_fmt yuv420p -movflags +faststart $M/tour.mp4
ffmpeg -loglevel error -y -ss 1 -i $M/tour.mp4 -frames:v 1 -c:v libwebp -quality 80 $M/tour.webp
echo "Tour: $M/tour.mp4 ($(ffprobe -v error -show_entries format=duration -of csv=p=0 $M/tour.mp4) s)"

#!/bin/bash
# Record the feature tour in the classic look (the interface the studies ran on), captioned, for the personal website.
# Writes site/media/tour_classic.mp4 and its poster. Needs Node with Playwright and ffmpeg, plus either a running server
# (cd server && ./gradlew run) or HARIS_URL pointing at a deployed demo, for example the Pages one, whose map has a key:
#   HARIS_URL=https://williamhunt518.github.io/haris-moongazer/app tools/video/make_tour_classic.sh
set -euo pipefail
cd "$(dirname "$0")"
OUT=${HARIS_VIDEO_OUT:-$PWD/out}; export HARIS_VIDEO_OUT=$OUT; mkdir -p "$OUT"
export HARIS_LOOK=classic
J=${HARIS_VIDEO_JOBS:-2}
SCENES=(pfm lens triage scout heat prog)
for ((i=0;i<${#SCENES[@]};i+=J)); do
  for n in "${SCENES[@]:i:J}"; do node long.js "$n" & done; wait
done
python3 assemble.py "$OUT/haris-classic-tour.mp4" $(for n in "${SCENES[@]}"; do echo "$OUT/seg_long_$n.mp4"; done)
M=../../site/media; mkdir -p $M
python3 - "$OUT/haris-classic-tour.mp4" "$M/tour_classic.mp4" <<'PY'
import subprocess,sys
subprocess.check_call(['ffmpeg','-loglevel','error','-y','-i',sys.argv[1],'-vf','scale=1600:-2','-an','-c:v','libx264','-preset','slow','-crf','26','-pix_fmt','yuv420p','-movflags','+faststart',sys.argv[2]])
PY
ffmpeg -loglevel error -y -ss 4 -i $M/tour_classic.mp4 -frames:v 1 -c:v libwebp -quality 80 $M/tour_classic.webp
echo "Tour in $OUT/haris-classic-tour.mp4 and $M/tour_classic.mp4"

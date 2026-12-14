#!/bin/bash
# The site's feature tour (site/media/tour.mp4), in Will's order: a quick allocation, sea/air/land, both heatmaps,
# package delivery, scans, more sea/air/land, each with a plain title. Records one live clip on the hosted demo (the
# Lyndhurst allocation and trucks, one map load); the rest comes from the clips already in site/media (build_tour.py).
set -euo pipefail
cd "$(dirname "$0")"
export HARIS_URL=${HARIS_LIVE_URL:-https://haris-moongazer.fly.dev} HARIS_GATEWAY=1 HARIS_MAX_SPEED=${HARIS_MAX_SPEED:-4} HARIS_STUDY_LOOK=modern HARIS_REAL_TIME=1
OUT=${HARIS_VIDEO_OUT:-$PWD/out}; export HARIS_STUDY_OUT=$OUT/studies
for try in 1 2; do node studies.js feature-sal-reel-village && break; echo retry; sleep 20; done
python3 build_tour.py "$HARIS_STUDY_OUT" ../../site/media

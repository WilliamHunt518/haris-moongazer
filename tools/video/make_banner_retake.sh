#!/bin/bash
# Record the LinkedIn banner retake stills (banner_retake.js): the AAMAS scan pop-up in the classic look and the
# package delivery run in the modern look on satellite. Writes them to stills/retake/ at the top of the repository,
# outside the published site. HARIS_URL can point at the Pages demo so the map has a key; each shot loads the map once.
set -euo pipefail
cd "$(dirname "$0")"
OUT=${HARIS_VIDEO_OUT:-$PWD/out}; export HARIS_VIDEO_OUT=$OUT; mkdir -p "$OUT"
node banner_retake.js "$@"
S=../../stills/retake; mkdir -p $S
cp "$OUT"/retake/*.png $S/
ls -la $S

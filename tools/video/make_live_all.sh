#!/bin/bash
# Everything recorded live on the hosted demo, one after the other so it holds a single player seat: the per-study
# clips for the demo and paper pages (classic look), then the Moongazer site's operator-at-work clips (modern look).
set -uo pipefail
cd "$(dirname "$0")"
./make_studies.sh; s=$?
./make_feature_clips.sh; f=$?
exit $(( s || f ))

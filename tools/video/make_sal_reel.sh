#!/bin/bash
# Record the Moongazer home page's moving footage live, in the Moongazer look with a visible pointer, and cut it:
#   site/media/sal_reel.mp4      one Sea, air and land video: Lyndhurst (trucks on village roads), Beachy Head (boats
#                                patrolling the cliffs), Windermere (boats taking the water reports); in each the operator
#                                pans, draws or allocates, then the vehicles go to work (4x, labelled)
#   site/media/hero_<area>.mp4   map-only loops of the vehicles at work, the backdrop at the top of the page
#   site/media/overview.mp4      the top video: overview_base.mp4 plus two of those shots
#   site/media/roles.mp4         Multiple roles: the hurricane-response use case on two screens, operator and analyst
# Recorded on the hosted demo through its gateway (its map has a key), one player seat for about 8 minutes and five
# map loads (the roles clip loads the map twice). Arguments name the clips (default: all four).
set -euo pipefail
cd "$(dirname "$0")"
export HARIS_URL=${HARIS_LIVE_URL:-https://haris-moongazer.fly.dev} HARIS_GATEWAY=1 HARIS_MAX_SPEED=${HARIS_MAX_SPEED:-4} HARIS_STUDY_LOOK=modern HARIS_REAL_TIME=1
OUT=${HARIS_VIDEO_OUT:-$PWD/out}; export HARIS_STUDY_OUT=$OUT/studies
M=../../site/media; mkdir -p $M
CLIPS=("$@"); [ ${#CLIPS[@]} -eq 0 ] && CLIPS=(feature-sal-reel-village feature-sal-reel-cliffs feature-sal-reel-lake feature-roles)
for c in "${CLIPS[@]}"; do
  for try in 1 2; do node studies.js $c && break; echo "retry $c"; sleep 20; done || true
done
python3 cut_sal_reel.py "$HARIS_STUDY_OUT" $M

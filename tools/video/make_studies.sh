#!/bin/bash
# Record the per-study demo clips live (studies.js), then make posters, loops and the web copies (finish_studies.py)
# and rebuild the demo pages (build_demo_pages.py). Takes about 40 minutes, mostly real-time recording.
# Needs: a running server with PRISM for the predictive-model clips
#   (cd server && PRISM_HOME=/path/to/prism ./gradlew run), Node with Playwright, ffmpeg, Python 3.
# The map is Google's when the server has a Maps key and a plain grid otherwise.
# Usage: tools/video/make_studies.sh [deliverables dir] [clip ...]   (default: every clip, into out/study-videos)
set -euo pipefail
cd "$(dirname "$0")"
export HARIS_STUDY_OUT=${HARIS_STUDY_OUT:-$PWD/out/studies}
# Every simulation runs at 1x and the operator's actions play at real time; quiet stretches are sped up (at most 4x,
# unless HARIS_MAX_SPEED says otherwise) with the speed shown on screen
export HARIS_MAX_SPEED=${HARIS_MAX_SPEED:-4} HARIS_REAL_TIME=1
# HARIS_LIVE_URL records on the hosted demo through its gateway (its map has a key), one player seat at a time
if [[ -n "${HARIS_LIVE_URL:-}" ]]; then export HARIS_URL=$HARIS_LIVE_URL HARIS_GATEWAY=1; fi
DST=${1:-$PWD/out/study-videos}; shift || true
CLIPS=("$@")
if [ ${#CLIPS[@]} -eq 0 ]; then
  mapfile -t CLIPS < <(node -e 'console.log(Object.keys(require("./studies.js").CLIPS).filter(n=>n.startsWith("paper-")).join("\n"))')
fi
for c in "${CLIPS[@]}"; do
  for try in 1 2 3; do
    node studies.js "$c" && python3 - "$HARIS_STUDY_OUT/$c.marks.json" <<'PY' && break
import json, sys
m = json.load(open(sys.argv[1]))
# A clip is good when it is long enough and has the marks its poster and loop need
need = {"paper-adaptive-workload-heatmap": ["heat"], "paper-visualisation-quality-high-res-request": ["low", "highres"],
        "paper-aamas-demo-classify-early": ["open", "sharp"], "paper-swarm-size-workload-task": ["deg1"],
        "paper-user-study-predictive-modelling-with-prediction": ["add1"]}
name = sys.argv[1].rsplit("/", 1)[1][:-len(".marks.json")]
ok = m["duration"] >= 18 and all(k in m["marks"] for k in need.get(name, []))
print(name, "ok" if ok else "incomplete, retrying", round(m["duration"], 1), "s")
sys.exit(0 if ok else 1)
PY
    echo "retry $c ($try)"
  done
done
python3 finish_studies.py "$HARIS_STUDY_OUT" "$DST" "${CLIPS[@]}"
python3 ../build_demo_pages.py
echo "Masters, posters and loops in $DST; web copies in site/demos/media"
python3 study_readme.py "$HARIS_STUDY_OUT" "$DST" >/dev/null

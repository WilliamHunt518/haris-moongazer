#!/usr/bin/env bash
# Regression check for the StratTac study engine: its mission plans, assistant cards, tactical plans and 40 scripted
# whole sessions must stay byte-identical to the outputs recorded when the study port was verified against the original
# (tools/strattac-parity). Run after any change under server/src/server/strattac/. Needs no copy of the original study.
# Usage: tools/strattac-golden/check.sh
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../.." && pwd)
OUT=$(mktemp -d)
trap 'rm -rf "$OUT"' EXIT
(cd "$ROOT/server" && ./gradlew -q compileJava)
GSON=$(find ~/.gradle -name 'gson-2.2.2.jar' | head -1)
CP="$ROOT/server/build/classes/java/main:$GSON"
javac -nowarn -d "$OUT/cls" -cp "$CP" "$ROOT"/tools/strattac-parity/*.java
for c in PlansDump StratDump TacDump; do java -cp "$CP:$OUT/cls" $c > "$OUT/$c.txt" 2>/dev/null; done
for cx in balanced strategic tactical full; do java -cp "$CP:$OUT/cls" RunJ $cx 10 > "$OUT/run_$cx.txt" 2>/dev/null; done
(cd "$OUT" && sha256sum -c "$HERE/expected.sha256")
echo "StratTac study engine unchanged."

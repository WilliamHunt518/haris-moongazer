#!/usr/bin/env bash
# Regression check for the StratTac study engine: its mission plans, assistant cards, tactical plans and 40 scripted
# whole sessions must stay byte-identical to the outputs recorded when the study port was verified against the original
# (tools/strattac-parity). Run after any change under server/src/server/strattac/. Needs no copy of the original study.
# Usage: tools/strattac-golden/check.sh    (on Windows, in Git Bash)
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../.." && pwd)
OUT=$(mktemp -d)
trap 'rm -rf "$OUT"' EXIT
for PY in "${PYTHON:-python3}" python; do "$PY" -c "" 2>/dev/null && break; done     # Windows has a python3 that only opens the Store
JAVA=$("$PY" "$ROOT/tools/find_java.py" | tr -d '\r')
JAVAC=$(dirname "${JAVA//\\//}")/javac
[ -x "$JAVAC" ] || [ -x "$JAVAC.exe" ] || JAVAC=javac      # a Java on the PATH can be a link away from its compiler
# Java on Windows wants its own kind of path, and ; between them
SEP=: ; native() { echo "$1"; }
case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) SEP=";"; native() { cygpath -m "$1"; } ;; esac
(cd "$ROOT/server" && ./gradlew -q compileJava)
GSON=$(find ~/.gradle -name 'gson-2.2.2.jar' | head -1)
CP="$(native "$ROOT/server/build/classes/java/main")$SEP$(native "$GSON")"
RUN="$CP$SEP$(native "$OUT")/cls"
"$JAVAC" -nowarn -encoding UTF-8 -d "$(native "$OUT")/cls" -cp "$CP" "$(native "$ROOT/tools/strattac-parity")"/*.java
for c in PlansDump StratDump TacDump; do "$JAVA" -cp "$RUN" $c > "$OUT/$c.txt" 2>/dev/null; done
for cx in balanced strategic tactical full; do "$JAVA" -cp "$RUN" RunJ $cx 10 > "$OUT/run_$cx.txt" 2>/dev/null; done
# git on Windows can check the list out with carriage returns, which sha256sum takes for part of the names
tr -d '\r' < "$HERE/expected.sha256" > "$OUT/expected.sha256"
(cd "$OUT" && sha256sum -c expected.sha256)
echo "StratTac study engine unchanged."
